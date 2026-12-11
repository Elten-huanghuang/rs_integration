package com.huanghuang.rsintegration.mods.bossesdelight;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.reflection.probes.BossesDelightReflection;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.minecraftforge.items.wrapper.RecipeWrapper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** BOMD 乐事（bosses_delight）灵魂锅批量委托（基于 {@link BufferedSlotMachineDelegate} 内核）。 */
public final class SoulCookingPotBatchDelegate extends BufferedSlotMachineDelegate {
    static final int INPUT_SLOTS = BossesDelightRecipeHandler.INGREDIENTS_AREA;
    static final int CONTAINER_SLOT = BossesDelightRecipeHandler.CONTAINER_SLOT;
    static final int OUTPUT_SLOT = BossesDelightRecipeHandler.OUTPUT_SLOT;
    static final int MEAL_DISPLAY_SLOT = BossesDelightRecipeHandler.MEAL_DISPLAY_SLOT;
    static final int INVENTORY_SIZE = BossesDelightRecipeHandler.INVENTORY_SIZE;

    private static final TagKey<Block> COLD_SOURCES_TAG =
            BlockTags.create(ResourceLocation.fromNamespaceAndPath("bosses_delight", "cold_sources"));
    private static final String OUTPUT_PORT_ID = "bosses_delight:soul_cooking_pot:output";

