package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.simibubi.create.content.kinetics.crusher.AbstractCrushingRecipe;
import com.simibubi.create.content.kinetics.crusher.CrushingRecipe;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlock;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlockEntity;
import com.simibubi.create.content.kinetics.millstone.MillingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.items.wrapper.RecipeWrapper;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Physical execution delegate for Create 6.0.8 Crushing Wheels
 * ({@link CrushingWheelControllerBlockEntity}), supporting both {@link CrushingRecipe}
 * and {@link MillingRecipe} fallback with strict {@code CRUSHING -> MILLING} priority.
 *
 * <p>Bytecode-verified red lines enforced:</p>
 * <ul>
 *     <li>NEVER calls {@code ProcessingInventory.insertItem(..., true)} ({@code simulate=true}
 *     triggers Create's {@code callback} and pollutes {@code remainingTime}).</li>
 *     <li>Verifies the controller is unoccupied and native recipe lookup matches the requested
 *     recipe before inserting (preventing both wrong-recipe execution and item destruction for
 *     unmatchable items).</li>
 *     <li>仅对输入可堆叠、无容器返还且最大产出可放入输出槽的配方合批。</li>
 *     <li>Intercepts {@code inventory} slots {@code 1..31} when {@code appliedRecipe == true}
 *     right before ejection for 0-drop, 100% ownership-isolated output collection, with a strict
 *     {@code BypassCrushingWheel}-tagged entity fallback for extreme speed-jump edge cases.</li>
 * </ul>
 */
public final class CreateCrushingWheelBatchDelegate extends CreateAbstractBatchDelegate {
    static final int DEFAULT_DURATION = 100;

    private CrushingWheelControllerBlockEntity controller;
    private AbstractCrushingRecipe crushingRecipe;
    private List<RecipeOutputSpec> declaredOutputs = List.of();
    private List<BlockPos> cachedSupportOffsets = List.of();
    private int batchCapacity = 1;
    private int batchOperations = 1;
    private int expectedDuration = DEFAULT_DURATION;
    private long earliestExpectedCompletionTick;
    private float lastObservedRemaining = Float.NaN;
    private boolean sawApplied;
    private boolean outputsIntercepted;
    private List<ItemStack> interceptedOutputs = List.of();
    private Set<UUID> preExistingTaggedEntityIds = Set.of();
    @Nullable
    private Component customFailureMessage;

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                cachedSupportOffsets);
    }

    @Override
    public OutputContract outputContract() {
        if (recipe == null || declaredOutputs.isEmpty()) return OutputContract.none();
        return CreateProcessingOutputSemantics.buildOutputContract(
                recipe.getId(), declaredOutputs, OutputContract.Source.SLOT);
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return candidate instanceof CrushingRecipe || candidate instanceof MillingRecipe;
    }

    @Override
    @Nullable
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        List<IngredientSpec> fromHandler = super.resolveRequiredIngredients(found);
        if (fromHandler != null && !fromHandler.isEmpty()) return fromHandler;
        if (!(found instanceof AbstractCrushingRecipe acr) || !acr.getFluidIngredients().isEmpty()) {
            return null;
        }
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ingredient : acr.getIngredients()) {
            if (ingredient != null && !ingredient.isEmpty()) {
                specs.add(new IngredientSpec(ingredient, 1));
            }
        }
        return specs.isEmpty() ? null : List.copyOf(specs);
    }

    @Override
    protected boolean bindMachine(ServerLevel level, BlockEntity root) {
        if (!(root instanceof CrushingWheelControllerBlockEntity ctrl)) return false;
        this.controller = ctrl;
        CreateCrushingWheelSupport.WheelPair pair = CreateCrushingWheelSupport.findPairedWheels(
                level, ctrl.getBlockPos());
        if (pair != null) {
            BlockPos origin = ctrl.getBlockPos();
            this.cachedSupportOffsets = List.of(
                    pair.firstPos().subtract(origin),
                    pair.secondPos().subtract(origin));
        } else {
            this.cachedSupportOffsets = List.of();
        }
        return true;
    }

    @Override
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel level, BlockPos machinePos) {
        CreateCrushingWheelSupport.WheelPair pair = CreateCrushingWheelSupport.findPairedWheels(
                level, machinePos);
        // 基类默认锁定控制器主坐标，此处补充两侧配对粉碎轮坐标以完成三点锁与领地权限校验。
        return pair == null ? List.of() : pair.positions();
    }

    @Override
    protected List<BlockPos> additionalChunkPositions(ServerLevel level, BlockPos machinePos) {
        // 粉碎轮对可能跨越区块边界，一并纳入 CreateMultiMachineLifecycle 多区块独立保活。
        return auxiliaryLockPositions(level, machinePos);
    }

    @Override
    protected boolean structureValid() {
        if (controller == null || controller.isRemoved() || level == null) return false;
        BlockPos ctrlPos = pos != null ? pos : controller.getBlockPos();
        if (!CreateKineticSupport.isPosLoaded(level, ctrlPos)) return false;
        if (level.getBlockEntity(ctrlPos) != controller) return false;
        BlockState state = level.getBlockState(ctrlPos);
        if (!(state.getBlock() instanceof CrushingWheelControllerBlock)) return false;
        return CreateCrushingWheelSupport.findPairedWheels(level, ctrlPos) != null;
    }

    @Override
    protected boolean inputsIdle() {
        return controller != null && !controller.isOccupied();
    }

    @Override
    protected boolean isPowered() {
        if (controller == null || level == null) return false;
        BlockPos ctrlPos = pos != null ? pos : controller.getBlockPos();
        if (!CreateKineticSupport.isPosLoaded(level, ctrlPos)) return false;
        return CreateCrushingWheelSupport.isControllerValidAndPowered(
                level, ctrlPos, level.getBlockState(ctrlPos), controller);
    }

    @Override
    protected Component unpoweredMessage() {
        if (controller != null && level != null) {
            BlockPos ctrlPos = pos != null ? pos : controller.getBlockPos();
            CreateCrushingWheelSupport.WheelPair pair = CreateCrushingWheelSupport.findPairedWheels(
                    level, ctrlPos);
            if (pair != null && (pair.firstWheel().isOverStressed() || pair.secondWheel().isOverStressed())) {
                return Component.translatable("rsi.create.error.overstressed");
            }
        }
        return Component.translatable("rsi.create.error.crushing_wheels_not_powered");
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        if (!(recipe instanceof AbstractCrushingRecipe acr)) {
            return PreparationResult.fatal("not a crushing or milling recipe",
                    Component.translatable("rsi.create.error.recipe"));
        }
        this.crushingRecipe = acr;
        this.declaredOutputs = CreateProcessingOutputSemantics.declareProcessingOutputs(acr, false);
        this.expectedDuration = effectiveDuration(acr);
        this.batchCapacity = CreateCrushingWheelSupport.batchCapacity(controller.inventory, acr, required);

        // Pre-check MillingRecipe shadowing when every sample item of the ingredient is overridden by CRUSHING.
        if (acr instanceof MillingRecipe mr
                && CreateCrushingWheelSupport.isMillingShadowedByCrushing(level, mr)) {
            return PreparationResult.fatal("milling fallback shadowed by crushing recipe",
                    Component.translatable("rsi.create.error.crushing_recipe_conflict"));
        }
        return PreparationResult.ready();
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        return ParallelBatchSizing.boundedEvenShare(totalOperations, workerCount, batchCapacity);
    }

    @Override
    public void prepareGraphBatch(int executions) {
        if (started) throw new IllegalStateException("粉碎轮已启动，不能调整批量");
        if (executions < 1 || executions > batchCapacity) {
            throw new IllegalArgumentException("粉碎轮批量超出安全范围: " + executions);
        }
        batchOperations = executions;
    }

    @Override
    protected int requiredMaterialCount(IngredientSpec spec) {
        return ParallelBatchSizing.multipliedCount(spec.count(), batchOperations);
    }

    @Override
    protected int outputOperations() {
        return batchOperations;
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (controller == null || crushingRecipe == null || materials.size() != 1) return false;
        ItemStack input = materials.get(0);
        if (input == null || input.isEmpty() || input.getCount() != batchOperations) return false;
        if (controller.isOccupied() || controller.inventory == null) return false;
        if (batchOperations > 1 && (input.hasCraftingRemainingItem()
                || input.getMaxStackSize() < batchOperations
                || controller.inventory.getSlotLimit(0) < batchOperations)) return false;

        // Verify native CRUSHING -> MILLING selection BEFORE touching ProcessingInventory.
        // Never call insertItem(..., simulate=true) because ProcessingInventory invokes callback on simulate!
        Optional<ProcessingRecipe<RecipeWrapper>> nativeMatch =
                CreateCrushingWheelSupport.resolveNativeRecipe(level, input);
        CreateCrushingWheelSupport.SelectionCheck check =
                CreateCrushingWheelSupport.verifyTargetSelection(nativeMatch, crushingRecipe.getId());
        if (check.status() == CreateCrushingWheelSupport.SelectionStatus.SHADOWED_BY_OTHER_RECIPE) {
            customFailureMessage = Component.translatable("rsi.create.error.crushing_recipe_conflict");
            return false;
        }
        if (check.status() == CreateCrushingWheelSupport.SelectionStatus.NO_MATCH) {
            customFailureMessage = Component.translatable("rsi.create.error.crushing_no_recipe");
            return false;
        }

        // 重载后同 ID 的新配方可能有不同的产出上限，拒绝按旧容量投料。
        if (batchOperations > 1 && nativeMatch.orElse(null) != crushingRecipe) return false;

        // 投料前快照出口处已有的本控制器标签实体，防止误收旧手动粉碎残留物。
        preExistingTaggedEntityIds = CreateCrushingWheelSupport.snapshotBypassTaggedEntityIds(
                level, pos, resolveOutputFacing(level, pos));

        ItemStack leftover = controller.inventory.insertItem(0, input.copy(), false);
        if (!leftover.isEmpty()) {
            if (leftover.getCount() < input.getCount()) {
                controller.inventory.clear();
                controller.sendData();
            }
            return false;
        }
        // CrushingWheelControllerBlockEntity.itemInserted does not assign recipeDuration; record it explicitly.
        controller.inventory.recipeDuration = expectedDuration;
        controller.sendData();
        placed(0);
        sawApplied = false;
        outputsIntercepted = false;
        interceptedOutputs = List.of();
        // 原生粉碎轮单 tick 最大步进封顶 20f，计算最早可能的真实完成 tick（供纯概率 0 产出跨 tick 兜底判定）。
        long minTicks = Math.max(1L, (long) Math.ceil(expectedDuration / 20.0D));
        earliestExpectedCompletionTick = level.getGameTime() + minTicks;
        lastObservedRemaining = controller.inventory.remainingTime;
        return true;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (outputsIntercepted) return true;
        if (controller == null || controller.inventory == null) return false;

        if (controller.inventory.appliedRecipe) {
            sawApplied = true;
            consumed = true;
            if (CreateCrushingWheelSupport.shouldInterceptBeforeEject(
                    true, controller.inventory.remainingTime, controller.crushingspeed)) {
                interceptedOutputs = CreateCrushingWheelSupport.interceptOutputSlots(controller.inventory);
                controller.sendData();
                outputsIntercepted = true;
                return true;
            }
            return false;
        }

        // 高转速（如 256 RPM 单 tick 步进 20f，单件 count==1 时 log2(1)==0 同样封顶 20f/tick）或轮询跨 tick 场景：
        // 控制器可能在两次 observe 之间连续完成 applyRecipe() 并以 BypassCrushingWheel 实体吐出且清空 inventory
        // （appliedRecipe 重置为 false）。无论是否观测到 sawApplied，只要检测到本控制器新吐出的专属标签实体即判完成。
        if (controller.inventory.isEmpty()) {
            Direction facing = resolveOutputFacing(current, pos);
            List<ItemStack> ejected = CreateCrushingWheelSupport.collectBypassTaggedEntities(
                    current, pos, facing, preExistingTaggedEntityIds);
            if (!ejected.isEmpty()) {
                interceptedOutputs = ejected;
                sawApplied = true;
                consumed = true;
                outputsIntercepted = true;
                return true;
            }
            // 若此前已观测到 appliedRecipe == true（如纯概率配方本次掷骰 0 产出），或纯概率配方已过最短加工时长且槽空，判完成。
            if (sawApplied || (outputContract().permitsEmptyResult()
                    && current.getGameTime() >= earliestExpectedCompletionTick)) {
                interceptedOutputs = List.of();
                sawApplied = true;
                consumed = true;
                outputsIntercepted = true;
                return true;
            }
        }
        return false;
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        if (!started || outputsIntercepted || sawApplied || controller == null || controller.inventory == null) {
            return false;
        }
        return controller.inventory.isEmpty() && !controller.inventory.appliedRecipe;
    }

    @Override
    protected boolean hasProcessingProgress() {
        if (controller == null || controller.inventory == null) return false;
        float currentRemaining = controller.inventory.remainingTime;
        if (Float.isFinite(currentRemaining)
                && (Float.isNaN(lastObservedRemaining) || currentRemaining < lastObservedRemaining)) {
            lastObservedRemaining = currentRemaining;
            return true;
        }
        return false;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (outputsIntercepted) {
            return MachineCycleProgress.of(expectedDuration, expectedDuration);
        }
        if (controller == null || controller.inventory == null) return MachineCycleProgress.UNKNOWN;
        float duration = controller.inventory.recipeDuration > 0.0F
                ? controller.inventory.recipeDuration
                : expectedDuration;
        return CreateCrushingWheelSupport.computeProgress(
                controller.inventory.remainingTime, duration, controller.inventory.appliedRecipe);
    }

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        if (outputsIntercepted) {
            List<ItemStack> handoff = interceptedOutputs;
            interceptedOutputs = List.of();
            return handoff;
        }
        if (controller != null && controller.inventory != null && controller.inventory.appliedRecipe) {
            List<ItemStack> handoff = CreateCrushingWheelSupport.interceptOutputSlots(controller.inventory);
            controller.sendData();
            outputsIntercepted = true;
            return handoff;
        }
        return List.of();
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        if (controller == null || controller.inventory == null
                || controller.inventory.appliedRecipe || outputsIntercepted) {
            return List.of();
        }
        ItemStack unconsumed = controller.inventory.getStackInSlot(0).copy();
        controller.inventory.clear();
        controller.sendData();
        return unconsumed.isEmpty() ? List.of() : List.of(unconsumed);
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        if (!started) {
            // 启动前被占用时只退回尚未投入的任务材料，不能取走外部放入的物品。
            super.clearUnavailableMachineState(player);
            return;
        }
        // 已截获到内存缓冲或机器已完成应用但尚未交付的产物，经 CreatePhysicalRecovery 安全归还，
        // 即使 player == null 或离线也绝不吞物，且不误报为未消耗原料退款。
        if (outputsIntercepted && !interceptedOutputs.isEmpty()) {
            salvageInterceptedOutputs(player);
        } else if (structureValid() && controller != null && controller.inventory != null
                && controller.inventory.appliedRecipe) {
            consumed = true;
            List<ItemStack> intercepted = CreateCrushingWheelSupport.interceptOutputSlots(controller.inventory);
            controller.sendData();
            returnPhysicalItemsSafely(player, intercepted, pos);
        } else if (structureValid() && controller != null && controller.inventory != null
                && controller.inventory.isEmpty() && !outputsIntercepted) {
            // 若取消恰好落在高速吐出后的同一轮询间隔，顺带抢救本控制器新吐出的专属标签实体。
            List<ItemStack> ejected = CreateCrushingWheelSupport.collectBypassTaggedEntities(
                    level, pos, resolveOutputFacing(level, pos), preExistingTaggedEntityIds);
            if (!ejected.isEmpty()) {
                consumed = true;
                outputsIntercepted = true;
                returnPhysicalItemsSafely(player, ejected, pos);
            }
        }
        super.clearMachineState(be, player);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        salvageInterceptedOutputs(player);
        super.clearMissingMachineState(player);
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        salvageInterceptedOutputs(player);
        super.clearUnavailableMachineState(player);
    }

    private void salvageInterceptedOutputs(@Nullable ServerPlayer player) {
        if (outputsIntercepted && !interceptedOutputs.isEmpty()) {
            consumed = true;
            List<ItemStack> toReturn = interceptedOutputs;
            interceptedOutputs = List.of();
            returnPhysicalItemsSafely(player, toReturn, pos);
        }
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return customFailureMessage != null ? customFailureMessage : super.craftFailureMessage(observation);
    }

    @Override
    protected void onResetSubclassState() {
        controller = null;
        crushingRecipe = null;
        declaredOutputs = List.of();
        cachedSupportOffsets = List.of();
        batchCapacity = 1;
        batchOperations = 1;
        expectedDuration = DEFAULT_DURATION;
        earliestExpectedCompletionTick = 0L;
        lastObservedRemaining = Float.NaN;
        sawApplied = false;
        outputsIntercepted = false;
        interceptedOutputs = List.of();
        preExistingTaggedEntityIds = Set.of();
        customFailureMessage = null;
    }

    private static Direction resolveOutputFacing(ServerLevel current, BlockPos ctrlPos) {
        BlockState state = current.getBlockState(ctrlPos);
        return state != null && state.hasProperty(CrushingWheelControllerBlock.FACING)
                ? state.getValue(CrushingWheelControllerBlock.FACING)
                : Direction.DOWN;
    }

    static int effectiveDuration(@Nullable AbstractCrushingRecipe recipe) {
        if (recipe == null) return DEFAULT_DURATION;
        int duration = recipe.getProcessingDuration();
        return duration > 0 ? duration : DEFAULT_DURATION;
    }
}
