package com.huanghuang.rsintegration.mods.youkaishomecoming.moka;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.mods.common.IdleInventoryEvacuator;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.youkaishomecoming.common.YoukaisHomecomingRecipeHandler;
import com.huanghuang.rsintegration.reflection.probes.YHKReflection;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraftforge.items.IItemHandler;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Batch delegate for Youkais Homecoming Moka Pot (backed by {@link BufferedSlotMachineDelegate}). */
public final class MokaPotBatchDelegate extends BufferedSlotMachineDelegate {
    private static final int INPUT_SLOTS = 4;
    private static final int MEAL_DISPLAY_SLOT = 4;
    private static final int CONTAINER_SLOT = 5;
    private static final int OUTPUT_SLOT = 6;
    private static final int INVENTORY_SIZE = 7;
    private static final String OUTPUT_PORT_ID = "youkaishomecoming:moka:output";

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.machineSlot(); }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos,
                r -> YHKReflection.mokaRecipeClass != null && YHKReflection.mokaRecipeClass.isInstance(r))) {
            return false;
        }
        BlockEntity existing = myLevel.getBlockEntity(pos);
        IItemHandler inv = existing != null && isMokaBE(existing) ? getInventory(existing) : null;
        return inv != null && inv.getSlots() > OUTPUT_SLOT && getCookTime(existing) <= 0;
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        List<Ingredient> ingredients = recipe.getIngredients();
        if (ingredients.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>(ingredients.size() + 1);
        for (Ingredient ing : ingredients) if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        ItemStack container = YoukaisHomecomingRecipeHandler.getMokaOutputContainer(recipe);
        if (!container.isEmpty()) {
            specs.add(new IngredientSpec(Ingredient.of(container.copyWithCount(1)), container.getCount()));
        }
        return specs.isEmpty() ? null : specs;
    }

    @Override protected int inputBufferLimit() { return safeConfigInt(RSIntegrationConfig.MOKA_POT_INPUT_BUFFER_LIMIT); }

    @Override
    public boolean supportsInputBuffer() {
        if (!safeConfigBool(RSIntegrationConfig.ENABLE_MOKA_POT_INPUT_BUFFER)
                || recipe == null || myLevel == null || myPos == null || !myLevel.hasChunkAt(myPos)) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isMokaBE(be)) return false;
        List<IngredientSpec> specs = recipeSlots();
        ItemStack container = YoukaisHomecomingRecipeHandler.getMokaOutputContainer(recipe);
        int ingredientCount = specs == null ? 0 : specs.size() - (container.isEmpty() ? 0 : 1);
        if (ingredientCount <= 0 || ingredientCount > INPUT_SLOTS) return false;
        for (int i = 0; i < ingredientCount; i++) {
            IngredientSpec spec = specs.get(i);
            if (spec == null || spec.isEmpty() || spec.role() != DemandRole.CONSUMED
                    || spec.count() <= 0 || ingredientPrototype(spec).isEmpty()
                    || hasCraftingRemainder(spec)) return false;
        }
        return !resultItem().isEmpty();
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        IItemHandler handler = getInventory(myLevel.getBlockEntity(myPos));
        if (handler == null || handler.getSlots() < INVENTORY_SIZE) return InputBufferContract.none();
        List<IngredientSpec> specs = recipeSlots();
        ItemStack container = YoukaisHomecomingRecipeHandler.getMokaOutputContainer(recipe);
        int ingredientCount = specs.size() - (container.isEmpty() ? 0 : 1);
        List<InputBufferContract.InputSlot> inputs = new ArrayList<>(specs.size());
        for (int i = 0; i < ingredientCount; i++) {
            IngredientSpec spec = specs.get(i);
            ItemStack proto = ingredientPrototype(spec);
            inputs.add(new InputBufferContract.InputSlot("slot:" + i, i, proto, spec.count(),
                    slotCapacity(handler, i, proto), spec.consumption()));
        }
        if (!container.isEmpty()) {
            int idx = specs.size() - 1;
            IngredientSpec spec = specs.get(idx);
            ItemStack proto = ingredientPrototype(spec);
            inputs.add(new InputBufferContract.InputSlot("slot:" + idx, CONTAINER_SLOT, proto,
                    spec.count(), slotCapacity(handler, CONTAINER_SLOT, proto), spec.consumption()));
        }
        ItemStack output = resultItem();
        int operations = bufferedOperationCapacity(inputBufferLimit(), inputs,
                output.getCount(), slotCapacity(handler, OUTPUT_SLOT, output));
        if (operations <= 0) return InputBufferContract.none();
        return new InputBufferContract(operations, inputs, List.of(new OutputContract.Port(
                OUTPUT_PORT_ID, OUTPUT_SLOT, output, output.getCount(),
                OutputContract.Kind.PRIMARY, OutputContract.Source.SLOT)));
    }

    @Override
    public boolean startBufferedOperation(@NotNull ServerPlayer player, @NotNull InputBufferPlan plan,
                                           @NotNull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()) return false;
        List<IngredientSpec> specs = recipeSlots();
        ItemStack container = YoukaisHomecomingRecipeHandler.getMokaOutputContainer(recipe);
        if (specs == null || plan.inputs().size() != specs.size()) return false;
        List<ItemStack> ordered = new ArrayList<>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            InputBufferPlan.InputSlot input = inputByEntryId(plan, "slot:" + i);
            IngredientSpec spec = specs.get(i);
            int expectedSlot = !container.isEmpty() && i == specs.size() - 1 ? CONTAINER_SLOT : i;
            long required = (long) spec.count() * plan.operations();
            if (input == null || input.slot() != expectedSlot || input.consumption().reusableWithinWorkerBatch()
                    || input.perOperation() != spec.count() || required > Integer.MAX_VALUE
                    || input.stack().getCount() != (int) required || !spec.ingredient().test(input.stack())) return false;
            ordered.add(input.stack().copy());
        }
        InputBufferPlan expected = inputBufferPlan(plan.operations());
        if (!expected.enabled() || expected.operations() != plan.operations()) return false;
        plannedOperations = plan.operations();
        activeOperations = plan.operations();
        return startPreparedOperation(player, ordered, sharedLedger);
    }

    @Override public OutputContract outputContract() {
        return singlePortOutputContract(OUTPUT_PORT_ID, OUTPUT_SLOT, OutputContract.Source.SLOT);
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        return runSingleWithPrivateLedger(player, recipeSlots(),
                (p, materials) -> startPreparedOperation(p, materials, null));
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         @Nullable ExtractionLedger sharedLedger) {
        this.player = player;
        if (sharedLedger != null) {
            this.sharedLedger = sharedLedger;
            if (sharedLedger.storageEndpoint() != null) setStorageEndpoint(sharedLedger.storageEndpoint());
            this.usingSharedLedger = true;
        }
        this.craftDone = false;
        this.activeOperations = Math.max(1, plannedOperations);

        forceMachineChunk(myLevel, myPos, true);
        if (!myLevel.hasChunkAt(myPos)) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isMokaBE(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.machine_not_found"));
            return abortStart();
        }
        if (!isHeatedMoka(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.youkaishomecoming.no_heat"));
            return abortStart();
        }
        if (!hasWater() && !MachineWaterSupply.fillProperty(materialAccess(), "youkaishomecoming_moka", 1000,
                storageEndpoint(), player, () -> setWaterProperty(myLevel.getBlockState(myPos), true))) {
            return abortStart();
        }
        IItemHandler handler = getInventory(be);
        if (handler == null || handler.getSlots() < INVENTORY_SIZE || !hasStorageAccess()) return abortStart();
        int evacuated = evacuateIdleInventory(handler, getCookTime(be), this::refundToStorageOrPlayer);
        if (evacuated < 0) return abortStart();
        if (evacuated > 0) be.setChanged();

        List<IngredientSpec> specs = recipeSlots();
        ItemStack container = YoukaisHomecomingRecipeHandler.getMokaOutputContainer(recipe);
        int ingredientCount = specs == null ? 0 : specs.size() - (container.isEmpty() ? 0 : 1);
        if (specs == null || materials.size() != specs.size() || ingredientCount <= 0) return false;

        if (!container.isEmpty()) {
            ItemStack supplied = materials.get(materials.size() - 1);
            IngredientSpec spec = specs.get(specs.size() - 1);
            long required = (long) spec.count() * plannedOperations;
            if (required > Integer.MAX_VALUE || supplied.getCount() != (int) required
                    || !spec.ingredient().test(supplied)
                    || !handler.getStackInSlot(CONTAINER_SLOT).isEmpty()
                    || !handler.insertItem(CONTAINER_SLOT, supplied.copy(), true).isEmpty()) return false;
            if (!handler.insertItem(CONTAINER_SLOT, supplied.copy(), false).isEmpty()) {
                rollbackPlacedInputs(handler, 0, true);
                return false;
            }
        }
        for (int i = 0; i < ingredientCount; i++) {
            ItemStack mat = materials.get(i);
            IngredientSpec spec = specs.get(i);
            long required = (long) spec.count() * plannedOperations;
            if (mat.isEmpty() || required > Integer.MAX_VALUE
                    || mat.getCount() != (int) required || !spec.ingredient().test(mat)) {
                rollbackPlacedInputs(handler, i, !container.isEmpty());
                return false;
            }
            if (!handler.insertItem(i, mat.copy(), false).isEmpty()) {
                rollbackPlacedInputs(handler, i + 1, !container.isEmpty());
                be.setChanged();
                return abortStart();
            }
        }
        be.setChanged();
        markCraftStarted();
        return true;
    }

    private boolean abortStart() {
        forceMachineChunk(myLevel, myPos, false);
        return false;
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        IItemHandler handler = isMokaBE(be) ? getInventory(be) : null;
        if (handler == null) return false;
        ItemStack output = handler.getStackInSlot(OUTPUT_SLOT);
        return sameNonEmpty(output, resultItem()) && output.getCount() >= expectedOutputCount();
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(ServerPlayer player) {
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be == null ? null : getInventory(be);
        if (handler == null) return ItemStack.EMPTY;
        ItemStack result = handler.extractItem(OUTPUT_SLOT, 64, false);
        be.setChanged();
        craftDone = true;
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        recordFailureRecoveredInputs(clearAndRefund());
        resetAfterEnd();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        clearAndRefund();
        resetAfterEnd();
    }

    private void resetAfterEnd() {
        forceMachineChunk(myLevel, myPos, false);
        craftDone = false;
        plannedOperations = 1;
        activeOperations = 1;
        setStorageEndpoint(null);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        ItemStack container = YoukaisHomecomingRecipeHandler.getMokaOutputContainer(recipe);
        if (!container.isEmpty()) {
            warnings.add(Component.translatable("rsi.farmersdelight.container_needed", container.getHoverName()));
        }
        warnings.add(Component.translatable("rsi.youkaishomecoming.heat_warning"));
        return warnings;
    }

    private static boolean hasCraftingRemainder(IngredientSpec spec) {
        if (spec == null || spec.ingredient() == null) return true;
        ItemStack[] candidates = spec.ingredient().getItems();
        if (candidates.length == 0) return true;
        for (ItemStack c : candidates) if (c == null || c.isEmpty() || c.hasCraftingRemainingItem()) return true;
        return false;
    }

    private static void rollbackPlacedInputs(IItemHandler handler, int insertedInputs, boolean containerPlaced) {
        for (int slot = 0; slot < insertedInputs; slot++) {
            ItemStack s = handler.getStackInSlot(slot);
            if (!s.isEmpty()) handler.extractItem(slot, s.getCount(), false);
        }
        if (containerPlaced) {
            ItemStack s = handler.getStackInSlot(CONTAINER_SLOT);
            if (!s.isEmpty()) handler.extractItem(CONTAINER_SLOT, s.getCount(), false);
        }
    }

    private static boolean isMokaBE(BlockEntity be) {
        if (YHKReflection.mokaMakerBEClass == null) return false;
        if (YHKReflection.mokaMakerBEClass.isAssignableFrom(be.getClass())) return true;
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass()) {
            if (YHKReflection.mokaMakerBEClass.getName().equals(c.getName())) return true;
        }
        return false;
    }

    @Nullable private static IItemHandler getInventory(@Nullable BlockEntity be) {
        return findItemHandler(be, "inventory", "getInventory");
    }

    private boolean isHeatedMoka(BlockEntity be) {
        if (callBooleanMethod(be, "isHeated")) return true;
        return isHeatedAt(be);
    }

    @Nullable
    private static BooleanProperty waterProp(BlockState state) {
        for (var prop : state.getProperties()) {
            if (prop.getName().equalsIgnoreCase("water") && prop instanceof BooleanProperty bp) return bp;
        }
        return null;
    }

    private boolean hasWater() {
        BlockState state = myLevel.getBlockState(myPos);
        BooleanProperty bp = waterProp(state);
        return bp == null || state.getValue(bp);
    }

    private boolean setWaterProperty(BlockState state, boolean value) {
        BooleanProperty bp = waterProp(state);
        return bp != null && myLevel.setBlock(myPos, state.setValue(bp, value), 3);
    }

    static int evacuateIdleInventory(IItemHandler handler, int cookTime, Consumer<ItemStack> returnItem) {
        if (handler == null || handler.getSlots() < INVENTORY_SIZE || cookTime > 0) return -1;
        IdleInventoryEvacuator.Result result = IdleInventoryEvacuator.evacuate(
                handler, true, ignored -> IdleInventoryEvacuator.SlotPolicy.RETURN, returnItem);
        return result.cleared() ? result.returnedCount() : -1;
    }

    private static int getCookTime(BlockEntity be) { return be instanceof ContainerData data ? data.get(0) : 1; }

    private List<ItemStack> clearAndRefund() {
        List<ItemStack> recovered = new ArrayList<>();
        if (myLevel == null || myPos == null || !myLevel.hasChunkAt(myPos)) return recovered;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be != null && isMokaBE(be) ? getInventory(be) : null;
        if (handler == null || handler.getSlots() < INVENTORY_SIZE) return recovered;
        for (int slot = 0; slot < INPUT_SLOTS; slot++) {
            ItemStack s = handler.extractItem(slot, 64, false);
            if (!s.isEmpty()) {
                recovered.add(s.copy());
                if (!usingSharedLedger) refundToStorageOrPlayer(s);
            }
        }
        ItemStack container = handler.extractItem(CONTAINER_SLOT, 64, false);
        if (!container.isEmpty()) {
            recovered.add(container.copy());
            if (!usingSharedLedger) refundToStorageOrPlayer(container);
        }
        for (int slot : new int[]{MEAL_DISPLAY_SLOT, OUTPUT_SLOT}) {
            ItemStack out = handler.extractItem(slot, 64, false);
            if (!out.isEmpty()) refundToStorageOrPlayer(out);
        }
        be.setChanged();
        return recovered;
    }
}
