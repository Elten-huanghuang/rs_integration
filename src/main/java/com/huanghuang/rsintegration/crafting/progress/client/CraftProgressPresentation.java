package com.huanghuang.rsintegration.crafting.progress.client;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureDiagnosis;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftOutputProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.util.SharedText;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Locale;

/** Shared status, quantity and position rules for both HUD renderers. */
final class CraftProgressPresentation {
    private CraftProgressPresentation() {}

    static double horizontalPosition() {
        var option = RSIntegrationConfig.PLANNING_HUD_HORIZONTAL_POSITION;
        return RSIntegrationConfig.CLIENT_SPEC.isLoaded() ? option.get() : option.getDefault();
    }

    static double verticalPosition() {
        var option = RSIntegrationConfig.PLANNING_HUD_VERTICAL_POSITION;
        return RSIntegrationConfig.CLIENT_SPEC.isLoaded() ? option.get() : option.getDefault();
    }

    static String hudQuantity(ItemStack target) {
        return target.isEmpty() ? "" : FluidTokenRenderer.compactQuantity(target, target.getCount());
    }

    static String hudQuantity(CraftProgressSnapshot snapshot, ItemStack target) {
        CraftOutputProgress progress = snapshot.outputProgress();
        if (!progress.known()) return hudQuantity(target);
        return CompactQuantityFormat.format(progress.completed()) + "/"
                + CompactQuantityFormat.format(progress.total())
                + (FluidTokenItem.isToken(target) ? " mB" : "");
    }

    static int hudProgressPercent(CraftProgressSnapshot snapshot) {
        CraftOutputProgress progress = snapshot.outputProgress();
        if (!progress.known()) return progressPercent(snapshot);
        int percent = (int) (progress.completed() * 100.0 / progress.total());
        return Math.min(snapshot.result() == CraftProgressSnapshot.Result.SUCCEEDED ? 100 : 99, percent);
    }

    static Component hudHint(Component key, int plans, int running) {
        return Component.translatable("rsi.progress.hud.combined", key, plans, running);
    }

    static Component hudProgress(CraftProgressSnapshot snapshot) {
        if (snapshot.totalNodes() > 1) {
            return SharedText.CRAFT_STEPS.text(
                    snapshot.completedNodes(), snapshot.totalNodes());
        }
        if (!snapshot.outputProgress().known() && snapshot.nodes().size() == 1) {
            CraftProgressSnapshot.NodeProgress node = snapshot.nodes().get(0);
            if (node.totalOperations() > 1) {
                return Component.translatable("rsi.progress.summary_operations",
                        node.completedOperations(), node.totalOperations());
            }
        }
        return Component.empty();
    }

    static Component hudDetail(CraftProgressSnapshot snapshot) {
        return hudDetail(snapshot, stepWithReason(snapshot));
    }

    static Component hudDetail(CraftProgressSnapshot snapshot, @Nullable CraftProgressSnapshot.NodeProgress step) {
        if (snapshot.result() == CraftProgressSnapshot.Result.FAILED
                || snapshot.result() == CraftProgressSnapshot.Result.WAITING) {
            return detail(snapshot);
        }
        if (snapshot.result() != CraftProgressSnapshot.Result.RUNNING) return Component.empty();
        if (specificReason(snapshot.reason())) {
            return Component.translatable(snapshot.reason().translationKey());
        }
        return step == null ? Component.empty() : Component.translatable(step.reason().translationKey());
    }

    @Nullable
    static CraftProgressSnapshot.NodeProgress stepWithReason(CraftProgressSnapshot snapshot) {
        if (snapshot.result() != CraftProgressSnapshot.Result.RUNNING || specificReason(snapshot.reason())) return null;
        for (CraftProgressSnapshot.NodeProgress node : snapshot.nodes()) {
            if (node.state() != CraftProgressSnapshot.NodeState.SUCCEEDED
                    && node.state() != CraftProgressSnapshot.NodeState.CANCELLED
                    && specificReason(node.reason())) {
                return node;
            }
        }
        return null;
    }

