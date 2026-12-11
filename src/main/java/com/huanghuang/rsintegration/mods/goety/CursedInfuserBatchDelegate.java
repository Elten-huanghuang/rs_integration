package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Batch delegate for Goety Cursed Infuser (backed by {@link BufferedSlotMachineDelegate}). */
public final class CursedInfuserBatchDelegate extends BufferedSlotMachineDelegate {
    private static final String RECIPE = "com.Polarice3.Goety.common.crafting.CursedInfuserRecipes";
    private static final String PRIMARY_PORT = "goety:primary";

    private GoetyInfuserMachineSupport.Kind machineKind;
    private ItemStack expected = ItemStack.EMPTY;
    private ItemStack queuedInput = ItemStack.EMPTY;
    private ItemStack inputTemplate = ItemStack.EMPTY;
    private BlockEntity activeMachine;
    private int cookingTime;
    private int preparedCapacity = 1;
    private int requestedBatch = 1;
    private final Set<Integer> activeOwnedSlots = new HashSet<>();

    @Override
    public PreparationResult prepare(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        ServerLevel resolved = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (resolved == null) return PreparationResult.fatal("machine dimension unavailable");
        if (!resolved.hasChunkAt(pos)) return PreparationResult.retry("machine chunk unloaded");
        Recipe<?> found = resolved.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null || !RECIPE.equals(found.getClass().getName())) {
            return PreparationResult.fatal("recipe is not a cursed infuser recipe");
        }
        Boolean grim = GoetyInfuserMachineSupport.isGrimRecipe(found);
        if (grim == null) return PreparationResult.fatal("recipe grim flag is unavailable");
        BlockEntity be = resolved.getBlockEntity(pos);
        GoetyInfuserMachineSupport.Kind kind = GoetyInfuserMachineSupport.kindOf(be);
        if (kind == null) return PreparationResult.retry("cursed infuser block entity unavailable");
        if (grim && !kind.acceptsGrimRecipes()) {
            return PreparationResult.fatal("grim recipe requires an upgraded cursed infuser",
                    Component.translatable("rsi.goety.infuser.grim_machine_required"));
        }
        GoetyInfuserMachineSupport.Prerequisite pre = GoetyInfuserMachineSupport.prerequisite(resolved, pos, kind);
        if (pre != GoetyInfuserMachineSupport.Prerequisite.READY) {
            return PreparationResult.fatal("cursed infuser prerequisite is missing",
                    GoetyInfuserMachineSupport.prerequisiteMessage(pre));
        }
        List<ItemStack> slots = GoetyInfuserMachineSupport.recipeItems(be);
        if (slots == null || slots.isEmpty()) return PreparationResult.retry("cursed infuser recipe slots are unavailable");
        int available = countEmptySlots(slots);
        if (available <= 0) return PreparationResult.retry("cursed infuser has no free recipe slot");
        ItemStack result = found.getResultItem(resolved.registryAccess()).copy();
        int duration = GoetyInfuserMachineSupport.cookingTime(found);
        if (result.isEmpty() || duration <= 0) return PreparationResult.fatal("cursed infuser recipe output or duration is invalid");

