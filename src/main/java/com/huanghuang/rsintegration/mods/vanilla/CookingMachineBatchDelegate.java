package com.huanghuang.rsintegration.mods.vanilla;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.phys.AABB;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.machine.FurnaceMachineAccess;
import com.huanghuang.rsintegration.mods.bd.BdFurnaceBatchDelegate;
import com.huanghuang.rsintegration.mods.bd.BdFurnaceOutputHook;
import com.huanghuang.rsintegration.mods.betterfurnaces.BetterFurnaceBatchDelegate;
import com.huanghuang.rsintegration.mods.betterfurnaces.BetterFurnaceHook;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/** Selects the physical delegate for cooking recipes without eagerly loading optional mods. */
public final class CookingMachineBatchDelegate extends AbstractBatchDelegate {
    @Override
    public MaterialPlan materialPlan() {
        return active().materialPlan();
    }


    private static final String IRON_DELEGATE =
            "com.huanghuang.rsintegration.mods.ironfurnaces.IronFurnacesBatchDelegate";

    private IBatchDelegate delegate;

    @Override
    public PreparationResult prepare(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        if (delegate != null) delegate.releasePreparationResources();
        delegate = selectDelegate(player, dim, pos);
        if (delegate == null) return PreparationResult.retry("unsupported cooking machine");
        // 子委托在准备阶段才创建，先沿用执行链选中的存储端。
        configureChild();
        PreparationResult result = delegate.prepare(player, recipeId, dim, pos);
        if (result.state() == PreparationState.READY) markCraftStarted();
        return result;
    }

    @Override
    public boolean validateAndInit(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        return prepare(player, recipeId, dim, pos).state() == PreparationState.READY;
    }

