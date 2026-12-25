package com.huanghuang.rsintegration.crafting.progress.snapshot;
import com.huanghuang.rsintegration.crafting.progress.model.BatchMaterialDiagnostic;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;

import java.util.regex.Pattern;

/** 仅解释有明确定义的服务端记录。未知内容按原样保留供排查。 */
public enum FailureReportFinding {
    MANA_POOL_BINDING("mana_pool_binding", "mana_pool_binding",
            "Plain Mana Pool recipes require a direct Mana Pool binding"),
    NO_MATCHING_MACHINE("no_matching_machine", "binding",
            "No bound machine matches [^\\s]+(?: \\(type=[^)]+\\))?"),
    MISSING_OPERATION_IDENTITY("missing_operation_identity", "integration_start",
            "(?:worker start failed at .+: )?RSI Integration custom operation identity is missing"),
    MACHINE_PREPARATION("machine_preparation", "machine_preparation",
            "integration_machine_preparation_failed(?:: .+)?"),
    LAUNCH_NOT_CONFIRMED("launch_not_confirmed", "start_unconfirmed",
            "(?:Failed to start multi-block craft: [^\\s]+|"
                    + "delegate rejected graph dispatch after start attempt: .+|"
                    + "worker start (?:failed|threw) at .+|"
                    + "execution group rejected graph dispatch|delegate rejected private-ledger graph dispatch)"),
    BATCH_MATERIAL_COMMIT("batch_material_commit", "batch_unconfirmed", "Commit failed after vanilla batch"),
    BATCH_EXECUTION("batch_execution", "batch_unconfirmed",
            "(?:Vanilla batch execution failed|synchronous vanilla execution failed before producing outputs)"),
    LEGACY_BATCH_WAIT("legacy_batch_wait", "materials",
            "Vanilla batch deferred without progress: [^\\s]+: requested=\\d+ available=\\d+(?: bottleneck=[^\\s]+)?"),
    EXECUTION_CONTEXT_CHANGED("execution_context_changed", "execution_context_changed",
            "execution context changed(?: (?:at .+|before .+|during .+))?"),
    DISPATCH_STOPPED("dispatch_stopped", "dispatch_stopped",
            "dispatch stopped by graph scheduler");

    private static final Pattern GRAPH_PREFIX = Pattern.compile("^Graph (?:node|step) [0-9]+ failed: ");
    private static final Pattern LEGACY_COUNTS = Pattern.compile(" requested=([0-9]{1,19}) available=([0-9]{1,19})");
    private final String key;
    private final String hint;
    private final Pattern detail;

    FailureReportFinding(String key, String hint, String detail) {
        this.key = "rsi.diagnostic.finding." + key;
        this.hint = "rsi.diagnostic.hint." + hint;
        this.detail = Pattern.compile(detail);
    }

    public String key() { return key; }

    public String hint() { return hint; }

    public static FailureReportFinding from(String detail) {
        if (detail == null || detail.isBlank()) return null;
        String raw = CraftFailureUserReason.extract(detail).rawTechnicalDetail();
        if (raw.isBlank()) return null;
        String body = GRAPH_PREFIX.matcher(raw).replaceFirst("");
        for (var finding : values()) {
            if (finding.detail.matcher(body).matches()) return finding;
        }
        return null;
    }

    public static BatchMaterialDiagnostic legacyBatchCounts(String detail) {
        if (from(detail) != LEGACY_BATCH_WAIT) return null;
        var counts = LEGACY_COUNTS.matcher(detail);
        if (!counts.find()) return null;
        try {
            return new BatchMaterialDiagnostic(Long.parseLong(counts.group(1)), Long.parseLong(counts.group(2)), null);
        } catch (NumberFormatException invalidCount) {
            return null;
        }
    }
}
