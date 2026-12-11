package com.huanghuang.rsintegration.mods.casualnessdelight;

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
import com.huanghuang.rsintegration.reflection.probes.CasualnessDelightReflection;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;

/** 随意乐事炸锅委托（基于 {@link BufferedSlotMachineDelegate} 内核 + MethodHandle 反射）。 */
public final class DeepFryingPanBatchDelegate extends BufferedSlotMachineDelegate {
    private static final int INPUT_SLOT = 0;
    static final String INPUT_ID = "slot:0";
    private static final String OUTPUT_ID = "casualness_delight:deep_frying_pan:output";

    private ItemStack placedInput = ItemStack.EMPTY;
    private boolean craftStarted;
    private boolean observedCooking;

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.OWNED_WORLD_CAPTURE,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.LOCAL_WORLD_ITEMS,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of());
    }

    @Override public boolean allowsOverlappingOutputCaptureOrigins() { return true; }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, DeepFryingPanBatchDelegate::isSupportedRecipe)) return false;
        BlockEntity be = myLevel.getBlockEntity(pos);
        IItemHandler inventory = getInventory(be);
        if (!CasualnessDelightReflection.isDeepFryingPan(be)
                || inventory == null || inventory.getSlots() <= INPUT_SLOT
                || resultItem().isEmpty()) return false;
        resetOperationState();
        return true;
    }

    public static boolean isSupportedRecipe(@Nullable Recipe<?> candidate) {
        return candidate != null
                && DeepFryingRecipeHandler.RECIPE_CLASS.equals(candidate.getClass().getName())
                && !candidate.isSpecial();
    }

    @Override protected List<IngredientSpec> recipeSlots() { return isSupportedRecipe(recipe) ? super.recipeSlots() : null; }
    @Override public boolean startSingleOperation(ServerPlayer player) { return false; }
    @Override protected int inputBufferLimit() { return safeConfigInt(RSIntegrationConfig.CD_DEEP_FRYING_PAN_INPUT_BUFFER_LIMIT); }

    @Override
    public boolean supportsInputBuffer() {
        if (!safeConfigBool(RSIntegrationConfig.ENABLE_CD_DEEP_FRYING_PAN_INPUT_BUFFER)
                || recipe == null || myLevel == null || myPos == null || !myLevel.hasChunkAt(myPos)) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler inventory = getInventory(be);
        List<IngredientSpec> specs = recipeSlots();
        return CasualnessDelightReflection.isDeepFryingPan(be)
                && inventory != null && inventory.getSlots() > INPUT_SLOT
                && specs != null && specs.size() == 1
                && specs.get(0).count() == 1 && specs.get(0).role() == DemandRole.CONSUMED
                && !ingredientPrototype(specs.get(0)).isEmpty() && !resultItem().isEmpty();
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        IItemHandler inventory = getInventory(myLevel.getBlockEntity(myPos));
        IngredientSpec spec = recipeSlots().get(0);
        ItemStack proto = ingredientPrototype(spec);
        int capacity = Math.max(1, Math.min(inputBufferLimit(), slotCapacity(inventory, INPUT_SLOT, proto)));
        ItemStack result = resultItem();
        return new InputBufferContract(capacity,
                List.of(new InputBufferContract.InputSlot(INPUT_ID, INPUT_SLOT, proto, 1, capacity, spec.consumption())),
                List.of(new OutputContract.Port(OUTPUT_ID, null, result, result.getCount(),
                        OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));
    }

    @Override
    public boolean startBufferedOperation(ServerPlayer player, InputBufferPlan plan, ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled() || plan.operations() <= 0) return false;
        InputBufferPlan.InputSlot input = inputByEntryId(plan, INPUT_ID);
        List<IngredientSpec> specs = recipeSlots();
        if (input == null || specs == null || specs.size() != 1
                || input.consumption().reusableWithinWorkerBatch() || input.perOperation() != 1
                || input.stack().getCount() != plan.operations()
                || !specs.get(0).ingredient().test(input.stack())) return false;
        plannedOperations = plan.operations();
        return startPreparedOperation(player, List.of(input.stack()), sharedLedger);
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials, ExtractionLedger sharedLedger) {
        if (recipe == null || myLevel == null || myPos == null || materials.size() != 1) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler inventory = getInventory(be);
        if (!CasualnessDelightReflection.isDeepFryingPan(be)
                || inventory == null || inventory.getSlots() <= INPUT_SLOT
                || !inventory.getStackInSlot(INPUT_SLOT).isEmpty()) return false;
        ItemStack input = materials.get(0);
        int operations = supportsInputBuffer() ? Math.max(1, plannedOperations) : 1;
        List<IngredientSpec> specs = recipeSlots();
        if (input.isEmpty() || input.getCount() != operations || specs == null || specs.isEmpty()
                || !specs.get(0).ingredient().test(input)) return false;
        if (!callBooleanMethod(be, "isHeated")) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.casualness_delight.no_heat"));
            return false;
        }
        this.player = player;
        this.usingSharedLedger = true;
        if (!addItemToCook(be, input.copy(), player).isEmpty()) return false;
        placedInput = input.copy();
        activeOperations = operations;
        craftStarted = true;
        observedCooking = false;
        forceMachineChunk(myLevel, myPos, true);
        be.setChanged();
        markCraftStarted();
        return true;
    }

    @Override
    protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        if (!CasualnessDelightReflection.isDeepFryingPan(be)) return failObservation("deep frying pan block entity changed");
        ItemStack stored = getStoredStack(be);
        if (!stored.isEmpty() && !sameNonEmpty(stored, placedInput)) return failObservation("deep frying pan input changed");
        if (callBooleanMethod(be, "isCooking")) observedCooking = true;
        return stored.isEmpty() && observedCooking ? doneObservation() : workingObservation();
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        return craftStarted && observedCooking && getStoredStack(be).isEmpty();
    }

    @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> ItemStack.EMPTY, outputContract()); }

    @Override
    public ItemStack getExpectedOutput() {
        ItemStack result = resultItem();
        return result.isEmpty() ? null : result.copyWithCount(expectedOutputCount());
    }

    @Override public OutputContract outputContract() {
        return singlePortOutputContract(OUTPUT_ID, null, OutputContract.Source.WORLD);
    }

    @Override public AABB getOutputCaptureRegion() { return myPos == null ? null : new AABB(myPos).inflate(1.5); }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        List<ItemStack> recovered = new ArrayList<>();
        IItemHandler inventory = getInventory(be);
        if (inventory != null && inventory.getSlots() > INPUT_SLOT) {
            ItemStack current = inventory.getStackInSlot(INPUT_SLOT);
            if (sameNonEmpty(current, placedInput)) {
                ItemStack removed = inventory.extractItem(INPUT_SLOT, current.getCount(), false);
                if (!removed.isEmpty()) {
                    recovered.add(removed.copy());
                    if (!usingSharedLedger) refundToStorageOrPlayer(removed);
                }
            }
            be.setChanged();
        }
        recordFailureRecoveredInputs(recovered);
        forceMachineChunk(myLevel, myPos, false);
        resetOperationState();
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        recordFailureRecoveredInputs(List.of());
        resetOperationState();
        resetState();
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        forceMachineChunk(myLevel, myPos, false);
        resetOperationState();
        resetState();
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        return List.of(Component.translatable("rsi.casualness_delight.heat_warning"));
    }

    private void resetOperationState() {
        placedInput = ItemStack.EMPTY;
        craftStarted = false;
        observedCooking = false;
        plannedOperations = 1;
        activeOperations = 1;
    }

    @Nullable
    private static IItemHandler getInventory(@Nullable BlockEntity be) {
        return CasualnessDelightReflection.isDeepFryingPan(be) ? findItemHandler(be, "getInventory") : null;
    }

    private static ItemStack getStoredStack(BlockEntity be) {
        MethodHandle mh = Reflect.methodHandle(be.getClass(), "getStoredStack");
        Object val = Reflect.call(mh, be);
        if (val instanceof ItemStack stack) return stack;
        IItemHandler inv = getInventory(be);
        return inv == null || inv.getSlots() <= INPUT_SLOT ? ItemStack.EMPTY : inv.getStackInSlot(INPUT_SLOT);
    }

    private static ItemStack addItemToCook(BlockEntity be, ItemStack input, Player player) {
        MethodHandle mh = Reflect.methodHandle(be.getClass(), "addItemToCook", ItemStack.class, Player.class);
        Object val = Reflect.callWithArgs(mh, be, input, player);
        return val instanceof ItemStack stack ? stack : input;
    }
}
