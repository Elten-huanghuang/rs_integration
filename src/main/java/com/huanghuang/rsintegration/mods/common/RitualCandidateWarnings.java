package com.huanghuang.rsintegration.mods.common;

import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.CandidateResult;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/** 两种仪式沿用相同的候选祭坛文案。 */
public final class RitualCandidateWarnings {
    private static final int MAX_CANDIDATE_WARNINGS = 32;

    private RitualCandidateWarnings() {}

    public static CandidateResult describe(List<MachineCandidateView> candidates) {
        var result = new CandidateResult(candidates, List.of());
        if (!result.noReadyMachine()) return result;
        List<Component> warnings = new ArrayList<>();
        warnings.add(Component.translatable("rsi.goety.warn.no_ready_altar"));
        for (int i = 0; i < Math.min(candidates.size(), MAX_CANDIDATE_WARNINGS); i++) {
            var candidate = candidates.get(i);
            warnings.add(Component.translatable("rsi.goety.warn.altar_candidate_unavailable",
                    candidate.dimension(), candidate.x(), candidate.y(), candidate.z(), candidate.status()));
        }
        return new CandidateResult(candidates, warnings);
    }
}