    @Nullable
    private static IBatchDelegate selectDelegate(ServerPlayer player, @Nullable ResourceLocation dim,
                                                  BlockPos pos) {
        ServerLevel level = ServerLevelLookup.resolveLevel(
                player.server, dim, player);
        if (level == null) return null;
        if (!level.hasChunkAt(pos)) return null;
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof BetterFurnaceHook) {
            return new BetterFurnaceBatchDelegate((candidates, type) -> {
                var choice = VanillaFurnaceFuelPolicy.select(candidates,
                        RSIntegrationConfig.VANILLA_FURNACE_FUEL_PRIORITY.get(), type, 1);
                return choice == null ? ItemStack.EMPTY : choice.fuel();
            });
        }
        if (be instanceof BdFurnaceOutputHook<?>) return new BdFurnaceBatchDelegate();
        if (FurnaceMachineAccess.isIronFurnace(be)) {
            try {
                return (IBatchDelegate) Class.forName(IRON_DELEGATE).getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException | LinkageError exception) {
                RsiCore.LOGGER.error("[RSI-IronFurnaces] Failed to create cooking delegate", exception);
                return null;
            }
        }
        return new VanillaMachineBatchDelegate();
    }

    private IBatchDelegate active() {
        if (delegate == null) throw new IllegalStateException("Cooking delegate has not been prepared");
        return delegate;
    }

    @Override
    public boolean rejectedStartLeavesInputsUntouched() {
        return delegate != null && delegate.machineOperation().rejectedStartLeavesInputsUntouched();
    }

    @Override
    public String lastStartFailureDetail() {
        return delegate == null ? null : delegate.lastStartFailureDetail();
    }

    @Override
    public void advance(ServerLevel level) { active().machineOperation().advance(level); }

    private void configureChild() {
        if (!(delegate instanceof AbstractBatchDelegate child)) return;
        if (machineDim != null) child.setMachineDim(machineDim);
        if (machineServer != null) child.setMachineServer(machineServer);
        if (targetOutput != null) child.setTargetOutput(targetOutput);
        child.setStorageEndpoint(storageEndpoint());
    }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        return active().prepareFlatBatch(remainingOperations);
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        return delegate == null ? super.flatBatchOperationLimit(configuredLimit)
                : delegate.flatBatchOperationLimit(configuredLimit);
    }

    @Override
    public boolean expandsFlatBatchOperationLimit() {
        return delegate != null && delegate.expandsFlatBatchOperationLimit();
    }

    @Override
    public void prepareGraphBatch(int executions) {
        active().prepareGraphBatch(executions);
    }

    @Override
    public void prepareOperationCount(int totalOperations) {
        active().prepareOperationCount(totalOperations);
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        return active().preferredParallelBatchSize(totalOperations, workerCount);
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        configureChild();
        return active().validateExecutionContext(player);
    }

    @Override
    public void setMachineDim(@Nonnull ResourceLocation dim) {
        super.setMachineDim(dim);
        configureChild();
    }

    @Override
    public void setMachineServer(@Nonnull MinecraftServer server) {
        super.setMachineServer(server);
        configureChild();
    }

    @Override
    public void setTargetOutput(@Nullable ItemStack target) {
        super.setTargetOutput(target);
        configureChild();
    }

    @Override
    public boolean acceptsMachineWithoutBlockEntity(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        return delegate != null && delegate.acceptsMachineWithoutBlockEntity(level, pos);
    }

    @Nullable
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        // The graph preflight probes this wrapper before it knows which bound
        // furnace will be selected. Vanilla and Iron Furnaces both isolate
        // inputs/outputs in their own machine slots, so this is a safe
        // capability for that probe; once prepared, preserve the child result.
        return delegate != null
                ? delegate.concurrencyCapabilities()
                : BatchConcurrencyCapabilities.machineSlot();
    }

    @Override
    public boolean supportsInputBuffer() {
        configureChild();
        return delegate != null && delegate.supportsInputBuffer();
    }

    @Nonnull
    @Override
    public InputBufferContract inputBufferContract() {
        configureChild();
        return delegate == null ? InputBufferContract.none() : delegate.inputBufferContract();
    }

    @Nonnull
    @Override
    public InputBufferPlan inputBufferPlan(int requestedOperations) {
        configureChild();
        return delegate == null ? InputBufferPlan.none()
                : delegate.inputBufferPlan(requestedOperations);
    }

    @Override
    protected boolean startOperationImpl(@Nonnull OperationStartContext context) {
        configureChild();
        return active().machineOperation().start(context);
    }

    @Override
    public void bindProduction(TaskOutputReception.Writer writer) {
        configureChild();
        active().machineOperation().bindProduction(writer);
    }

    @Nonnull
    @Override
    protected CraftObservation observeMachineCraft(@Nonnull ServerLevel level,
                                                    @Nonnull BlockEntity be) {
        CraftObservation observation = active().machineOperation().observe(level);
        observedCycle = active().monitorCycleProgress();
        this.phase = observation.phase();
        return observation;
    }


    @Override public OperationOutputSource outputSource() {
        return active().outputSource();
    }




    @Nonnull
    @Override
    public OutputContract outputContract() {
        return active().outputContract();
    }

    @Nullable
    @Override
    public ExpectedProduction getExpectedProduction() {
        return active().getExpectedProduction();
    }

    @Override
    public void releasePreparationResources() {
        if (delegate != null) delegate.releasePreparationResources();
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@Nonnull ServerPlayer player) {
        return delegate == null ? List.of() : delegate.collectReusableMaterials(player);
    }

    @Override
    public boolean transferReusableMaterialsTo(@Nonnull IBatchDelegate successor) {
        if (delegate == null) return true;
        return successor instanceof CookingMachineBatchDelegate next
                && next.delegate != null && delegate.transferReusableMaterialsTo(next.delegate);
    }

    @Override
    public void releaseReusableMaterials(@Nonnull ServerPlayer player) {
        if (delegate != null) delegate.releaseReusableMaterials(player);
        // 失败路径先归还复用材料、后清理机器，不能在失败清理前丢弃子实例。
        if (isTerminalCleanupDone()) delegate = null;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        clearChildState(player);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        clearChildState(player);
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        clearChildState(player);
    }

    private void clearChildState(@Nullable ServerPlayer player) {
        if (delegate != null) {
            delegate.machineOperation().recover(player, "cooking delegate aborted");
            List<ItemStack> recovered = delegate.failureRecoveredInputs();
            if (recovered != null) recordFailureRecoveredInputs(recovered);
        }
        delegate = null;
        resetState();
    }

    @Override
    public void cleanup(@Nonnull ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        if (delegate != null) delegate.machineOperation().cleanup(player);
        // 整个节点稍后才收取或归还可复用材料，子批次结束时仍需保留其所有权。
        resetState();
    }

    @Nonnull
    @Override
    public BlockPos getMachinePos() {
        return active().getMachinePos();
    }

    @Nullable
    @Override
    public ItemStack getExpectedOutput() {
        return active().getExpectedOutput();
    }

    @Nullable
    @Override
    public AABB getOutputCaptureRegion() {
        return active().getOutputCaptureRegion();
    }
}
