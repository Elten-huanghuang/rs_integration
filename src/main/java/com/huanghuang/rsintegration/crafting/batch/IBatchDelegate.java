package com.huanghuang.rsintegration.crafting.batch;

import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.core.RegistryAccess;
import com.huanghuang.rsintegration.api.execution.CancelReason;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.CraftNode.MachineTarget;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

public interface IBatchDelegate extends ProductionExpectation {

    MachineOperation machineOperation();

    /** 拒绝不能重放的冻结机器状态，不得退回复用普通委托。 */
    default boolean bindFrozenMachine(MachineTarget target) { return false; }

    /** 是否属于余烬推断等试错型代理。 */
    default boolean isInferenceDelegate() { return false; }

    /** 是否在图节点执行时按规划阶段选定的类别材料布局发料。 */
    default boolean usesPlannedCategoryMaterials() { return false; }

    /** 产物审计只比较物品类型，保留机器写入的附魔、耐久和能力等实际 NBT。 */
    static boolean matchesProducedItem(@Nullable ItemStack actual, @Nullable ItemStack expected) {
        return actual != null && expected != null
                && !actual.isEmpty() && !expected.isEmpty()
                && ItemStack.isSameItem(actual, expected);
    }

    record ExpectedProduction(ItemStack item, int count) implements ProductionExpectation.Expected {
        public ExpectedProduction {
            item = item == null ? ItemStack.EMPTY : item.copyWithCount(1);
            count = Math.max(0, count);
        }
    }

    enum PreparationState {
        READY,
        RETRY,
        FATAL
    }

    record PreparationResult(PreparationState state, String detail,
                             @Nullable Component userMessage) {
        public PreparationResult(PreparationState state, String detail) {
            this(state, detail, null);
        }

        public PreparationResult {
            if (state == null) throw new IllegalArgumentException("preparation state is required");
            detail = detail == null ? "" : detail;
        }

        public static PreparationResult ready() {
            return new PreparationResult(PreparationState.READY, "");
        }

        public static PreparationResult retry(String detail) {
            return new PreparationResult(PreparationState.RETRY, detail);
        }

        public static PreparationResult retry(String detail, Component userMessage) {
            return new PreparationResult(PreparationState.RETRY, detail, userMessage);
        }

        /**
         * 可恢复的机器运行条件尚未满足，例如能量、经验或可补充的 Catalysts 不足。
         * 调度器会等待并重复探测，同时只向玩家提示一次具体原因。
         */
        public static PreparationResult waiting(String detail, Component userMessage) {
            return retry(detail, userMessage);
        }

        public static PreparationResult fatal(String detail) {
            return new PreparationResult(PreparationState.FATAL, detail);
        }

        public static PreparationResult fatal(String detail, Component userMessage) {
            return new PreparationResult(PreparationState.FATAL, detail, userMessage);
        }
    }

    default String describeExecutionState() {
        return "machine_state=unavailable";
    }

    /** 返回最近一次执行观察得到的本轮计时；不得为显示进度额外轮询或推进机器。 */
    default MachineCycleProgress monitorCycleProgress() { return MachineCycleProgress.UNKNOWN; }

    /** 单次物理启动可处理的平面计划重复次数。 */
    default int prepareFlatBatch(int remainingOperations) {
        return remainingOperations > 0 ? 1 : 0;
    }

    /** 通常采用服务端配置的单次工作上限；只有机器能在同一操作租约内完成有界原生批次，才可提高上限。 */
    default int flatBatchOperationLimit(int configuredLimit) {
        return Math.max(1, configuredLimit);
    }

    /** 允许平面多机派发在完成准备后探测原生批量上限。 */
    default boolean expandsFlatBatchOperationLimit() {
        return false;
    }

    /** 在启用执行图产物捕获前告知本次派发的合成次数。 */
    default void prepareGraphBatch(int executions) {
    }

    /** 告知执行图节点的合成总次数，不是当前派发次数。 */
    default void prepareOperationCount(int totalOperations) {
    }

    /** 一次原生事务负责整批投料，材料是扣除机器现货后的整批缺口，不能再按次数相乘。 */
    default boolean usesAtomicMaterialBatch() { return false; }

    /** 声明了批次完整槽位时，委托可以按一次物理事务领取整批份额。 */
    default boolean usesAtomicMaterialBatch(List<InputDemand> inputs) { return usesAtomicMaterialBatch(); }

    /**
     * 默认每次只执行一份配方。批量委托须接收汇总后的材料数量，
     * 并在 {@link #prepareGraphBatch(int)} 后报告对应的总产量。
     */
    default int preferredParallelBatchSize(int totalOperations, int workerCount) {
        return 1;
    }

