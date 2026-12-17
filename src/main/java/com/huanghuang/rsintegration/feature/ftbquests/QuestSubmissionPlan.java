package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.QuotedVariant;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public record QuestSubmissionPlan(
        QuestSubmissionSnapshot snapshot,
        CraftPlanGraph graph,
        PlanGraphView graphView,
        Map<IngredientKey, PlanResponse.Availability> materials,
        List<String> missing,
        StockSnapshot sourceQuote) {

    public QuestSubmissionPlan(QuestSubmissionSnapshot snapshot, CraftPlanGraph graph, PlanGraphView graphView,
                               Map<IngredientKey, PlanResponse.Availability> materials, List<String> missing) {
        this(snapshot, graph, graphView, materials, missing, StockSnapshot.EMPTY);
    }

    public QuestSubmissionPlan {
        materials = Map.copyOf(materials);
        missing = List.copyOf(missing);
    }

    public boolean feasible() {
        return missing.isEmpty() && graph.unresolvedDemands().isEmpty()
                && graph.rootDemands().stream().noneMatch(root -> root.unresolvedQuantity() > 0);
    }

    Map<QuotedVariant, Long> quotedAmounts() {
        Map<QuotedVariant, Long> amounts = new HashMap<>();
        graphView.visitExtensionAllocations((source, stack, amount) -> amounts.merge(
                sourceQuote.quotedVariant(source, StackKey.of(stack, true)), amount, Math::addExact));
        return Map.copyOf(amounts);
    }
}
