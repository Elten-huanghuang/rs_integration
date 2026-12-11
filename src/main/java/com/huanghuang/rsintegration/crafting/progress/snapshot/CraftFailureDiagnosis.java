package com.huanghuang.rsintegration.crafting.progress.snapshot;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;

import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Result;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 合成失败与异常诊断的唯一解析入口。
 * 失败弹窗、聊天栏通知、侧边浮窗与监控面板共享同一套主因判定、人话原因和排查建议。
 */
public final class CraftFailureDiagnosis {
    private final CraftProgressSnapshot snapshot;
    private final ItemStack target;
    private final List<NodeProgress> abnormalNodes;
    @Nullable private final NodeProgress primaryStep;
    private final Reason headlineReason;
    @Nullable private final FailureReportFinding taskFinding;
    @Nullable private final FailureReportFinding stepFinding;
    @Nullable private final FailureReportFinding headlineFinding;
    @Nullable private final Component headlineUserReason;

    private CraftFailureDiagnosis(
            CraftProgressSnapshot snapshot,
            ItemStack target,
            List<NodeProgress> abnormalNodes,
            @Nullable NodeProgress primaryStep,
            Reason headlineReason,
            @Nullable FailureReportFinding taskFinding,
            @Nullable FailureReportFinding stepFinding,
            @Nullable Component headlineUserReason) {
        this.snapshot = snapshot;
        this.target = target == null ? ItemStack.EMPTY : target;
        this.abnormalNodes = abnormalNodes;
        this.primaryStep = primaryStep;
        this.headlineReason = headlineReason;
        this.taskFinding = taskFinding;
        this.stepFinding = stepFinding;
        this.headlineFinding = stepFinding != null ? stepFinding : taskFinding;
        this.headlineUserReason = headlineUserReason;
    }

    public static CraftFailureDiagnosis analyze(CraftProgressSnapshot snapshot, @Nullable ItemStack target) {
        List<NodeProgress> abnormalNodes = snapshot.nodes().stream()
                .filter(node -> node.state() == NodeState.FAILED || node.reason() != Reason.NONE)
                .sorted(Comparator.comparingInt((NodeProgress node) -> node.state() == NodeState.FAILED ? 0 : 1)
                        .thenComparingInt(NodeProgress::nodeId))
                .toList();
        NodeProgress primaryStep = !abnormalNodes.isEmpty() && abnormalNodes.get(0).state() == NodeState.FAILED
                ? abnormalNodes.get(0) : null;
        Reason headlineReason = snapshot.reason();
        if ((headlineReason == Reason.NONE || headlineReason == Reason.UNKNOWN) && primaryStep != null) {
            headlineReason = primaryStep.reason();
        }
        FailureReportFinding taskFinding = FailureReportFinding.from(snapshot.technicalDetail());
        FailureReportFinding stepFinding = primaryStep == null ? null : FailureReportFinding.from(primaryStep.technicalDetail());
        Component stepUserReason = primaryStep == null
                ? null : CraftFailureUserReason.extract(primaryStep.technicalDetail()).userReason();
        Component taskUserReason = CraftFailureUserReason.extract(snapshot.technicalDetail()).userReason();
        Component headlineUserReason = stepUserReason != null ? stepUserReason : taskUserReason;
        return new CraftFailureDiagnosis(snapshot, target, abnormalNodes, primaryStep, headlineReason,
                taskFinding, stepFinding, headlineUserReason);
    }

    public CraftProgressSnapshot snapshot() {
        return snapshot;
    }

    public ItemStack target() {
        return target;
    }

    public List<NodeProgress> abnormalNodes() {
        return abnormalNodes;
    }

    @Nullable
    public NodeProgress primaryStep() {
        return primaryStep;
    }

    public Reason headlineReason() {
        return headlineReason;
    }

    @Nullable
    public FailureReportFinding taskFinding() {
        return taskFinding;
    }

    @Nullable
    public FailureReportFinding stepFinding() {
        return stepFinding;
    }

    @Nullable
    public FailureReportFinding headlineFinding() {
        return headlineFinding;
    }

    public Component targetName() {
        return target.isEmpty()
                ? Component.translatable("rsi.progress.target_unknown")
                : target.getHoverName();
    }

    public String headlineReasonKey() {
        return headlineFinding != null ? headlineFinding.key() : failureReasonKey(headlineReason);
    }

    public Component headlineReasonText() {
        return headlineUserReason != null
                ? headlineUserReason.copy()
                : Component.translatable(headlineReasonKey());
    }

    public String adviceKey() {
        return headlineFinding != null ? headlineFinding.hint() : hintKey(headlineReason);
    }

