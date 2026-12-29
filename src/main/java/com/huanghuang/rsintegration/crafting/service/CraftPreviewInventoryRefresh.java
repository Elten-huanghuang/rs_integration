package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.server.PreviewInventorySyncManager;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 一次用户请求共用刷新预算；后台路由、响应组装和缓存命中不能各自重置预算。 */
public final class CraftPreviewInventoryRefresh implements CraftPlanResultDispatcher.Sink {
    private static final Logger LOGGER = LogUtils.getLogger();
    private final CraftPlanResultDispatcher.Sink destination;
    private final int maximumRefreshes;
    private final BooleanSupplier currentRequest;
    private final BiPredicate<PlanningSnapshot, PlanResponse> inventoryChanged;
    private final Consumer<PlanningSnapshot> invalidate;
    private final Executor refreshExecutor;
    private final BiConsumer<PlanResponse, CraftPlanResultDispatcher.Sink> restart;
    private final boolean maximumResult;
    private int refreshes;
    private boolean finished;
    private boolean refreshPending;

    public CraftPreviewInventoryRefresh(CraftPlanResultDispatcher.Sink destination, int maximumRefreshes,
                                 BooleanSupplier currentRequest,
                                 BiPredicate<PlanningSnapshot, PlanResponse> inventoryChanged,
                                 Consumer<PlanningSnapshot> invalidate,
                                 Executor refreshExecutor,
                                 BiConsumer<PlanResponse, CraftPlanResultDispatcher.Sink> restart) {
        this(destination, maximumRefreshes, currentRequest, inventoryChanged, invalidate, refreshExecutor, restart, false);
    }

    public CraftPreviewInventoryRefresh(CraftPlanResultDispatcher.Sink destination, int maximumRefreshes,
                                 BooleanSupplier currentRequest,
                                 BiPredicate<PlanningSnapshot, PlanResponse> inventoryChanged,
                                 Consumer<PlanningSnapshot> invalidate,
                                 Executor refreshExecutor,
                                 BiConsumer<PlanResponse, CraftPlanResultDispatcher.Sink> restart,
                                 boolean maximumResult) {
        this.destination = destination;
        this.maximumRefreshes = Math.max(0, maximumRefreshes);
        this.currentRequest = currentRequest;
        this.inventoryChanged = inventoryChanged;
        this.invalidate = invalidate;
        this.refreshExecutor = refreshExecutor;
        this.restart = restart;
        this.maximumResult = maximumResult;
    }

    public static CraftPreviewInventoryRefresh forRequest(ServerPlayer player, @Nullable ResourceLocation dimension,
            @Nullable BlockPos position, long previewGeneration, @Nullable StorageReference storageReference,
            CraftPlanResultDispatcher.Sink destination, boolean maximumResult,
            BiConsumer<PlanResponse, CraftPlanResultDispatcher.Sink> restart) {
        ResourceKey<Level> refreshDimension = dimension == null ? player.serverLevel().dimension()
                : ResourceKey.create(Registries.DIMENSION, dimension);
        BlockPos refreshPosition = position == null ? player.blockPosition() : position;
        return new CraftPreviewInventoryRefresh(destination,
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PREVIEW_INVENTORY_REFRESHES),
                () -> !player.hasDisconnected() && !player.isRemoved()
                        && CraftPlanningRuntime.planRequests().isCurrent(player.getUUID(), previewGeneration),
                (snapshot, plan) -> PlanningStateValidator.previewInventoryChanged(player, snapshot, plan,
                        refreshDimension, refreshPosition,
                        plan.storageReference() == null ? storageReference : plan.storageReference()),
                snapshot -> {
                    CraftPlanningRuntime.planCache().invalidateSnapshot(snapshot);
                    MaterialSources.invalidateFor(player);
                },
                task -> player.getServer().tell(new TickTask(player.getServer().getTickCount(), task)),
                restart, maximumResult);
    }

    public boolean maxCraftableProbe() {
        return destination instanceof CraftPlanResultDispatcher.MaxCraftableProbe;
    }

    @Override
    public void success(PlanResponse plan, PlanningSnapshot snapshot) {
        if (finished || refreshPending) return;
        if (!currentRequest.getAsBoolean()) {
            cancelled(Component.translatable("rsi.plan.failure.planning_cancelled"));
            return;
        }
        if (plan.outcome() == PlanOutcome.UNSUPPORTED_SEMANTICS
                && plan.diagnostics().stream().anyMatch(IntegrationDiagnostic::patternReadOnly)) {
            finished = true;
            destination.success(plan, snapshot);
            return;
        }
        if (maxCraftableProbe() || !maximumResult && plan.graph() != null && PreviewInventorySyncManager.enabled()
                && snapshot.capturedExtensionStock() == null) {
            // 探测共享同一份库存和报价；最终最大值必须在发布前复验。
            finished = true;
            destination.success(plan, snapshot);
            return;
        }
        boolean changed = inventoryChanged.test(snapshot, plan);
        if (changed && refreshes < maximumRefreshes) {
            refreshes++;
            refreshPending = true;
            // 入服务端队列，避免同步缓存命中形成递归；实际启动前再次检查请求是否已被替代。
            refreshExecutor.execute(() -> {
                refreshPending = false;
                if (finished) return;
                if (!currentRequest.getAsBoolean()) {
                    cancelled(Component.translatable("rsi.plan.failure.planning_cancelled"));
                    return;
                }
                try {
                    invalidate.accept(snapshot);
                    restart.accept(plan, this);
                } catch (RuntimeException failure) {
                    // 延后任务已离开原响应回调的异常边界，仍须给客户端发送终态。
                    LOGGER.error("[RSI-plan] Inventory refresh failed for {}", snapshot.recipeId(), failure);
                    error(PlanOutcome.RUNTIME_UNAVAILABLE,
                            IntegrationDiagnostic.error(IntegrationDiagnosticCode.INTERNAL_ERROR));
                }
            });
            return;
        }
        if (changed && maximumResult) {
            error(PlanOutcome.BUDGET_EXHAUSTED, IntegrationDiagnostic.error(IntegrationDiagnosticCode.MAX_CRAFTABLE_UNKNOWN));
            return;
        }
        finished = true;
        destination.success(changed ? plan.withInventoryChangeNotice() : plan, snapshot);
    }

    @Override
    public void incomplete(PlanResponse plan) {
        if (finished || refreshPending) return;
        if (!currentRequest.getAsBoolean()) {
            cancelled(Component.translatable("rsi.plan.failure.planning_cancelled"));
            return;
        }
        finished = true;
        destination.incomplete(plan);
    }

    @Override
    public void error(PlanOutcome outcome, IntegrationDiagnostic diagnostic) {
        if (finished) return;
        finished = true;
        destination.error(outcome, diagnostic);
    }

    @Override
    public void cancelled(Component message) {
        if (finished) return;
        finished = true;
        destination.cancelled(message);
    }

    @Override
    public void notice(Component message) {
        if (!finished) destination.notice(message);
    }
}
