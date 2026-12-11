package com.huanghuang.rsintegration.mods.youkaishomecoming.ferment;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.reflection.probes.YHKReflection;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;

/** Batch delegate for Youkais Homecoming Fermentation Tank. */
public final class FermentationTankBatchDelegate extends BufferedSlotMachineDelegate {

    private int requiredWater;
    private int recipeTime;
    private FermentationRecipeOutputs.FluidMaterial inputFluidMaterial = emptyFluidMaterial();
    private FluidStack ownedInputFluid = FluidStack.EMPTY;
    private ItemStack pendingInputContainers = ItemStack.EMPTY;

    private final List<ItemStack> placedInputs = new ArrayList<>();
    @Nullable private ExpectedProduction expectedProduction;
    private boolean sawSealedCraft;
    private boolean progressStarted;
    private int maxObservedProgress;
    private boolean completionLatched;
    private boolean previousLidOpen;

    private static FermentationRecipeOutputs.FluidMaterial emptyFluidMaterial() {
        return new FermentationRecipeOutputs.FluidMaterial(FluidStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY, true);
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, r -> YHKReflection.simpleFermentationRecipeClass != null
                && YHKReflection.simpleFermentationRecipeClass.isInstance(r))) return false;
        this.expectedProduction = null;
        this.sawSealedCraft = false;
        this.progressStarted = false;
        this.maxObservedProgress = 0;
        this.completionLatched = false;
        this.previousLidOpen = true;
        this.placedInputs.clear();
        this.requiredWater = readRecipeWater(recipe);
        this.recipeTime = readRecipeTime(recipe);
        this.inputFluidMaterial = FermentationRecipeOutputs.inputFluidMaterial(recipe);
        this.ownedInputFluid = FluidStack.EMPTY;
        this.pendingInputContainers = ItemStack.EMPTY;
        return inputFluidMaterial.supported();
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        List<Ingredient> ingredients = getRecipeIngredients();
        List<IngredientSpec> specs = new ArrayList<>(ingredients.size() + 1);
        for (Ingredient ing : ingredients) if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        if (inputFluidMaterial.requiresPlannedContainers()) {
            ItemStack holders = inputFluidMaterial.filledContainers();
            specs.add(new IngredientSpec(Ingredient.of(holders), holders.getCount()));
        }
        return specs.isEmpty() ? null : specs;
    }

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.machineSlot(); }
    @Override public boolean supportsInputBuffer() { return false; }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.isEmpty()) return false;
        List<ItemStack> materials = new ArrayList<>();
        try (ExtractionLedger ledger = materialAccess().newLedger()) {
            if (storageEndpoint() == null) {
                setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
            }
            if (storageEndpoint() == null && !hasStorageAccess()) return false;
            ledger.setStorageEndpoint(storageEndpoint());
            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) continue;
                ItemStack reserved = MaterialAccess.ensureMaterialAvailable(
                        player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
                if (reserved.isEmpty()) return false;
                materials.add(reserved.copy());
            }
            if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
            this.usingSharedLedger = false;
            if (!startPreparedOperation(player, materials, ledger)) {
                for (ItemStack mat : materials) if (!mat.isEmpty()) insertIntoStorage(player, mat.copy(), false);
                return false;
            }
            return true;
        }
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        this.player = player;
        this.sharedLedger = sharedLedger;
        if (sharedLedger.storageEndpoint() != null) setStorageEndpoint(sharedLedger.storageEndpoint());
        this.craftDone = false;

        forceMachineChunk(myLevel, myPos, true);
        if (!myLevel.hasChunkAt(myPos)) return false;

        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isFermentationBE(be)) return failStart("rsi.generic.error.machine_not_found");
        SimpleContainer itemHandler = getItemHandler(be);
        if (itemHandler == null) return failStart("rsi.generic.error.machine_not_found");

        if (!isLidOpen()) setLidOpen(true);
        for (int i = 0; i < itemHandler.getContainerSize(); i++) {
            if (!itemHandler.getItem(i).isEmpty()) {
                return failStart("rsi.generic.error.machine_valid_failed", recipe.getId());
            }
        }

        List<ItemStack> remaining = new ArrayList<>();
        for (ItemStack m : materials) if (m != null && !m.isEmpty()) remaining.add(m.copy());
        List<ItemStack> solidMaterials = new ArrayList<>();
        for (Ingredient ingredient : getRecipeIngredients()) {
            if (ingredient.isEmpty()) continue;
            List<ItemStack> matched = takeMatchingMaterials(remaining, ingredient, 1);
            if (countItems(matched) != 1) return abortStart();
            solidMaterials.addAll(matched);
        }
        if (inputFluidMaterial.requiresPlannedContainers()) {
            ItemStack holders = inputFluidMaterial.filledContainers();
            List<ItemStack> fluidMats = takeMatchingMaterials(remaining, Ingredient.of(holders), holders.getCount());
            if (countItems(fluidMats) != holders.getCount()) return abortStart();
        }
        remaining.removeIf(ItemStack::isEmpty);
        if (!remaining.isEmpty()) return abortStart();

        IFluidHandler fluidHandler = getFluidHandler(be);
        FluidStack requiredInputFluid = inputFluidMaterial.fluid();
        if (fluidHandler == null && !requiredInputFluid.isEmpty()) {
            return failStart("rsi.generic.error.machine_valid_failed", recipe.getId());
        }
        if (fluidHandler != null) {
            FluidStack tankFluid = fluidHandler.getFluidInTank(0);
            boolean wrongFluid = requiredInputFluid.isEmpty() ? !tankFluid.isEmpty()
                    : requiredInputFluid.getFluid() == Fluids.WATER
                    ? !tankFluid.isEmpty() && tankFluid.getFluid() != Fluids.WATER
                    : !tankFluid.isEmpty();
            if (wrongFluid) return failStart("rsi.generic.error.machine_valid_failed", recipe.getId());
        }
        if (fluidHandler != null && requiredWater > 0) {
            int current = getWaterAmount(fluidHandler);
            if (current < requiredWater && !ensureWater(be, fluidHandler, requiredWater - current)) return abortStart();
        }

        ownedInputFluid = FluidStack.EMPTY;
        pendingInputContainers = ItemStack.EMPTY;
        if (fluidHandler != null && inputFluidMaterial.requiresPlannedContainers()) {
            int accepted = fluidHandler.fill(requiredInputFluid.copy(), IFluidHandler.FluidAction.SIMULATE);
            if (accepted != requiredInputFluid.getAmount()) return abortStart();
            int filled = fluidHandler.fill(requiredInputFluid.copy(), IFluidHandler.FluidAction.EXECUTE);
            if (filled != requiredInputFluid.getAmount()) {
                if (filled > 0) {
                    fluidHandler.drain(new FluidStack(requiredInputFluid.getFluid(), filled),
                            IFluidHandler.FluidAction.EXECUTE);
                }
                return abortStart();
            }
            ownedInputFluid = requiredInputFluid.copy();
            pendingInputContainers = inputFluidMaterial.emptyContainers();
            be.setChanged();
        }

        ItemStack[] snapshot = new ItemStack[itemHandler.getContainerSize()];
        for (int i = 0; i < snapshot.length; i++) snapshot[i] = itemHandler.getItem(i).copy();

        placedInputs.clear();
        for (ItemStack mat : solidMaterials) {
            if (mat.isEmpty()) continue;
            ItemStack single = mat.copyWithCount(1);
            boolean inserted = false;
            for (int i = 0; i < itemHandler.getContainerSize(); i++) {
                if (itemHandler.getItem(i).isEmpty()) {
                    itemHandler.setItem(i, single);
                    inserted = true;
                    break;
                }
            }
            if (!inserted) {
                restoreSnapshot(itemHandler, snapshot, fluidHandler, be);
                return false;
            }
            placedInputs.add(single.copy());
        }

        FermentationRecipeOutputs.Production production = FermentationRecipeOutputs.fromRecipe(recipe, placedInputs.size());
        expectedProduction = !production.secondary().isEmpty() || production.primary().isEmpty()
                ? null : new ExpectedProduction(production.primary(), production.primary().getCount());
        if (expectedProduction == null) {
            restoreSnapshot(itemHandler, snapshot, fluidHandler, be);
            return failStart("rsi.youkaishomecoming.ferment_unsafe_output", recipe.getId());
        }

        setLidOpen(false);
        previousLidOpen = isLidOpen();
        sawSealedCraft = !previousLidOpen;
        progressStarted = false;
        maxObservedProgress = 0;
        completionLatched = false;
        markCraftStarted();
        notifyTile(be);
        return true;
    }

    private boolean abortStart() { forceMachineChunk(myLevel, myPos, false); return false; }
    private boolean failStart(String key, Object... args) {
        CraftChatNotifier.sendError(player, Component.translatable(key, args));
        return abortStart();
    }

    private void restoreSnapshot(SimpleContainer handler, ItemStack[] snapshot,
                                 @Nullable IFluidHandler fluidHandler, BlockEntity be) {
        for (int i = 0; i < snapshot.length; i++) handler.setItem(i, snapshot[i]);
        rollbackOwnedInputFluid(fluidHandler);
        notifyTile(be);
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        return observeMachineCraft(level, be).phase() == CraftPhase.DONE;
    }

    @Override
    protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        if (completionLatched) return doneObservation();
        if (!isFermentationBE(be)) return failObservation("wrong fermentation block entity");
        SimpleContainer handler = getItemHandler(be);
        if (handler == null) return failObservation("fermentation inventory unavailable");

        boolean lidOpen = isLidOpen();
        if (!lidOpen) sawSealedCraft = true;

        int total = recipeTime > 0 ? recipeTime : readIntField(be, -1, "totalTime");
        int progress = readIntField(be, -1, "recipeProgress");
        if (progress > 0) {
            progressStarted = true;
            maxObservedProgress = Math.max(maxObservedProgress, progress);
        }

        boolean inputsRemain = containsPlacedInputs(handler, placedInputs);
        boolean completeOutputPresent = hasCompleteExpectedOutput(handler, expectedProduction)
                || hasExpectedOutputFluid(be);
        boolean reachedTotal = total > 0 && progress >= total;
        boolean resetAfterFullRun = progressStarted && total > 0
                && maxObservedProgress >= Math.max(1, total - 1) && progress == 0 && !inputsRemain;
        boolean transformedWhileRunning = progressStarted && !inputsRemain && completeOutputPresent;
        boolean openedWithCompleteTransform = sawSealedCraft && !previousLidOpen && lidOpen
                && !inputsRemain && completeOutputPresent;

        if (shouldLatchCompletion(reachedTotal, resetAfterFullRun,
                transformedWhileRunning, openedWithCompleteTransform)) {
            completionLatched = true;
            previousLidOpen = lidOpen;
            return doneObservation();
        }
        previousLidOpen = lidOpen;
        return workingObservation();
    }

    @Override public OperationOutputSource outputSource() {
        return p -> OperationOutputSource.Handoff.physical(collectPhysicalResults(), outputContract());
    }

    private List<ItemStack> collectPhysicalResults() {
        if (!completionLatched) return List.of();
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null) return List.of();
        List<ItemStack> collected = new ArrayList<>();
        ItemStack fluidResult = collectFluidOutput(be);
        if (!fluidResult.isEmpty()) collected.add(fluidResult);
        SimpleContainer handler = getItemHandler(be);
        if (handler != null) {
            for (int i = 0; i < handler.getContainerSize(); i++) {
                ItemStack stack = handler.getItem(i);
                if (stack.isEmpty()) continue;
                ItemStack extracted = handler.removeItem(i, stack.getCount());
                if (!extracted.isEmpty()) collected.add(extracted);
            }
        }
        if (!collected.isEmpty() && !pendingInputContainers.isEmpty()) {
            collected.add(pendingInputContainers.copy());
            pendingInputContainers = ItemStack.EMPTY;
        }
        notifyTile(be);
        craftDone = true;
        return List.copyOf(collected);
    }

    private ItemStack collectFluidOutput(BlockEntity be) {
        FluidStack outputFluid = recipeFluidField(recipe, "outputFluid");
        if (outputFluid.isEmpty()) return ItemStack.EMPTY;
        IFluidHandler fh = getFluidHandler(be);
        if (fh == null) return ItemStack.EMPTY;
        FluidStack tankFluid = fh.getFluidInTank(0);
        if (tankFluid.isEmpty()) return ItemStack.EMPTY;

        Object typeHolder = yhFluidHolder(tankFluid.getFluid());
        if (typeHolder == null) return ItemStack.EMPTY;
        int perBottle = yhHolderAmount(typeHolder);
        if (perBottle <= 0) return ItemStack.EMPTY;
        int bottles = tankFluid.getAmount() / perBottle;
        if (bottles <= 0) return ItemStack.EMPTY;

        ItemStack result = yhHolderAsStack(typeHolder, bottles);
        if (result.isEmpty()) return ItemStack.EMPTY;

        int drainAmount = bottles * perBottle;
        FluidStack simulated = fh.drain(new FluidStack(tankFluid.getFluid(), drainAmount), IFluidHandler.FluidAction.SIMULATE);
        if (simulated.isEmpty() || simulated.getAmount() != drainAmount || simulated.getFluid() != tankFluid.getFluid()) {
            return ItemStack.EMPTY;
        }
        FluidStack drained = fh.drain(new FluidStack(tankFluid.getFluid(), drainAmount), IFluidHandler.FluidAction.EXECUTE);
        if (drained.isEmpty() || drained.getAmount() != drainAmount) return ItemStack.EMPTY;
        be.setChanged();
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        clearAndRefund();
        forceMachineChunk(myLevel, myPos, false);
        resetFermentState();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        forceMachineChunk(myLevel, myPos, false);
        clearAndRefund();
        resetFermentState();
    }

    private void resetFermentState() {
        craftDone = false;
        placedInputs.clear();
        expectedProduction = null;
        sawSealedCraft = false;
        progressStarted = false;
        maxObservedProgress = 0;
        completionLatched = false;
        previousLidOpen = true;
        requiredWater = 0;
        recipeTime = 0;
        inputFluidMaterial = emptyFluidMaterial();
        ownedInputFluid = FluidStack.EMPTY;
        pendingInputContainers = ItemStack.EMPTY;
        resetState();
    }

    @Nullable @Override public ExpectedProduction getExpectedProduction() { return expectedProduction; }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        int water = readRecipeWater(recipe);
        if (water > 0 && !MachineWaterSupply.isFree("youkaishomecoming_ferment")) {
            warnings.add(Component.translatable("rsi.youkaishomecoming.ferment_water_needed_mb", water));
        }
        warnings.add(Component.translatable("rsi.youkaishomecoming.ferment_lid_warning"));
        return warnings;
    }

    // ── Package-private pure logic helpers (tested directly) ────

    static boolean shouldLatchCompletion(boolean reachedTotal, boolean resetAfterFullRun,
                                         boolean transformedWhileRunning, boolean openedWithCompleteTransform) {
        return reachedTotal || resetAfterFullRun || transformedWhileRunning || openedWithCompleteTransform;
    }

    static boolean hasCompleteExpectedOutput(SimpleContainer handler, @Nullable ExpectedProduction expected) {
        if (handler == null || expected == null) return false;
        int count = 0;
        for (int i = 0; i < handler.getContainerSize(); i++) {
            ItemStack stack = handler.getItem(i);
            if (!stack.isEmpty() && ItemStack.isSameItem(stack, expected.item())) {
                count += stack.getCount();
                if (count >= expected.count()) return true;
            }
        }
        return false;
    }

    static boolean containsPlacedInputs(SimpleContainer handler, List<ItemStack> placedInputs) {
        if (handler == null || placedInputs == null || placedInputs.isEmpty()) return false;
        List<ItemStack> remaining = new ArrayList<>();
        for (int i = 0; i < handler.getContainerSize(); i++) {
            ItemStack s = handler.getItem(i);
            if (!s.isEmpty()) remaining.add(s.copy());
        }
        for (ItemStack placed : placedInputs) {
            boolean matched = false;
            for (int i = 0; i < remaining.size(); i++) {
                if (ItemStack.isSameItemSameTags(placed, remaining.get(i))) {
                    remaining.remove(i);
                    matched = true;
                    break;
                }
            }
            if (!matched) return false;
        }
        return true;
    }

    static List<ItemStack> takeMatchingMaterials(List<ItemStack> pool, Ingredient ingredient, int count) {
        if (pool == null || ingredient == null || ingredient.isEmpty() || count <= 0) return List.of();
        int remaining = count;
        List<ItemStack> taken = new ArrayList<>();
        for (ItemStack stack : pool) {
            if (remaining <= 0) break;
            if (stack == null || stack.isEmpty() || !IngredientMatcher.test(ingredient, stack)) continue;
            int amount = Math.min(remaining, stack.getCount());
            taken.add(stack.copyWithCount(amount));
            stack.shrink(amount);
            remaining -= amount;
        }
        return List.copyOf(taken);
    }

    private static int countItems(List<ItemStack> stacks) {
        int count = 0;
        for (ItemStack s : stacks) if (s != null && !s.isEmpty()) count += s.getCount();
        return count;
    }

    private void rollbackOwnedInputFluid(@Nullable IFluidHandler fh) {
        if (fh != null && !ownedInputFluid.isEmpty()) {
            FluidStack current = fh.getFluidInTank(0);
            if (!current.isEmpty() && current.getFluid() == ownedInputFluid.getFluid()) {
                int amount = Math.min(current.getAmount(), ownedInputFluid.getAmount());
                if (amount > 0) fh.drain(new FluidStack(current.getFluid(), amount), IFluidHandler.FluidAction.EXECUTE);
            }
        }
        ownedInputFluid = FluidStack.EMPTY;
        pendingInputContainers = ItemStack.EMPTY;
    }

    private boolean hasExpectedOutputFluid(BlockEntity be) {
        FluidStack expected = recipeFluidField(recipe, "outputFluid");
        if (expected.isEmpty()) return false;
        IFluidHandler handler = getFluidHandler(be);
        if (handler == null) return false;
        FluidStack actual = handler.getFluidInTank(0);
        return !actual.isEmpty() && actual.getFluid() == expected.getFluid();
    }

    private boolean ensureWater(BlockEntity be, IFluidHandler fluidHandler, int deficitMb) {
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        if (storageEndpoint() == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.youkaishomecoming.ferment_water_warning"));
            return false;
        }
        if (MachineWaterSupply.fill(materialAccess(), "youkaishomecoming_ferment",
                fluidHandler, deficitMb, storageEndpoint(), player) == deficitMb) {
            be.setChanged();
            return true;
        }
        CraftChatNotifier.sendError(player, Component.translatable("rsi.youkaishomecoming.ferment_water_warning"));
        return false;
    }

    private void clearAndRefund() {
        if (!myLevel.hasChunkAt(myPos)) return;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isFermentationBE(be)) return;

        IFluidHandler fh = getFluidHandler(be);
        if (fh != null) {
            FluidStack tankFluid = fh.getFluidInTank(0);
            if (!tankFluid.isEmpty() && usingSharedLedger && !ownedInputFluid.isEmpty()) {
                fh.drain(tankFluid.copy(), IFluidHandler.FluidAction.EXECUTE);
                be.setChanged();
                tankFluid = FluidStack.EMPTY;
            }
            if (!tankFluid.isEmpty()) {
                Object typeHolder = yhFluidHolder(tankFluid.getFluid());
                if (typeHolder != null) {
                    int holderAmt = yhHolderAmount(typeHolder);
                    if (holderAmt > 0 && tankFluid.getAmount() >= holderAmt) {
                        int bottles = tankFluid.getAmount() / holderAmt;
                        FluidStack drained = fh.drain(new FluidStack(tankFluid.getFluid(), bottles * holderAmt),
                                IFluidHandler.FluidAction.EXECUTE);
                        if (!drained.isEmpty()) {
                            ItemStack refundStack = yhHolderAsStack(typeHolder, drained.getAmount() / holderAmt);
                            if (!refundStack.isEmpty()) refundToStorageOrPlayer(refundStack);
                        }
                    }
                }
                be.setChanged();
            }
        }
        SimpleContainer handler = getItemHandler(be);
        if (handler != null) {
            for (int i = 0; i < handler.getContainerSize(); i++) {
                ItemStack s = handler.removeItem(i, 64);
                if (!s.isEmpty() && !usingSharedLedger) refundToStorageOrPlayer(s);
            }
        }
        notifyTile(be);
    }

    // ── MethodHandle-backed YHK fermentation accessors ──────────

    @SuppressWarnings("unchecked")
    private List<Ingredient> getRecipeIngredients() {
        Object val = Reflect.read(Reflect.getterHandle(recipe.getClass(), "ingredients"), recipe);
        return val instanceof List<?> list ? (List<Ingredient>) list : List.of();
    }

    private static FluidStack recipeFluidField(@Nullable Recipe<?> recipe, String name) {
        if (recipe == null) return FluidStack.EMPTY;
        Object val = Reflect.read(Reflect.getterHandle(recipe.getClass(), name), recipe);
        return val instanceof FluidStack fs ? fs : FluidStack.EMPTY;
    }

    private static boolean isFermentationBE(BlockEntity be) {
        Class<?> expected = YHKReflection.fermentationTankBEClass;
        if (expected == null) return false;
        if (expected.isAssignableFrom(be.getClass())) return true;
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass()) {
            if (expected.getName().equals(c.getName())) return true;
        }
        return false;
    }

    @Nullable private static SimpleContainer getItemHandler(BlockEntity be) {
        Object val = Reflect.read(Reflect.getterHandle(be.getClass(), "items"), be);
        if (val instanceof SimpleContainer sc) return sc;
        IItemHandler cap = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
        return cap instanceof SimpleContainer sc ? sc : null;
    }

    private static void notifyTile(BlockEntity be) {
        MethodHandle mh = Reflect.methodHandle(be.getClass(), "notifyTile");
        if (mh != null) { Reflect.call(mh, be); return; }
        be.setChanged();
    }

    @Nullable private BooleanProperty openProperty(BlockState state) {
        if (YHKReflection.fermentationTankBlockClass != null) {
            Object prop = Reflect.read(Reflect.getterHandle(YHKReflection.fermentationTankBlockClass, "OPEN"), null);
            if (prop instanceof BooleanProperty bp && state.hasProperty(bp)) return bp;
        }
        for (var prop : state.getProperties()) {
            if (prop.getName().equalsIgnoreCase("open") && prop instanceof BooleanProperty bp) return bp;
        }
        return null;
    }

    private boolean isLidOpen() {
        BlockState state = myLevel.getBlockState(myPos);
        BooleanProperty bp = openProperty(state);
        return bp != null && state.getValue(bp);
    }

    private void setLidOpen(boolean open) {
        BlockState state = myLevel.getBlockState(myPos);
        BooleanProperty bp = openProperty(state);
        if (bp != null) myLevel.setBlock(myPos, state.setValue(bp, open), 3);
    }

    private static int readRecipeWater(Recipe<?> recipe) {
        Object water = Reflect.read(Reflect.getterHandle(recipe.getClass(), "water"), recipe);
        if (water == null) water = Reflect.read(Reflect.getterHandle(recipe.getClass(), "waterAmount"), recipe);
        if (water instanceof Integer n) return n;
        FluidStack fs = recipeFluidField(recipe, "inputFluid");
        if (!fs.isEmpty()) {
            Fluid fluid = fs.getFluid();
            if (fluid == Fluids.WATER || (fluid != null
                    && fluid.getFluidType().toString().toLowerCase().contains("water"))) {
                return fs.getAmount();
            }
        }
        Object fromGetter = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getWater"), recipe);
        if (fromGetter == null) fromGetter = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getWaterAmount"), recipe);
        return fromGetter instanceof Integer n ? n : 0;
    }

    private static int readRecipeTime(Recipe<?> recipe) {
        Object t = Reflect.read(Reflect.getterHandle(recipe.getClass(), "time"), recipe);
        if (t == null) t = Reflect.read(Reflect.getterHandle(recipe.getClass(), "duration"), recipe);
        if (t == null) t = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getTime"), recipe);
        return t instanceof Integer n ? n : 0;
    }

    @Nullable private static IFluidHandler getFluidHandler(BlockEntity be) {
        Object val = Reflect.call(Reflect.methodHandle(be.getClass(), "getFluidHandler"), be);
        if (val instanceof IFluidHandler fh) return fh;
        return be.getCapability(ForgeCapabilities.FLUID_HANDLER).resolve().orElse(null);
    }

    @Nullable private static Object yhFluidHolder(Fluid fluid) {
        if (YHKReflection.yhFluidClass == null || !YHKReflection.yhFluidClass.isInstance(fluid)) return null;
        return Reflect.read(Reflect.getterHandle(fluid.getClass(), "type"), fluid);
    }

    private static int yhHolderAmount(Object holder) {
        Object val = Reflect.call(Reflect.methodHandle(holder.getClass(), "amount"), holder);
        return val instanceof Integer n ? n : 250;
    }

    private static ItemStack yhHolderAsStack(Object holder, int count) {
        Object val = Reflect.callWithArgs(Reflect.methodHandle(holder.getClass(), "asStack", int.class), holder, count);
        return val instanceof ItemStack s ? s : ItemStack.EMPTY;
    }

    private static int getWaterAmount(IFluidHandler fh) {
        FluidStack fluid = fh.getFluidInTank(0);
        if (fluid.isEmpty()) return 0;
        if (fluid.getFluid() == Fluids.WATER) return fluid.getAmount();
        if (yhFluidHolder(fluid.getFluid()) != null) {
            ResourceLocation key = BuiltInRegistries.FLUID.getKey(fluid.getFluid());
            if (key != null && key.getPath().contains("water")) return fluid.getAmount();
        }
        return 0;
    }
}