    private boolean craftObservedWorking;
    private final List<ItemStack> placedInputs = new ArrayList<>();
    private ItemStack placedContainer = ItemStack.EMPTY;

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.machineSlot();
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, SoulCookingPotBatchDelegate::isSupportedRecipe)) return false;
        this.craftObservedWorking = false;
        this.placedInputs.clear();
        this.placedContainer = ItemStack.EMPTY;
        BlockEntity existing = myLevel.getBlockEntity(pos);
        IItemHandler handler = existing != null && isSupportedBlockEntity(existing) ? getInventory(existing) : null;
        return handler != null && handler.getSlots() >= INVENTORY_SIZE;
    }

    public static boolean isSupportedRecipe(Recipe<?> candidate) {
        return BossesDelightRecipeHandler.isSupportedRecipe(candidate);
    }

    private static boolean isSupportedBlockEntity(BlockEntity be) {
        return BossesDelightReflection.isSoulCookingPot(be);
    }

    @Override public boolean startSingleOperation(ServerPlayer player) { return false; }

    @Override
    protected int inputBufferLimit() {
        return safeConfigInt(RSIntegrationConfig.BD_SOUL_COOKING_POT_INPUT_BUFFER_LIMIT);
    }

    @Override
    public boolean supportsInputBuffer() {
        if (!safeConfigBool(RSIntegrationConfig.ENABLE_BD_SOUL_COOKING_POT_INPUT_BUFFER)
                || recipe == null || myLevel == null || myPos == null || !myLevel.hasChunkAt(myPos)) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be != null && isSupportedBlockEntity(be) ? getInventory(be) : null;
        if (handler == null || handler.getSlots() < INVENTORY_SIZE) return false;
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.isEmpty() || specs.size() > INPUT_SLOTS + 1) return false;
        int ingredientCount = specs.size() - (requiredContainer().isEmpty() ? 0 : 1);
        if (ingredientCount <= 0 || ingredientCount > INPUT_SLOTS) return false;
        for (IngredientSpec spec : specs) {
            if (spec == null || spec.isEmpty() || spec.count() != 1
                    || spec.role() != DemandRole.CONSUMED || ingredientPrototype(spec).isEmpty()) return false;
        }
        return hasDistinctIngredientItems(specs, ingredientCount) && !resultItem().isEmpty();
    }

    private static boolean hasDistinctIngredientItems(List<IngredientSpec> specs, int ingredientCount) {
        List<Item> seen = new ArrayList<>(ingredientCount);
        for (int i = 0; i < ingredientCount; i++) {
            ItemStack proto = ingredientPrototype(specs.get(i));
            if (proto.isEmpty() || seen.contains(proto.getItem())) return false;
            seen.add(proto.getItem());
        }
        return true;
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        IItemHandler handler = getInventory(myLevel.getBlockEntity(myPos));
        List<IngredientSpec> specs = recipeSlots();
        if (handler == null || handler.getSlots() < INVENTORY_SIZE || specs == null) return InputBufferContract.none();
        ItemStack container = requiredContainer();
        int ingredientCount = specs.size() - (container.isEmpty() ? 0 : 1);

        List<InputBufferContract.InputSlot> inputs = new ArrayList<>(specs.size());
        for (int i = 0; i < ingredientCount; i++) {
            ItemStack proto = ingredientPrototype(specs.get(i));
            inputs.add(new InputBufferContract.InputSlot("slot:" + i, i, proto, 1,
                    slotCapacity(handler, i, proto), specs.get(i).consumption()));
        }
        if (!container.isEmpty()) {
            inputs.add(new InputBufferContract.InputSlot("slot:" + ingredientCount, CONTAINER_SLOT,
                    container.copyWithCount(1), 1, slotCapacity(handler, CONTAINER_SLOT, container),
                    InputConsumption.consumed()));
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
        if (specs == null || plan.inputs().size() != specs.size()) return false;
        List<ItemStack> ordered = new ArrayList<>(specs.size());
        ItemStack container = requiredContainer();
        for (int i = 0; i < specs.size(); i++) {
            InputBufferPlan.InputSlot input = inputByEntryId(plan, "slot:" + i);
            int expectedSlot = i == specs.size() - 1 && !container.isEmpty() ? CONTAINER_SLOT : i;
            long required = (long) specs.get(i).count() * plan.operations();
            if (input == null || input.slot() != expectedSlot || input.consumption().reusableWithinWorkerBatch()
                    || input.perOperation() != specs.get(i).count() || required > Integer.MAX_VALUE
                    || input.stack().getCount() != (int) required || !specs.get(i).ingredient().test(input.stack())) {
                return false;
            }
            ordered.add(input.stack().copy());
        }
        InputBufferPlan expected = inputBufferPlan(plan.operations());
        if (!expected.enabled() || expected.operations() != plan.operations()) return false;
        plannedOperations = plan.operations();
        return startPreparedOperation(player, ordered, sharedLedger);
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials, ExtractionLedger sharedLedger) {
        this.player = player;
        this.usingSharedLedger = true;
        this.craftDone = false;
        this.craftObservedWorking = false;
        if (recipe == null || myLevel == null || myPos == null || !myLevel.hasChunkAt(myPos)) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be != null && isSupportedBlockEntity(be) ? getInventory(be) : null;
        if (handler == null || handler.getSlots() < INVENTORY_SIZE) return false;
        if (!isHeated(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.bossesdelight.no_cold_source"));
            return false;
        }
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null) return false;
        ItemStack container = requiredContainer();
        int ingredientCount = specs.size() - (container.isEmpty() ? 0 : 1);
        if (ingredientCount <= 0 || ingredientCount > INPUT_SLOTS || materials.size() != specs.size()) return false;
        if (storageEndpoint() == null || !drainExistingContentsAllowingNoExtraction(handler)) return false;
        placedInputs.clear();
        placedContainer = ItemStack.EMPTY;

        int operations = Math.max(1, plannedOperations);
        forceMachineChunk(myLevel, myPos, true);
        int insertedSlots = 0;
        for (int i = 0; i < ingredientCount; i++) {
            ItemStack mat = materials.get(i);
            IngredientSpec spec = specs.get(i);
            long required = (long) spec.count() * operations;
            if (mat.isEmpty() || required > Integer.MAX_VALUE || mat.getCount() != (int) required
                    || !spec.ingredient().test(mat) || !handler.getStackInSlot(i).isEmpty()
                    || !handler.insertItem(i, mat.copy(), true).isEmpty()
                    || !handler.insertItem(i, mat.copy(), false).isEmpty()) {
                return abortStart(handler, insertedSlots);
            }
            placedInputs.add(mat.copy());
            insertedSlots++;
        }
        if (!container.isEmpty()) {
            ItemStack cMat = materials.get(ingredientCount);
            IngredientSpec cSpec = specs.get(specs.size() - 1);
            long required = (long) cSpec.count() * operations;
            if (cMat.isEmpty() || required > Integer.MAX_VALUE || cMat.getCount() != (int) required
                    || !ItemStack.isSameItemSameTags(cMat, container) || !cSpec.ingredient().test(cMat)
                    || !handler.getStackInSlot(CONTAINER_SLOT).isEmpty()
                    || !handler.insertItem(CONTAINER_SLOT, cMat.copy(), true).isEmpty()
                    || !handler.insertItem(CONTAINER_SLOT, cMat.copy(), false).isEmpty()) {
                return abortStart(handler, insertedSlots);
            }
            placedContainer = cMat.copy();
        }
        be.setChanged();
        activeOperations = operations;
        if (!matchesPreparedRecipe(be)) {
            RsiCore.LOGGER.warn("[RSI-Batch-SoulPot] Recipe {} rejected prepared slots at {}", recipe.getId(), myPos);
            return abortStart(handler, insertedSlots);
        }
        markCraftStarted();
        return true;
    }

    private boolean abortStart(IItemHandler handler, int insertedSlots) {
        for (int i = 0; i < insertedSlots; i++) {
            extractOwnedFromSlot(handler, i, placedInputs.size() > i ? placedInputs.get(i) : ItemStack.EMPTY);
        }
        placedInputs.clear();
        extractOwnedFromSlot(handler, CONTAINER_SLOT, placedContainer);
        placedContainer = ItemStack.EMPTY;
        forceMachineChunk(myLevel, myPos, false);
        return false;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private boolean matchesPreparedRecipe(BlockEntity be) {
        IItemHandler handler = getInventory(be);
        if (handler == null || recipe == null || myLevel == null) return false;
        try {
            return ((Recipe) recipe).matches(new RecipeWrapper((IItemHandlerModifiable) handler), myLevel);
        } catch (RuntimeException e) {
            RsiCore.LOGGER.warn("[RSI-Batch-SoulPot] Recipe {} match probe failed", recipe.getId(), e);
            return false;
        }
    }

    @Override
    @NotNull
    protected CraftObservation observeMachineCraft(@NotNull ServerLevel level, @NotNull BlockEntity be) {
        if (!isSupportedBlockEntity(be)) return failObservation("soul cooking pot block entity changed");
        IItemHandler handler = getInventory(be);
        if (handler == null || handler.getSlots() < INVENTORY_SIZE) return failObservation("soul cooking pot inventory unavailable");
        if (!isHeated(be)) return failObservation("soul cooking pot lost its cold source");

        ItemStack output = handler.getStackInSlot(OUTPUT_SLOT);
        if (!output.isEmpty()) {
            if (!isExpectedOutput(output)) return failObservation("soul cooking pot output slot held another item");
            if (output.getCount() >= expectedOutputCount()) return doneObservation();
            craftObservedWorking = true;
            return workingObservation();
        }
        ItemStack meal = handler.getStackInSlot(MEAL_DISPLAY_SLOT);
        if (!meal.isEmpty() && isExpectedOutput(meal)) {
            craftObservedWorking = true;
            return workingObservation();
        }
        if (craftObservedWorking && !hasOwnedInputLeft(handler)) {
            return failObservation("soul cooking pot finished without producing its meal");
        }
        if (!areOwnedInputsPresent(handler)) {
            return failObservation("soul cooking pot inputs changed before the recipe started");
        }
        return new CraftObservation(phase);
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        IItemHandler handler = isSupportedBlockEntity(be) ? getInventory(be) : null;
        if (handler == null || handler.getSlots() < INVENTORY_SIZE) return false;
        ItemStack output = handler.getStackInSlot(OUTPUT_SLOT);
        return !output.isEmpty() && isExpectedOutput(output) && output.getCount() >= expectedOutputCount();
    }

    @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(this::takeResult, outputContract()); }

    @Override public OutputContract outputContract() {
        return singlePortOutputContract(OUTPUT_PORT_ID, OUTPUT_SLOT, OutputContract.Source.SLOT);
    }

    private ItemStack takeResult(ServerPlayer player) {
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be == null ? null : getInventory(be);
        if (handler == null) return ItemStack.EMPTY;
        ItemStack visible = handler.getStackInSlot(OUTPUT_SLOT);
        if (!isExpectedOutput(visible)) return ItemStack.EMPTY;
        ItemStack result = handler.extractItem(OUTPUT_SLOT, Math.min(visible.getCount(), expectedOutputCount()), false);
        if (!result.isEmpty()) be.setChanged();
        craftDone = true;
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        List<ItemStack> recovered = new ArrayList<>();
        if (be != null && isSupportedBlockEntity(be)) {
            IItemHandler handler = getInventory(be);
            if (handler != null && handler.getSlots() >= INVENTORY_SIZE) {
                recovered.addAll(clearOwnedSlots(handler, !usingSharedLedger));
                be.setChanged();
            }
        }
        recordFailureRecoveredInputs(recovered);
        releaseMachineChunk();
        resetLocal();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        placedInputs.clear();
        placedContainer = ItemStack.EMPTY;
        resetLocal();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        if (myLevel != null && myPos != null && myLevel.hasChunkAt(myPos)) {
            BlockEntity be = myLevel.getBlockEntity(myPos);
            IItemHandler handler = be != null && isSupportedBlockEntity(be) ? getInventory(be) : null;
            if (handler != null && handler.getSlots() >= INVENTORY_SIZE) {
                clearOwnedSlots(handler, !usingSharedLedger);
                be.setChanged();
            }
        }
        releaseMachineChunk();
        resetLocal();
    }

    private void resetLocal() {
        craftDone = false;
        craftObservedWorking = false;
        resetState();
    }

    private List<ItemStack> clearOwnedSlots(IItemHandler handler, boolean refundInputs) {
        List<ItemStack> recovered = new ArrayList<>();
        for (int i = 0; i < placedInputs.size(); i++) {
            ItemStack removed = extractOwnedFromSlot(handler, i, placedInputs.get(i));
            if (removed.isEmpty()) continue;
            recovered.add(removed.copy());
            if (refundInputs) refundToStorageOrPlayer(removed);
        }
        ItemStack container = extractOwnedFromSlot(handler, CONTAINER_SLOT, placedContainer);
        if (!container.isEmpty()) {
            recovered.add(container.copy());
            if (refundInputs) refundToStorageOrPlayer(container);
        }
        placedInputs.clear();
        placedContainer = ItemStack.EMPTY;
        for (int slot : new int[]{MEAL_DISPLAY_SLOT, OUTPUT_SLOT}) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty() && isExpectedOutput(stack)) {
                ItemStack removed = handler.extractItem(slot, stack.getCount(), false);
                if (!removed.isEmpty()) {
                    recovered.add(removed.copy());
                    refundToStorageOrPlayer(removed);
                }
            }
        }
        return recovered;
    }

    private static boolean isHeated(BlockEntity be) {
        if (be == null || be.getLevel() == null) return false;
        Level level = be.getLevel();
        BlockPos below = be.getBlockPos().below();
        return level.hasChunkAt(below) && level.getBlockState(below).is(COLD_SOURCES_TAG);
    }

    private boolean hasOwnedInputLeft(IItemHandler handler) {
        for (int i = 0; i < placedInputs.size(); i++) {
            if (sameNonEmpty(handler.getStackInSlot(i), placedInputs.get(i))) return true;
        }
        return false;
    }

    private boolean areOwnedInputsPresent(IItemHandler handler) {
        for (int i = 0; i < placedInputs.size(); i++) {
            if (!sameNonEmpty(handler.getStackInSlot(i), placedInputs.get(i))) return false;
        }
        return true;
    }

    private ItemStack requiredContainer() {
        if (recipe == null) return ItemStack.EMPTY;
        ItemStack container = BossesDelightRecipeHandler.getOutputContainer(recipe);
        return container.isEmpty() ? ItemStack.EMPTY : container.copyWithCount(1);
    }

    @Nullable
    private static IItemHandler getInventory(@Nullable BlockEntity be) {
        return findItemHandler(be, "inventory");
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        ItemStack container = recipe == null ? ItemStack.EMPTY : BossesDelightRecipeHandler.containerForCraft(recipe);
        if (!container.isEmpty()) {
            warnings.add(Component.translatable("rsi.farmersdelight.container_needed", container.getHoverName()));
            warnings.add(Component.translatable("rsi.bossesdelight.container_stays"));
        }
        warnings.add(Component.translatable("rsi.bossesdelight.cold_source_warning"));
        return warnings;
    }
}