    /** 仅当机器单次启动能处理多次耗材，同时只安装并归还一份可复用输入时启用。 */
    default boolean supportsReusableBatchAggregation() {
        return false;
    }

    /** 仅允许可一次预装多份材料、每个周期仍逐份消耗的机器启用；默认逐次发料。 */
    default boolean supportsInputBuffer() {
        return false;
    }

    /** 只有确认发料、自主加工、产物容量和失败回收规则的机器，才声明缓冲能力。 */
    @Nonnull
    default InputBufferContract inputBufferContract() {
        return InputBufferContract.none();
    }

    /** 只有 {@link #supportsInputBuffer()} 为真时，才查询本次发料的实际槽位与产物端口。 */
    default InputBufferPlan inputBufferPlan(int requestedOperations) {
        return InputBufferPlan.none();
    }


    /**
     * 最近一次启动失败的稳定详情，供并行组和故障报告展示。
     */
    @Nullable
    default String lastStartFailureDetail() {
        return null;
    }

    boolean validateAndInit(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                            @Nullable ResourceLocation dim, @Nonnull BlockPos pos);

    /** 区分临时与永久的准备失败；旧委托仅返回 false 时，保守按可重试处理。 */
    default PreparationResult prepare(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                      @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        return validateAndInit(player, recipeId, dim, pos)
                ? PreparationResult.ready()
                : PreparationResult.retry("delegate validation did not accept the machine yet");
    }

    /** 在提交材料和发布产物前重新核对非材料条件。 */
    default boolean validateExecutionContext(@Nullable ServerPlayer player) {
        return true;
    }

    /** 可在扣料前核实额外的产物存储能力，例如流体磁盘；返回原因即拒绝本次执行。 */
    @Nullable
    default Component validateOutputStorage(@Nonnull ServerPlayer player) {
        return null;
    }

    /** 通常要求绑定处存在方块实体。直接与世界交互的委托可在核实具体方块后放宽。 */
    default boolean acceptsMachineWithoutBlockEntity(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        return false;
    }

    /** 返回清单时，其数量已包含 {@code executions} 次，不得再次相乘；null 沿用按单次配方计算的契约。 */
    @Nullable
    default List<IngredientSpec> getFlatBatchRequiredMaterials(int executions) {
        return null;
    }

    /**
     * 图批次的精确材料总量，已扣除机器现有库存，执行链不能再次乘执行次数。
     * 返回 null 时沿用单次材料声明；空列表表示整批材料已在机器中。
     */
    @Nullable
    default List<IngredientSpec> getGraphBatchRequiredMaterials(int executions) {
        return null;
    }

    /** 一次操作的材料声明；默认由委托自行取料。 */
    @Nonnull
    default MaterialPlan materialPlan() {
        return MaterialPlan.privateExtraction();
    }

    /** 先设置材料来源偏好，再预留材料。 */
    default void configureMaterialReservation(@Nonnull ExtractionLedger ledger,
                                              @Nonnull ServerPlayer player) {
    }

    @Nullable
    default Component materialReservationFailureMessage(@Nonnull ServerPlayer player) {
        return null;
    }

    /** 独立节点或并行执行组成功结束后，仅归还一次留在机器内的可复用材料。 */
    default void releaseReusableMaterials(@Nonnull ServerPlayer player) {}

    /**
     * 图节点结束时取出仍由机器持有的可复用材料，交给执行链发布或回收。
     * 只能返回实际取出的物品；批次内的单次操作结束时不得调用。
     * 已取出的材料不能再由 {@link #releaseReusableMaterials} 退回仓库。
     */
    default List<ItemStack> collectReusableMaterials(@Nonnull ServerPlayer player) {
        return List.of();
    }

    /**
     * 同一 worker 切换到下一操作实例时移交可复用材料的实际所有权。
     * 后继已完成准备；交接后前驱不得再次退回这些材料。
     * 无法确认机器或材料归属时返回 false，由执行链停止派发并回收。
     */
    default boolean transferReusableMaterialsTo(@Nonnull IBatchDelegate successor) {
        return true;
    }

    /** 是否能接收同一工具槽位中不同 Damage/NBT 的备用物品。 */
    default boolean supportsMixedReusableStock(int inputSlot) { return false; }

    /** 在首次启动的归属边界内接收整份工具库存，后续实例沿用 transferReusableMaterialsTo。 */
    default boolean acceptReusableStock(int inputSlot, List<ItemStack> stock, ExtractionLedger ledger) {
        return stock.size() <= 1;
    }

