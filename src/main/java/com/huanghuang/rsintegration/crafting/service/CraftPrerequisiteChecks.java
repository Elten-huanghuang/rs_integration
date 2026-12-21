package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 服务端预览检查在模组通用初始化时注册。预览结果只用于展示和方案判定；
 * 发料前仍以实际所选绑定的 IBatchDelegate.PreparationResult 为执行准入。
 */
public final class CraftPrerequisiteChecks {
    public static final CraftPrerequisiteChecks SERVER = new CraftPrerequisiteChecks();

    private final Map<String, PreviewRule> previews = new HashMap<>();
    private final Map<String, CandidateCheck> candidates = new HashMap<>();
    private final Map<MagicResourceKind, TotalsCheck> totals = new EnumMap<>(MagicResourceKind.class);

    public CraftPrerequisiteChecks() {}

    public record Binding(
            ServerPlayer player, Recipe<?> recipe, @Nullable ResourceLocation dimension,
            @Nullable BlockPos position, @Nullable CraftStorageEndpoint endpoint) {}

    public enum PreviewDecision { INFORMATION, BLOCKED }

    public record Preview(List<Component> warnings, PreviewDecision decision) {
        private static final Preview EMPTY = info(List.of());

        public Preview {
            warnings = List.copyOf(warnings);
        }

        public static Preview info(List<Component> warnings) {
            return new Preview(warnings, PreviewDecision.INFORMATION);
        }

        public static Preview of(List<Component> warnings, boolean blocked) {
            return blocked ? new Preview(warnings, PreviewDecision.BLOCKED) : info(warnings);
        }

        public boolean blocked() {
            return decision == PreviewDecision.BLOCKED;
        }
    }

    @FunctionalInterface
    public interface PreviewCheck {
        Preview inspect(Binding binding, List<PlanStep> steps);
    }

    @FunctionalInterface
    public interface AdvisoryCheck {
        List<Component> inspect(ServerPlayer player, Recipe<?> recipe,
                                @Nullable ResourceLocation dimension, @Nullable BlockPos position);
    }

    public void registerAdvisory(AdvisoryCheck check, String... types) {
        registerPreview((binding, steps) -> Preview.info(check.inspect(binding.player(),
                binding.recipe(), binding.dimension(), binding.position())), false, types);
    }

    public void registerPreview(PreviewCheck check, boolean checkIntermediate, String... types) {
        var rule = new PreviewRule(check, checkIntermediate);
        for (String type : types) register(previews, type, rule);
    }

    public boolean checksIntermediate(String type) {
        var rule = previews.get(type);
        return rule != null && rule.checkIntermediate();
    }

    public Preview preview(String type, Binding binding, List<PlanStep> steps) {
        var rule = previews.get(type);
        return rule == null ? Preview.EMPTY : rule.check().inspect(binding, steps);
    }

    private record PreviewRule(PreviewCheck check, boolean checkIntermediate) {}

    public record CandidateResult(List<MachineCandidateView> candidates, List<Component> warnings) {
        private static final CandidateResult EMPTY = new CandidateResult(List.of(), List.of());

        public CandidateResult {
            candidates = List.copyOf(candidates);
            warnings = List.copyOf(warnings);
        }

        public boolean noReadyMachine() {
            return !candidates.isEmpty() && candidates.stream()
                    .noneMatch(candidate -> candidate.state() == MachineCandidateView.State.READY);
        }

        public boolean blocksPreview() {
            return noReadyMachine() && candidates.stream()
                    .noneMatch(candidate -> candidate.state() == MachineCandidateView.State.TEMPORARY);
        }
    }

    @FunctionalInterface
    public interface CandidateCheck {
        CandidateResult inspect(Binding binding);
    }

    public void registerCandidates(String type, CandidateCheck check) {
        register(candidates, type, check);
    }

    boolean checksCandidates(String type) {
        return candidates.containsKey(type);
    }

    public CandidateResult candidates(@Nullable String type, Binding binding) {
        var check = candidates.get(type);
        return check == null ? CandidateResult.EMPTY : check.inspect(binding);
    }

    public record TotalsContext(Binding binding, ResourceLocation recipeId, int repeatCount,
                                List<PlanStep> steps, Map<StackKey, Long> available,
                                Map<MagicResourceKind, Long> plannedCosts) {
        @Nullable
        public Recipe<?> recipe(PlanStep step) {
            return binding.player().serverLevel().getRecipeManager().byKey(step.recipeId()).orElse(null);
        }
    }

    public record TotalsResult(List<Component> warnings, boolean insufficient) {
        public TotalsResult {
            warnings = List.copyOf(warnings);
        }
    }

    @FunctionalInterface
    public interface TotalsCheck {
        TotalsResult inspect(TotalsContext context);
    }

    public void registerTotals(MagicResourceKind kind, TotalsCheck check) {
        register(totals, kind, check);
    }

    public List<TotalsResult> totals(TotalsContext context) {
        return totals.values().stream().map(check -> check.inspect(context)).toList();
    }

    private static <K, V> void register(Map<K, V> registry, K key, V value) {
        if (registry.putIfAbsent(key, value) != null) {
            throw new IllegalStateException("机器检查重复注册：" + key);
        }
    }
}