    private static boolean specificReason(CraftProgressSnapshot.Reason reason) {
        return reason != CraftProgressSnapshot.Reason.NONE && reason != CraftProgressSnapshot.Reason.UNKNOWN;
    }

    static Component title(CraftProgressSnapshot.Result result) {
        return Component.translatable(titleKey(result));
    }

    static String titleKey(CraftProgressSnapshot.Result result) {
        return "rsi.progress.status." + result.name().toLowerCase(Locale.ROOT);
    }

    static int accent(CraftProgressSnapshot.Result result) {
        return switch (result) {
            case RUNNING -> 0xFF68A9E8;
            case WAITING -> 0xFFE0B35A;
            case STOPPING -> 0xFFB89AD7;
            case SUCCEEDED -> 0xFF67BE7B;
            case FAILED -> 0xFFE06C75;
            case CANCELLED -> 0xFF929DA5;
        };
    }

    static boolean cancellable(CraftProgressSnapshot.Result result) {
        return result == CraftProgressSnapshot.Result.RUNNING
                || result == CraftProgressSnapshot.Result.WAITING;
    }

    static Component detail(CraftProgressSnapshot snapshot) {
        return CraftFailureDiagnosis.progressDetail(snapshot);
    }

    static int progressPercent(CraftProgressSnapshot snapshot) {
        if (snapshot.result() == CraftProgressSnapshot.Result.SUCCEEDED) return 100;
        if (snapshot.totalNodes() <= 0) return 0;
        return Math.max(0, Math.min(99,
                Math.round(snapshot.completedNodes() * 100f / snapshot.totalNodes())));
    }

    /** 单步骤实时完成比例：综合已完成操作数与机器本轮实时加工进度（如熔炉烧制条）。 */
    static float nodeProgressFraction(CraftProgressSnapshot.NodeProgress node) {
        if (node == null) return 0f;
        if (node.state() == CraftProgressSnapshot.NodeState.SUCCEEDED) return 1f;
        if (node.totalOperations() <= 0) return 0f;
        double done = node.completedOperations();
        MachineCycleProgress cycle = node.machineProgress();
        if (node.state() == CraftProgressSnapshot.NodeState.RUNNING && !node.draining()
                && cycle != null && cycle.known()) {
            double cycleFrac = (double) cycle.completedTicks() / cycle.totalTicks();
            double inFlight = cycleFrac * Math.max(1, cycle.reportingMachines());
            done = Math.min(node.totalOperations() - 0.01, done + inFlight);
        }
        return (float) Math.max(0.0, Math.min(1.0, done / node.totalOperations()));
    }

    /** 监控中心总进度百分比：汇总各步骤操作进度与机器本轮进度，避免单步批量加工时长期停在 0%。 */
    static int detailedProgressPercent(CraftProgressSnapshot snapshot) {
        if (snapshot == null) return 0;
        if (snapshot.result() == CraftProgressSnapshot.Result.SUCCEEDED) return 100;
        int totalNodes = Math.max(snapshot.totalNodes(), snapshot.nodes().size());
        if (totalNodes <= 0) return 0;
        if (snapshot.nodes().isEmpty()) return hudProgressPercent(snapshot);

        double sum = 0.0;
        int succeededInList = 0;
        for (CraftProgressSnapshot.NodeProgress node : snapshot.nodes()) {
            if (node.state() == CraftProgressSnapshot.NodeState.SUCCEEDED) succeededInList++;
            sum += nodeProgressFraction(node);
        }
        int extraCompleted = Math.max(0, snapshot.completedNodes() - succeededInList);
        sum += extraCompleted;
        int nodePercent = (int) Math.floor((sum * 100.0) / totalNodes);
        CraftOutputProgress output = snapshot.outputProgress();
        if (output != null && output.known() && totalNodes == 1) {
            int outputPercent = (int) ((output.completed() * 100.0) / output.total());
            nodePercent = Math.max(nodePercent, outputPercent);
        }
        return Math.max(0, Math.min(99, nodePercent));
    }
}
