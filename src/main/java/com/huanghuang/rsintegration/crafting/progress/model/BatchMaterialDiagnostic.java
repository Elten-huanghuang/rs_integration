package com.huanghuang.rsintegration.crafting.progress.model;

import java.util.Optional;
import java.util.regex.Pattern;

/** 用已有诊断字段传递批量校验数据，兼容旧版进度包。 */
public record BatchMaterialDiagnostic(long requestedCrafts, long availableCrafts, String candidateIngredient) {
    private static final Pattern DETAIL = Pattern.compile(
            "(?:Graph step [0-9]+ failed: )?(?:[a-z0-9_.-]+:[a-z0-9_./-]+: )?"
                    + "batch_material_check requested=([0-9]{1,19}) available=([0-9]{1,19})"
                    + "(?: candidate=([a-z0-9_.-]+:[a-z0-9_./-]+))?");

    public String technicalDetail() {
        return "batch_material_check requested=" + requestedCrafts + " available=" + availableCrafts
                + (candidateIngredient == null ? "" : " candidate=" + candidateIngredient);
    }

    public static Optional<BatchMaterialDiagnostic> read(String detail) {
        if (detail == null) return Optional.empty();
        var match = DETAIL.matcher(detail);
        if (!match.matches()) return Optional.empty();
        try {
            long requested = Long.parseLong(match.group(1));
            long available = Long.parseLong(match.group(2));
            if (requested <= available) return Optional.empty();
            return Optional.of(new BatchMaterialDiagnostic(requested, available, match.group(3)));
        } catch (NumberFormatException invalidCount) {
            return Optional.empty();
        }
    }
}