    public Component adviceText() {
        return Component.translatable(adviceKey());
    }

    @Nullable
    public Component nodeDistinctReason(NodeProgress node) {
        Component nodeUserReason = CraftFailureUserReason.extract(node.technicalDetail()).userReason();
        if (nodeUserReason != null && (headlineUserReason == null || !nodeUserReason.equals(headlineUserReason))) {
            return nodeUserReason;
        }
        FailureReportFinding nodeFinding = node == primaryStep ? stepFinding : FailureReportFinding.from(node.technicalDetail());
        if (nodeFinding != null && nodeFinding != headlineFinding) {
            return Component.translatable(nodeFinding.key());
        }
        if (nodeFinding == null && nodeUserReason == null && node.reason() != Reason.NONE && node.reason() != headlineReason) {
            return Component.translatable(failureReasonKey(node.reason()));
        }
        return null;
    }

    public static Component machineLocation(String machineLabel) {
        return SharedText.machineLocation(machineLabel);
    }

    /** 失败语境下统一的 Reason -> 人话原因键。 */
    public static String failureReasonKey(Reason reason) {
        if (reason == null) return "rsi.progress.reason.failed_unspecified";
        return switch (reason) {
            case WAITING_MATERIALS -> "rsi.diagnostic.material_availability";
            case MATERIAL_EXTRACTION_FAILED -> "rsi.diagnostic.material_preparation";
            case START_REJECTED -> "rsi.diagnostic.finding.launch_not_confirmed";
            case CONTRACT_INCOMPATIBLE -> "rsi.diagnostic.compatibility_unconfirmed";
            case INTERNAL_ERROR -> "rsi.diagnostic.execution_error";
            case NONE, UNKNOWN -> "rsi.progress.reason.failed_unspecified";
            default -> reason.translationKey();
        };
    }

    /** 统一排查建议键，失败弹窗与监控面板共用。 */
    public static String hintKey(Reason reason) {
        if (reason == null) return "rsi.diagnostic.hint.unknown";
        String hint = switch (reason) {
            case WAITING_MATERIALS, MATERIAL_EXTRACTION_FAILED -> "materials";
            case MACHINE_BUSY, RESOURCE_CONFLICT, OPERATION_BUDGET -> "busy";
            case CHUNK_UNLOADED -> "chunk";
            case CONTRACT_INCOMPATIBLE -> "compatibility";
            case START_REJECTED -> "start_unconfirmed";
            case INPUT_CONFLICT -> "input";
            case OUTPUT_MISSING -> "output";
            case PRODUCTION_TARGET_UNMET -> "production_target";
            case TIMEOUT -> "timeout";
            case NETWORK_UNAVAILABLE -> "network";
            case NO_BOUND_MACHINE -> "binding";
            case SPECIAL_RESOURCE_INSUFFICIENT -> "resource";
            case PLAYER_CANCELLED, PLAYER_OFFLINE, SERVER_STOP -> "stopped";
            default -> "unknown";
        };
        return "rsi.diagnostic.hint." + hint.toLowerCase(Locale.ROOT);
    }

    /** 实时进度与侧边浮窗的统一一句话状态说明。 */
    public static Component progressDetail(CraftProgressSnapshot snapshot) {
        Reason reason = snapshot.reason();
        if (snapshot.result() == Result.FAILED) {
            if (reason == Reason.NONE || reason == Reason.UNKNOWN) {
                for (NodeProgress node : snapshot.nodes()) {
                    if (node.state() == NodeState.FAILED
                            && node.reason() != Reason.NONE
                            && node.reason() != Reason.UNKNOWN) {
                        return Component.translatable(node.reason().translationKey());
                    }
                }
                return Component.translatable("rsi.progress.reason.failed_unspecified");
            }
            return Component.translatable(reason.translationKey());
        }
        if (reason == Reason.NONE) {
            for (NodeProgress node : snapshot.nodes()) {
                if (node.reason() != Reason.NONE) {
                    reason = node.reason();
                    break;
                }
            }
        }
        if (reason != Reason.NONE) {
            return Component.translatable(reason.translationKey());
        }
        return Component.translatable(switch (snapshot.result()) {
            case FAILED -> "rsi.progress.reason.failed_unspecified";
            case CANCELLED -> "rsi.progress.reason.player_cancelled";
            case SUCCEEDED -> "rsi.progress.status.succeeded";
            case STOPPING -> "rsi.progress.status.stopping";
            case WAITING -> "rsi.progress.reason.waiting_materials";
            case RUNNING -> "rsi.progress.reason.none";
        });
    }
}
