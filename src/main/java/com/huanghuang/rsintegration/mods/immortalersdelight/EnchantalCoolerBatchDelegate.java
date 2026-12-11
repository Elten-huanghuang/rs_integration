package com.huanghuang.rsintegration.mods.immortalersdelight;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.FuelMath;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.mods.common.IdleInventoryEvacuator;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.reflection.probes.ImmersalsDelightReflection;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Batch delegate for Immortal's Delight Enchantal Cooler (backed by {@link BufferedSlotMachineDelegate}). */
public final class EnchantalCoolerBatchDelegate extends BufferedSlotMachineDelegate {
    private static final int INPUT_SLOTS = 4;
    private static final int CONTAINER_SLOT = 4;
    private static final int OUTPUT_SLOT = 5;
    private static final int FUEL_SLOT = 6;
    private static final int LAPIS_OPERATIONS_PER_ITEM = 1;
    private static final int LAPIS_PER_BLOCK = 9;
    private static final String OUTPUT_PORT_ID = "immortalers_delight:cooler:output";
    private static final TagKey<Item> FUEL_TAG = ItemTags.create(
            ResourceLocation.fromNamespaceAndPath("immortalers_delight", "enchantal_cooler_fuel"));

    private boolean inventoryLease;
    private boolean craftObservedWorking;
    private final ItemStack[] baselineSlots = new ItemStack[7];
    private final ItemStack[] suppliedSlotTypes = new ItemStack[7];
    private final int[] suppliedSlotCounts = new int[7];

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.machineSlot(); }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, null)) return false;
        this.startFailureDetail = "";
        resetInventoryLease();
        BlockEntity be = myLevel.getBlockEntity(pos);
        if (be == null || !ImmersalsDelightReflection.enchantalCoolerBEClass.isInstance(be)) return false;
        IItemHandler handler = getInventory(be);
        return handler != null && handler.getSlots() >= baselineSlots.length && getCookingProgress(be) <= 0;
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        return runSingleWithPrivateLedger(player, recipeSlots(),
                (p, materials) -> startPreparedOperationImpl(p, materials, false));
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        List<IngredientSpec> specs = super.recipeSlots();
        return specs != null ? specs : RecipeIngredients.extractIngredientSpecs(recipe);
    }

    @Override
    protected int inputBufferLimit() {
        try { return RSIntegrationConfig.ENCHANTAL_COOLER_INPUT_BUFFER_LIMIT.get(); }
        catch (IllegalStateException | NullPointerException ignored) { return 64; }
    }

    private static boolean coolerInputBufferEnabled() {
        try { return RSIntegrationConfig.ENABLE_ENCHANTAL_COOLER_INPUT_BUFFER.get(); }
        catch (IllegalStateException | NullPointerException ignored) { return true; }
    }

    @Override
    public boolean supportsInputBuffer() {
        if (!coolerInputBufferEnabled() || recipe == null || myLevel == null || myPos == null
                || !myLevel.hasChunkAt(myPos)) return false;
        List<IngredientSpec> inputSpecs = EnchantalCoolerRecipeHandler.getInputSpecs(recipe);
        List<IngredientSpec> allSpecs = recipeSlots();
        if (inputSpecs == null || inputSpecs.isEmpty() || inputSpecs.size() > INPUT_SLOTS
                || allSpecs == null || resultItem().isEmpty()) return false;
        int expectedSpecs = inputSpecs.size() + (EnchantalCoolerRecipeHandler.getContainerItem(recipe).isEmpty() ? 0 : 1);
        if (allSpecs.size() != expectedSpecs) return false;
        for (IngredientSpec spec : allSpecs) {
            if (spec == null || spec.isEmpty() || spec.count() != 1 || ingredientPrototype(spec).isEmpty()) return false;
        }
        return true;
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        IItemHandler handler = getInventory(myLevel.getBlockEntity(myPos));
        if (handler == null || handler.getSlots() < 7) return InputBufferContract.none();
        List<IngredientSpec> inputSpecs = EnchantalCoolerRecipeHandler.getInputSpecs(recipe);
        List<InputBufferContract.InputSlot> inputs = new ArrayList<>(inputSpecs.size() + 1);
        int idx = 0;
        for (int slot = 0; slot < inputSpecs.size(); slot++) {
            IngredientSpec spec = inputSpecs.get(slot);
            ItemStack proto = ingredientPrototype(spec);
            inputs.add(new InputBufferContract.InputSlot("slot:" + idx++, slot, proto, spec.count(),
                    slotCapacity(handler, slot, proto), spec.consumption()));
        }
        ItemStack container = EnchantalCoolerRecipeHandler.getContainerItem(recipe);
        if (!container.isEmpty()) {
            inputs.add(new InputBufferContract.InputSlot("slot:" + idx, CONTAINER_SLOT, container, 1,
                    slotCapacity(handler, CONTAINER_SLOT, container), InputConsumption.consumed()));
        }
        ItemStack output = resultItem();
        int opLimit = bufferedOperationCapacity(inputBufferLimit(), inputs,
                output.getCount(), slotCapacity(handler, OUTPUT_SLOT, output));
        if (opLimit <= 0) return InputBufferContract.none();
        return new InputBufferContract(opLimit, inputs, List.of(new OutputContract.Port(
                OUTPUT_PORT_ID, OUTPUT_SLOT, output, output.getCount(),
                OutputContract.Kind.PRIMARY, OutputContract.Source.SLOT)));
    }

    @Override
    public boolean startBufferedOperation(@NotNull ServerPlayer player, @NotNull InputBufferPlan plan,
                                           @NotNull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()) return false;
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || plan.inputs().size() != specs.size()) return false;
        List<ItemStack> ordered = new ArrayList<>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            InputBufferPlan.InputSlot input = inputByEntryId(plan, "slot:" + i);
            long required = (long) specs.get(i).count() * plan.operations();
            if (input == null || input.consumption().reusableWithinWorkerBatch()
                    || input.perOperation() != specs.get(i).count() || required > Integer.MAX_VALUE
                    || input.stack().getCount() != (int) required) return false;
            ordered.add(input.stack().copy());
        }
        InputBufferPlan expected = inputBufferPlan(plan.operations());
        if (!expected.enabled() || expected.operations() != plan.operations()) return false;
        plannedOperations = plan.operations();
        return startPreparedOperationImpl(player, ordered, true);
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials, ExtractionLedger sharedLedger) {
        return startPreparedOperationImpl(player, materials, true);
    }

    private boolean startPreparedOperationImpl(ServerPlayer player, List<ItemStack> materials, boolean shared) {
        this.player = player;
        this.usingSharedLedger = shared;
        this.craftDone = false;
        this.craftObservedWorking = false;
        this.startFailureDetail = "";
        if (!myLevel.hasChunkAt(myPos)) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !ImmersalsDelightReflection.enchantalCoolerBEClass.isInstance(be)) return false;
        IItemHandler itemHandler = getInventory(be);
        if (itemHandler == null || itemHandler.getSlots() < 7) return false;

        List<IngredientSpec> inputSpecs = EnchantalCoolerRecipeHandler.getInputSpecs(recipe);
        ItemStack requiredContainer = EnchantalCoolerRecipeHandler.getContainerItem(recipe);
        PreparedMaterials prepared = splitPreparedMaterials(
                materials, inputSpecs != null ? inputSpecs.size() : 0, requiredContainer);
        if (prepared == null) return false;

        List<ItemStack> inputMaterials = prepared.inputs();
        ItemStack containerMaterial = prepared.container();
        int operations = supportsInputBuffer() ? Math.max(1, plannedOperations) : 1;
        int nonEmptyCount = 0;
        for (ItemStack s : inputMaterials) {
            if (s.getCount() != operations) return false;
            if (!s.isEmpty()) nonEmptyCount++;
        }
        if ((!requiredContainer.isEmpty() && containerMaterial.getCount() != operations)
                || nonEmptyCount > INPUT_SLOTS) return false;
        activeOperations = operations;

        if (storageEndpoint() == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.network_unavailable"));
            return false;
        }
        int evacuated = evacuateIdleProcessingSlots(itemHandler, getCookingProgress(be), this::refundToStorageOrPlayer);
        if (evacuated > 0) be.setChanged();
        if (evacuated < 0 || !acquireIdleInventory(itemHandler, be)) return false;

        int simSlot = 0;
        for (ItemStack mat : inputMaterials) {
            if (mat.isEmpty()) continue;
            if (!itemHandler.insertItem(simSlot++, mat.copy(), true).isEmpty()) {
                resetInventoryLease();
                return false;
            }
        }
        if (!requiredContainer.isEmpty()
                && (!itemHandler.getStackInSlot(CONTAINER_SLOT).isEmpty()
                || !itemHandler.insertItem(CONTAINER_SLOT, containerMaterial, true).isEmpty())) {
            resetInventoryLease();
            return false;
        }
        if (!ensureFuel(be, itemHandler, operations)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.cooler.no_fuel"));
            return rollbackRejectedStart(itemHandler, be);
        }

        forceMachineChunk(myLevel, myPos, true);
        int slot = 0;
        for (ItemStack mat : inputMaterials) {
            if (mat.isEmpty()) continue;
            ItemStack batch = mat.copy();
            ItemStack rem = itemHandler.insertItem(slot, batch, false);
            recordSlotSupply(slot, batch, batch.getCount() - rem.getCount());
            if (!rem.isEmpty()) return rollbackRejectedStart(itemHandler, be);
            slot++;
        }
        be.setChanged();

        if (!requiredContainer.isEmpty()) {
            if (!itemHandler.getStackInSlot(CONTAINER_SLOT).isEmpty()) return rollbackRejectedStart(itemHandler, be);
            ItemStack rem = itemHandler.insertItem(CONTAINER_SLOT, containerMaterial.copy(), false);
            recordSlotSupply(CONTAINER_SLOT, containerMaterial, containerMaterial.getCount() - rem.getCount());
            if (!rem.isEmpty()) return rollbackRejectedStart(itemHandler, be);
            be.setChanged();
        }
        if (!matchesExpectedRecipe(itemHandler)) return rollbackRejectedStart(itemHandler, be);
        markCraftStarted();
        return true;
    }

    @Override
    @NotNull
    protected CraftObservation observeMachineCraft(@NotNull ServerLevel level, @NotNull BlockEntity be) {
        if (!ImmersalsDelightReflection.enchantalCoolerBEClass.isInstance(be)) {
            return failObservation("enchantal cooler block entity changed");
        }
        IItemHandler handler = getInventory(be);
        if (handler == null || handler.getSlots() < 7) return failObservation("enchantal cooler inventory unavailable");
        ItemStack output = handler.getStackInSlot(OUTPUT_SLOT);
        if (!output.isEmpty()) {
            if (!isExpectedOutput(output)) return failObservation("enchantal cooler output slot was occupied by another item");
            ExpectedProduction expected = getExpectedProduction();
            if (expected != null && output.getCount() >= expected.count()) return doneObservation();
        }
        if (getCookingProgress(be) > 0) {
            craftObservedWorking = true;
            return workingObservation();
        }
        if (craftObservedWorking && areInputsEmpty(handler)) return doneObservation();
        if (!areOwnedInputsPresent(handler)) return failObservation("enchantal cooler inputs changed before the recipe started");
        return new CraftObservation(phase);
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (!ImmersalsDelightReflection.enchantalCoolerBEClass.isInstance(be)) return false;
        IItemHandler handler = getInventory(be);
        if (handler == null) return false;
        ExpectedProduction expected = getExpectedProduction();
        return (expected != null && isExpectedOutput(handler.getStackInSlot(OUTPUT_SLOT))
                && handler.getStackInSlot(OUTPUT_SLOT).getCount() >= expected.count())
                || (craftObservedWorking && areInputsEmpty(handler));
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.port(this::takeResult, OUTPUT_PORT_ID, OutputContract.Source.SLOT);
    }

    @Override public OutputContract outputContract() {
        return singlePortOutputContract(OUTPUT_PORT_ID, OUTPUT_SLOT, OutputContract.Source.SLOT);
    }

    private ItemStack takeResult(ServerPlayer player) {
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be == null ? null : getInventory(be);
        if (handler == null) return ItemStack.EMPTY;
        ItemStack visible = handler.getStackInSlot(OUTPUT_SLOT);
        if (!isExpectedOutput(visible)) return ItemStack.EMPTY;
        ExpectedProduction expected = getExpectedProduction();
        int amount = expected == null ? visible.getCount() : Math.min(visible.getCount(), expected.count());
        ItemStack result = handler.extractItem(OUTPUT_SLOT, amount, false);
        be.setChanged();
        craftDone = true;
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        IItemHandler handler = getInventory(be);
        if (handler != null && handler.getSlots() >= 7) {
            ItemStack recoveredOutput = extractOwnedOutputForRecovery(handler, OUTPUT_SLOT, resultItem(), inventoryLease);
            if (!recoveredOutput.isEmpty()) refundToStorageOrPlayer(recoveredOutput);
            recordFailureRecoveredInputs(cleanupOwnedSlots(handler, !usingSharedLedger));
            be.setChanged();
        } else {
            recordFailureRecoveredInputs(List.of());
            resetInventoryLease();
        }
        craftDone = false;
        craftObservedWorking = false;
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        resetInventoryLease();
        craftDone = false;
        craftObservedWorking = false;
        resetState();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        if (myLevel.hasChunkAt(myPos)) {
            BlockEntity be = myLevel.getBlockEntity(myPos);
            IItemHandler handler = be != null && ImmersalsDelightReflection.enchantalCoolerBEClass.isInstance(be)
                    ? getInventory(be) : null;
            if (handler != null && handler.getSlots() >= 7) {
                cleanupOwnedSlots(handler, !usingSharedLedger);
                be.setChanged();
            }
        }
        resetInventoryLease();
        craftDone = false;
        craftObservedWorking = false;
        resetState();
    }

    private List<ItemStack> cleanupOwnedSlots(IItemHandler handler, boolean refundInputs) {
        List<ItemStack> recovered = new ArrayList<>();
        if (!inventoryLease) return recovered;
        for (int slot = 0; slot <= CONTAINER_SLOT; slot++) {
            ItemStack removed = extractOwnedSlotDelta(handler, slot);
            if (!removed.isEmpty()) {
                recovered.add(removed.copy());
                if (refundInputs) refundToStorageOrPlayer(removed);
            }
        }
        ItemStack fuel = extractOwnedSlotDelta(handler, FUEL_SLOT);
        if (!fuel.isEmpty()) refundFuel(fuel);
        resetInventoryLease();
        return recovered;
    }

    private void resetInventoryLease() {
        inventoryLease = false;
        Arrays.fill(baselineSlots, ItemStack.EMPTY);
        Arrays.fill(suppliedSlotTypes, ItemStack.EMPTY);
        Arrays.fill(suppliedSlotCounts, 0);
    }

    private boolean acquireIdleInventory(IItemHandler handler, BlockEntity be) {
        if (inventoryLease || !handler.getStackInSlot(CONTAINER_SLOT).isEmpty()) return false;
        List<ItemStack> inputs = new ArrayList<>(INPUT_SLOTS);
        for (int slot = 0; slot < INPUT_SLOTS; slot++) inputs.add(handler.getStackInSlot(slot).copy());
        if (!EnchantalCoolerInventoryPolicy.isIdle(inputs, handler.getStackInSlot(OUTPUT_SLOT), getCookingProgress(be))) {
            return false;
        }
        for (int slot = 0; slot < baselineSlots.length; slot++) {
            baselineSlots[slot] = handler.getStackInSlot(slot).copy();
            suppliedSlotTypes[slot] = ItemStack.EMPTY;
            suppliedSlotCounts[slot] = 0;
        }
        inventoryLease = true;
        return true;
    }

    static int evacuateIdleProcessingSlots(IItemHandler handler, int cookingProgress, Consumer<ItemStack> returnItem) {
        if (handler == null || handler.getSlots() < 7 || cookingProgress > 0) return -1;
        IdleInventoryEvacuator.Result result = IdleInventoryEvacuator.evacuate(handler, true,
                slot -> slot <= OUTPUT_SLOT ? IdleInventoryEvacuator.SlotPolicy.RETURN
                        : IdleInventoryEvacuator.SlotPolicy.PRESERVE, returnItem);
        return result.cleared() ? result.returnedCount() : -1;
    }

    private void recordSlotSupply(int slot, ItemStack supplied, int count) {
        if (!inventoryLease || slot < 0 || slot >= suppliedSlotCounts.length || supplied.isEmpty() || count <= 0) return;
        ItemStack existing = suppliedSlotTypes[slot];
        if (!existing.isEmpty() && !ItemStack.isSameItemSameTags(existing, supplied)) {
            throw new IllegalStateException("Enchantal Cooler slot ownership type changed");
        }
        suppliedSlotTypes[slot] = supplied.copyWithCount(1);
        suppliedSlotCounts[slot] += count;
    }

    private ItemStack extractOwnedSlotDelta(IItemHandler handler, int slot) {
        if (!inventoryLease || slot < 0 || slot >= suppliedSlotCounts.length) return ItemStack.EMPTY;
        int removable = EnchantalCoolerInventoryPolicy.removableAddedCount(
                baselineSlots[slot], suppliedSlotTypes[slot], suppliedSlotCounts[slot], handler.getStackInSlot(slot));
        if (removable <= 0) return ItemStack.EMPTY;
        ItemStack removed = handler.extractItem(slot, removable, false);
        if (!removed.isEmpty()) {
            suppliedSlotCounts[slot] = Math.max(0, suppliedSlotCounts[slot] - removed.getCount());
            if (suppliedSlotCounts[slot] == 0) suppliedSlotTypes[slot] = ItemStack.EMPTY;
        }
        return removed;
    }

    private boolean matchesExpectedRecipe(IItemHandler handler) {
        try {
            ResourceLocation selected = findRecipeId(recipe, handler, myLevel);
            if (recipe.getId().equals(selected)) return true;
            startFailureDetail = "enchantal cooler recipe mismatch: expected " + recipe.getId()
                    + ", selected " + (selected == null ? "none" : selected);
        } catch (RuntimeException e) {
            startFailureDetail = "enchantal cooler recipe lookup failed for " + recipe.getId();
            RsiCore.LOGGER.debug("[RSI-Batch-Cooler] {}", startFailureDetail, e);
        }
        return false;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    static ResourceLocation findRecipeId(Recipe<?> recipe, IItemHandler handler, Level level) {
        SimpleContainer inputs = new SimpleContainer(INPUT_SLOTS);
        int index = 0;
        for (int slot = 0; slot < INPUT_SLOTS; slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty()) inputs.setItem(index++, stack.copy());
        }
        return level.getRecipeManager().getRecipeFor((RecipeType<Recipe<SimpleContainer>>) recipe.getType(), inputs, level)
                .map(Recipe::getId).orElse(null);
    }

    static boolean matchesExpectedOutput(ItemStack actual, ItemStack declared) {
        return IBatchDelegate.matchesProducedItem(actual, declared);
    }

    static ItemStack extractOwnedOutputForRecovery(IItemHandler handler, int outputSlot,
                                                   ItemStack expected, boolean ownsInventory) {
        if (!ownsInventory || handler == null || expected == null || expected.isEmpty()
                || outputSlot < 0 || outputSlot >= handler.getSlots()) return ItemStack.EMPTY;
        ItemStack current = handler.getStackInSlot(outputSlot);
        return matchesExpectedOutput(current, expected) ? handler.extractItem(outputSlot, current.getCount(), false) : ItemStack.EMPTY;
    }

    private static boolean areInputsEmpty(IItemHandler handler) {
        for (int slot = 0; slot < INPUT_SLOTS; slot++) if (!handler.getStackInSlot(slot).isEmpty()) return false;
        return true;
    }

    private boolean areOwnedInputsPresent(IItemHandler handler) {
        if (!inventoryLease) return false;
        for (int slot = 0; slot < INPUT_SLOTS; slot++) {
            if (suppliedSlotCounts[slot] <= 0) continue;
            if (!sameNonEmpty(suppliedSlotTypes[slot], handler.getStackInSlot(slot))) return false;
        }
        return true;
    }

    private boolean rollbackRejectedStart(IItemHandler handler, BlockEntity be) {
        cleanupOwnedSlots(handler, false);
        be.setChanged();
        forceMachineChunk(myLevel, myPos, false);
        return false;
    }

    // ── Fuel planning & extraction ──────────────────────────────

    public static long availableFuelUnits(ServerPlayer player, ResourceLocation recipeId,
                                          @Nullable ResourceLocation dim, @Nullable BlockPos pos,
                                          Map<StackKey, Long> available) {
        long units = storedFuelUnits(available);
        if (ImmersalsDelightReflection.enchantalCoolerBEClass == null) return units;
        if (pos != null) return SaturatingLongMath.add(units, machineFuelUnits(player, dim, pos));
        for (var m : AltarBindingRegistry.getBoundMachinesForRecipe(player, ModType.byId("immortalers_delight"), recipeId)) {
            units = SaturatingLongMath.add(units, machineFuelUnits(player, m.dim(), m.pos()));
        }
        return units;
    }

    private static int machineFuelUnits(ServerPlayer player, @Nullable ResourceLocation dim, BlockPos pos) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null || !level.hasChunkAt(pos)) return 0;
        BlockEntity be = level.getBlockEntity(pos);
        if (!ImmersalsDelightReflection.enchantalCoolerBEClass.isInstance(be)) return 0;
        IItemHandler handler = getInventory(be);
        return handler != null && handler.getSlots() > FUEL_SLOT ? fuelInMachine(be, handler) : 0;
    }

    static long storedFuelUnits(Map<StackKey, Long> available) {
        long units = 0L;
        for (var entry : available.entrySet()) {
            ItemStack stack = entry.getKey().toStack();
            if (isFuelItem(stack)) {
                units = SaturatingLongMath.add(units, entry.getValue());
            } else if (stack.is(Items.LAPIS_BLOCK) && !stack.hasTag()) {
                units = SaturatingLongMath.add(units, SaturatingLongMath.multiply(entry.getValue(), LAPIS_PER_BLOCK));
            }
        }
        return units;
    }

    static int requiredLapisForOperations(int operations) {
        return FuelMath.requiredItemsForOperations(operations, LAPIS_OPERATIONS_PER_ITEM, Integer.MAX_VALUE);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        return List.of(Component.translatable("rsi.cooler.fuel_warning"));
    }

    boolean ensureFuel(BlockEntity be, IItemHandler handler, int operations) {
        int required = requiredLapisForOperations(operations);
        int supplied = fuelInMachine(be, handler);
        if (supplied >= required) return true;
        int needed = required - supplied;
        var available = materialAccess().available(player, storageEndpoint());
        FuelSupply supply = selectFuel(handler.getStackInSlot(FUEL_SLOT), available, needed);
        if (supply != null && hasUsableFuel(be, supply.fuel())
                && handler.insertItem(FUEL_SLOT, supply.fuel().copyWithCount(needed), true).isEmpty()) {
            ItemStack fuel = extractExactFromStorage(player, supply.fuel(), supply.loose(), false);
            if (fuel.getCount() == supply.loose()) {
                ItemStack blocks = extractExactFromStorage(player, new ItemStack(Items.LAPIS_BLOCK), supply.blocks(), false);
                if (blocks.getCount() == supply.blocks()) {
                    ItemStack input = supply.fuel().copyWithCount(needed);
                    ItemStack rem = handler.insertItem(FUEL_SLOT, input, false);
                    int inserted = needed - rem.getCount();
                    recordSlotSupply(FUEL_SLOT, input, inserted);
                    if (blocks.getCount() > 0) {
                        int change = fuel.getCount() + blocks.getCount() * LAPIS_PER_BLOCK - needed;
                        if (change > 0) refundToStorageOrPlayer(new ItemStack(Items.LAPIS_LAZULI, change));
                        refundToStorageOrPlayer(rem);
                    } else {
                        refundFuel(rem);
                    }
                    if (inserted > 0) be.setChanged();
                    if (inserted == needed) return true;
                } else {
                    refundFuel(blocks);
                    refundFuel(fuel);
                }
            } else {
                refundFuel(fuel);
            }
        }
        startFailureDetail = "enchantal cooler fuel unavailable: required " + required
                + ", available in machine " + fuelInMachine(be, handler)
                + ", available in selected sources " + storedFuelUnits(available);
        return false;
    }

    @Nullable
    static FuelSupply selectFuel(ItemStack slot, Map<StackKey, Long> available, int needed) {
        StackKey lapis = StackKey.of(new ItemStack(Items.LAPIS_LAZULI), true);
        StackKey block = StackKey.of(new ItemStack(Items.LAPIS_BLOCK), true);
        if (slot.isEmpty() || MaterialMatcher.sameRuntimeFragment(slot, lapis.toStack())) {
            int loose = (int) Math.min(needed, available.getOrDefault(lapis, 0L));
            int blocks = (int) SaturatingLongMath.ceilDiv(needed - loose, LAPIS_PER_BLOCK);
            if (available.getOrDefault(block, 0L) >= blocks) return new FuelSupply(lapis.toStack(), loose, blocks);
        }
        if (!slot.isEmpty()) {
            return isFuelItem(slot) && available.getOrDefault(StackKey.of(slot, true), 0L) >= needed
                    ? new FuelSupply(slot.copyWithCount(1), needed, 0) : null;
        }
        for (var entry : available.entrySet()) {
            if (entry.getValue() < needed) continue;
            ItemStack candidate = entry.getKey().toStack();
            if (isFuelItem(candidate)) return new FuelSupply(candidate, needed, 0);
        }
        return null;
    }

    record FuelSupply(ItemStack fuel, int loose, int blocks) {}

    private static boolean isFuelItem(ItemStack stack) { return stack.is(Items.LAPIS_LAZULI) || stack.is(FUEL_TAG); }

    private static int fuelInMachine(BlockEntity be, IItemHandler handler) {
        int residual = Math.max(0, readIntField(be, 0, "residualDye"));
        ItemStack fuel = handler.getStackInSlot(FUEL_SLOT);
        return residual + (hasUsableFuel(be, fuel) ? fuel.getCount() : 0);
    }

    private void refundFuel(ItemStack stack) {
        if (stack.isEmpty()) return;
        ItemStack leftover = refundMaterial(player, stack);
        if (!leftover.isEmpty() && player != null) ItemHandlerHelper.giveItemToPlayer(player, leftover);
    }

    @Nullable private static IItemHandler getInventory(@Nullable BlockEntity be) { return findItemHandler(be, "inventory"); }
    private static int getCookingProgress(BlockEntity be) { return Math.max(0, readIntField(be, Integer.MAX_VALUE, "cookingTotalTime")); }

    private static boolean hasUsableFuel(BlockEntity be, ItemStack stack) {
        if (be == null || stack == null || stack.isEmpty()) return false;
        MethodHandle mh = Reflect.methodHandle(be.getClass(), "isFuel", ItemStack.class);
        return Boolean.TRUE.equals(Reflect.callWithArgs(mh, be, stack));
    }

    record PreparedMaterials(List<ItemStack> inputs, ItemStack container) {
        PreparedMaterials {
            inputs = List.copyOf(inputs);
            container = container == null ? ItemStack.EMPTY : container.copy();
        }
    }

    @Nullable
    static PreparedMaterials splitPreparedMaterials(List<ItemStack> materials, int inputCount, ItemStack requiredContainer) {
        if (materials == null || inputCount < 0) return null;
        boolean hasContainer = requiredContainer != null && !requiredContainer.isEmpty();
        if (materials.size() != inputCount + (hasContainer ? 1 : 0)) return null;
        List<ItemStack> inputs = new ArrayList<>(inputCount);
        for (int i = 0; i < inputCount; i++) {
            ItemStack mat = materials.get(i);
            if (mat == null || mat.isEmpty()) return null;
            inputs.add(mat);
        }
        if (!hasContainer) return new PreparedMaterials(inputs, ItemStack.EMPTY);
        ItemStack container = materials.get(inputCount);
        return container != null && !container.isEmpty() && ItemStack.isSameItem(container, requiredContainer)
                ? new PreparedMaterials(inputs, container.copy()) : null;
    }
}