        this.myLevel = resolved;
        this.myPos = pos.immutable();
        this.recipe = found;
        this.machineKind = kind;
        this.expected = result;
        this.cookingTime = duration;
        this.preparedCapacity = Math.min(kind.recipeCapacity(), available);
        this.requestedBatch = 1;
        this.machineDim = resolved.dimension().location();
        this.machineServer = player.server;
        this.activeOwnedSlots.clear();
        this.queuedInput = ItemStack.EMPTY;
        this.inputTemplate = ItemStack.EMPTY;
        this.activeMachine = null;
        markCraftStarted();
        return PreparationResult.ready();
    }

    @Override public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                             @Nullable ResourceLocation dim, BlockPos pos) {
        return prepare(player, recipeId, dim, pos).state() == PreparationState.READY;
    }

    @Override protected int inputBufferLimit() { return flatBatchCapacity(); }
    @Override public void prepareGraphBatch(int executions) {
        requestedBatch = supportsInputBuffer() ? Math.max(1, Math.min(executions, flatBatchCapacity())) : 1;
    }
    @Override public int prepareFlatBatch(int remainingOperations) {
        return supportsInputBuffer() ? Math.min(Math.max(0, remainingOperations), flatBatchCapacity())
                : (remainingOperations > 0 ? 1 : 0);
    }
    @Override public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        return GoetyInfuserMachineSupport.parallelBatchSize(totalOperations, workerCount, flatBatchCapacity());
    }

    @Override public boolean supportsInputBuffer() {
        return myLevel != null && myPos != null && recipe != null && machineKind != null
                && safeConfigBool(RSIntegrationConfig.ENABLE_GOETY_INFUSER_INPUT_BUFFER);
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.size() != 1 || specs.get(0).isEmpty() || expected.isEmpty()) {
            return InputBufferContract.none();
        }
        ItemStack proto = ingredientPrototype(specs.get(0));
        if (proto.isEmpty()) return InputBufferContract.none();
        int cap = flatBatchCapacity();
        return new InputBufferContract(cap,
                List.of(new InputBufferContract.InputSlot("slot:0", 0, proto, 1, cap, specs.get(0).consumption())),
                List.of(new OutputContract.Port(PRIMARY_PORT, null, expected, expected.getCount(),
                        OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));
    }

    @Override
    public boolean startBufferedOperation(@Nonnull ServerPlayer player, @Nonnull InputBufferPlan plan,
                                           @Nonnull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()
                || plan.inputs().size() != 1 || plan.inputs().get(0).slot() != 0) return false;
        InputBufferPlan.InputSlot input = plan.inputs().get(0);
        if (input.stack().isEmpty() || input.perOperation() != 1 || input.stack().getCount() != plan.operations()) return false;
        InputBufferPlan expectedPlan = inputBufferPlan(plan.operations());
        if (!expectedPlan.enabled() || expectedPlan.operations() != plan.operations()) return false;
        requestedBatch = plan.operations();
        return beginWithMaterial(input.stack(), sharedLedger, true);
    }

    @Override public OutputContract outputContract() {
        if (!supportsInputBuffer() || expected.isEmpty()) return OutputContract.none();
        return new OutputContract(List.of(new OutputContract.Port(PRIMARY_PORT, null, expected, expected.getCount(),
                OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(p -> ItemStack.EMPTY, outputContract());
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (myLevel == null || myPos == null || machineKind == null || !myLevel.hasChunkAt(myPos)
                || GoetyInfuserMachineSupport.kindOf(myLevel.getBlockEntity(myPos)) != machineKind
                || GoetyInfuserMachineSupport.prerequisite(myLevel, myPos, machineKind)
                        != GoetyInfuserMachineSupport.Prerequisite.READY) return false;
        List<ItemStack> slots = GoetyInfuserMachineSupport.recipeItems(myLevel.getBlockEntity(myPos));
        return slots != null && countEmptySlots(slots) > 0;
    }

    @Override public boolean startSingleOperation(ServerPlayer player) { return false; }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials, ExtractionLedger sharedLedger) {
        if (!validateExecutionContext(player) || materials.size() != 1) return false;
        ItemStack mat = materials.get(0);
        if (mat == null || mat.isEmpty() || mat.getCount() != requestedBatch
                || recipe.getIngredients().isEmpty()
                || !recipe.getIngredients().get(0).test(mat.copyWithCount(1))) return false;
        return beginWithMaterial(mat, sharedLedger, false);
    }

    private boolean beginWithMaterial(ItemStack material, ExtractionLedger sharedLedger, boolean requireAllFilled) {
        useSharedLedger(sharedLedger);
        queuedInput = material.copy();
        inputTemplate = material.copyWithCount(1);
        activeOwnedSlots.clear();
        BlockEntity be = myLevel.getBlockEntity(myPos);
        activeMachine = be;
        if (be == null || !fillAvailableSlots(be) || activeOwnedSlots.isEmpty()
                || (requireAllFilled && !queuedInput.isEmpty())) return false;
        markCraftStarted();
        return true;
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (!queuedInput.isEmpty()) return false;
        List<ItemStack> slots = GoetyInfuserMachineSupport.recipeItems(be);
        if (slots == null) return false;
        for (int slot : activeOwnedSlots) {
            if (slot >= 0 && slot < slots.size() && !slots.get(slot).isEmpty()) return false;
        }
        return true;
    }

    @Nonnull @Override
    protected CraftObservation observeMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        if (be != activeMachine || GoetyInfuserMachineSupport.kindOf(be) != machineKind) {
            return failObservation("cursed infuser block entity changed");
        }
        if (GoetyInfuserMachineSupport.prerequisite(level, myPos, machineKind)
                != GoetyInfuserMachineSupport.Prerequisite.READY) {
            return failObservation("cursed infuser prerequisite was removed");
        }
        if (!fillAvailableSlots(be)) return failObservation("cursed infuser rejected queued recipe input");
        if (phase == CraftPhase.WAITING_FOR_START) return workingObservation();
        return isMachineCraftFinished(level, be) ? doneObservation() : workingObservation();
    }

    private boolean fillAvailableSlots(BlockEntity be) {
        List<ItemStack> slots = be == activeMachine ? GoetyInfuserMachineSupport.recipeItems(be) : null;
        if (slots == null) return false;
        List<ItemStack> currentSlots = slots;
        activeOwnedSlots.removeIf(slot -> slot < 0 || slot >= currentSlots.size() || currentSlots.get(slot).isEmpty());
        while (!queuedInput.isEmpty() && countEmptySlots(slots) > 0) {
            boolean[] emptyBefore = new boolean[slots.size()];
            for (int i = 0; i < slots.size(); i++) emptyBefore[i] = slots.get(i).isEmpty();
            int beforeCount = queuedInput.getCount();
            if (!GoetyInfuserMachineSupport.placeRecipeItem(be, machineKind, queuedInput, cookingTime)
                    || queuedInput.getCount() != beforeCount - 1) return false;
            List<ItemStack> updated = GoetyInfuserMachineSupport.recipeItems(be);
            if (updated == null || updated.size() != slots.size()) return false;
            int placedSlot = findNewlyOccupiedSlot(updated, emptyBefore);
            if (placedSlot < 0) return false;
            activeOwnedSlots.add(placedSlot);
            slots = updated;
        }
        return true;
    }

    static int findNewlyOccupiedSlot(List<ItemStack> slots, boolean[] emptyBefore) {
        for (int i = 0, n = Math.min(slots.size(), emptyBefore.length); i < n; i++) {
            if (emptyBefore[i] && !slots.get(i).isEmpty()) return i;
        }
        return -1;
    }

    static int countEmptySlots(List<ItemStack> slots) {
        int count = 0;
        for (ItemStack s : slots) if (s == null || s.isEmpty()) count++;
        return count;
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        List<ItemStack> recovered = new ArrayList<>();
        if (!queuedInput.isEmpty()) recovered.add(queuedInput.copy());
        List<ItemStack> slots = be == activeMachine ? GoetyInfuserMachineSupport.recipeItems(be) : null;
        if (slots != null) {
            for (int slot : activeOwnedSlots) {
                if (slot < 0 || slot >= slots.size()) continue;
                ItemStack stack = slots.get(slot);
                if (sameNonEmpty(stack, inputTemplate)) recovered.add(stack.split(1));
            }
            be.setChanged();
            if (myLevel != null && myPos != null) {
                myLevel.sendBlockUpdated(myPos, myLevel.getBlockState(myPos), myLevel.getBlockState(myPos), 3);
            }
        }
        recordFailureRecoveredInputs(recovered);
        clearLocalState();
    }

    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        recordFailureRecoveredInputs(queuedInput.isEmpty() ? List.of() : List.of(queuedInput));
        clearLocalState();
    }
    @Override protected void clearUnavailableMachineState(@Nullable ServerPlayer player) { clearMissingMachineState(player); }
    @Override public void cleanup(@Nullable ServerPlayer player) { if (markTerminalCleanup()) clearLocalState(); }

    private void clearLocalState() {
        myLevel = null; myPos = null; recipe = null; machineKind = null;
        expected = ItemStack.EMPTY; queuedInput = ItemStack.EMPTY; inputTemplate = ItemStack.EMPTY;
        activeMachine = null; cookingTime = 0; preparedCapacity = 1; requestedBatch = 1;
        activeOwnedSlots.clear();
        resetState();
    }

    @Override
    public ItemStack getExpectedOutput() {
        if (expected.isEmpty()) return null;
        try {
            return expected.copyWithCount(Math.multiplyExact(expected.getCount(), requestedBatch));
        } catch (ArithmeticException e) {
            RsiCore.LOGGER.warn("[RSI-CursedInfuser] Expected output count overflow");
            return null;
        }
    }

    @Override public AABB getOutputCaptureRegion() { return myPos == null ? null : outputCaptureRegion(myPos); }
    static AABB outputCaptureRegion(BlockPos pos) { return new AABB(pos); }

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.OWNED_WORLD_CAPTURE,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.LOCAL_WORLD_ITEMS,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of(BlockPos.ZERO.below()));
    }

    private int flatBatchCapacity() {
        int limit;
        try { limit = RSIntegrationConfig.GOETY_INFUSER_INPUT_BUFFER_LIMIT.get(); }
        catch (IllegalStateException | NullPointerException ignored) { limit = 64; }
        return Math.max(1, Math.min(preparedCapacity, limit));
    }
}