    /** 机器内部多轮取料且不能共享一次领料时，必须以委托自己的账本调用 {@code startSingleOperation}。 */
    default boolean requiresPrivateLedgerGraphDispatch() {
        return false;
    }

    /** 流体不进入共享物品槽位布局，由当前任务账户交付给委托。 */
    default boolean usesTaskFluidInputs() { return false; }

    /** 委托需要按配方缩小并行能力时，可提供额外的能力边界。 */
    @Nullable
    default BatchConcurrencyCapabilities recipeConcurrency(@Nullable Recipe<?> recipe, RegistryAccess registries) {
        return null;
    }

    /**
     * 未显式声明的委托按产物形态推断并发契约；只有真正无法并行的形态
     * （不发布声明产物、猜配方/世界状态推断）才保持独占。
     */
    @Nonnull
    default BatchConcurrencyCapabilities concurrencyCapabilities() {
        // 未显式声明的委托按真实产物形态推断：
        // - 不发布声明产物（仪式只有世界状态变化）-> 独占；
        // - 产物会掉到世界（祭坛/坩埚等）-> OWNED_WORLD_CAPTURE；
        // - 其余普通机器 -> 机器槽位。
        if (!publishesDeclaredGraphOutputs()) {
            return BatchConcurrencyCapabilities.exclusive();
        }
        if (getExpectedOutput() != null) {
            return BatchConcurrencyCapabilities.ownedWorldCapture();
        }
        return BatchConcurrencyCapabilities.machineSlot();
    }

    /** 仅当观察到失败前本次操作已消耗输入时为真。 */
    default boolean failureConsumesInputs(@Nonnull MachineOperation.CraftObservation observation) {
        return false;
    }

    /** 返回失败清理实际移出的精确物料。null 表示委托未实现回收核算，空列表表示已核算且没有可回收物。 */
    @Nullable
    default List<ItemStack> failureRecoveredInputs() {
        return null;
    }

    @Nullable
    default Component craftFailureMessage(@Nonnull MachineOperation.CraftObservation observation) {
        return null;
    }

    OperationOutputSource outputSource();




    /**
     * 可选的端口数量声明。无论有无端口校核，实物均由同一产物来源移交。
     */
    @Nonnull
    default OutputContract outputContract() {
        return OutputContract.none();
    }

    /** 在统一失败清理前标记取消原因；不知道取消语义的 delegate 保持原行为。 */
    default void prepareCancellation(
            @Nullable ServerPlayer player,
            @Nonnull CancelReason reason
    ) {
    }

    /** 供外部取走产物的检测使用。实体、流体、动态或同步产物无法安全计数时返回 null；按物品类型核对数量，保留实际 NBT。 */
    @Nullable
    default ExpectedProduction getExpectedProduction() {
        return null;
    }

    /** 产物声明用于描述需发布的实际物品。若界面只借物品表示世界状态变化（如升级已放置的机器），返回 false。 */
    default boolean publishesDeclaredGraphOutputs() {
        return true;
    }

    /** 候选被丢弃时，释放准备阶段获取的资源。 */
    default void releasePreparationResources() {
    }

    @Nonnull
    BlockPos getMachinePos();

    /** 物理机器的操作租约坐标；绑定可能落在辅助方块而非机器本体，例如魔力池下方的催化器。 */
    default BlockPos getOperationMachinePos(@Nonnull BlockPos boundPos) {
        BlockPos machinePos = getMachinePos();
        return (machinePos == null ? boundPos : machinePos).immutable();
    }

    /** 只拦截机器生成到世界中的产物，以免被磁铁吸走。槽内产物返回 null；掉落物按物品类型匹配，模板无须带动态 NBT。 */
    @Nullable
    default ItemStack getExpectedOutput() {
        return null;
    }

    /**
     * 仅在 {@link #getExpectedOutput()} 非空时使用。
     * 默认范围靠近机器中心；产物在偏移位置生成的委托应覆盖此方法。
     */
    @Nullable
    default AABB getOutputCaptureRegion() {
        return null;
    }

    /** 重叠范围由拦截器按最近机器分配新掉落物；仅在产物生成位置与机器固定相关时允许重叠。 */
    default boolean allowsOverlappingOutputCaptureOrigins() {
        return false;
    }

    /** 可直接从机器槽取成品时返回 true。依赖世界掉落的委托继续等待拦截，避免过早结束而丢产物。 */
    default boolean canCollectResultWithoutWorldCapture() {
        return false;
    }
}
