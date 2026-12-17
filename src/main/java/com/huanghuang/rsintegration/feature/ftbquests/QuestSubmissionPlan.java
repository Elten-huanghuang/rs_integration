package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.QuotedVariant;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.service.PlanGraphProjection;
import com.huanghuang.rsintegration.crafting.service.PlanMaterialSummary;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public record QuestSubmissionPlan(
        QuestSubmissionSnapshot snapshot,
        CraftPlanGraph graph,
        PlanGraphView graphView,
        Map<IngredientKey, PlanResponse.Availability> materials,
        List<String> missing) {

    public QuestSubmissionPlan {
        materials = Map.copyOf(materials);
        missing = List.copyOf(missing);
    }

    public boolean feasible() {
        return feasible(graph, missing);
    }

    private static boolean feasible(CraftPlanGraph graph, List<String> missing) {
        return missing.isEmpty() && graph.unresolvedDemands().isEmpty()
                && graph.rootDemands().stream().noneMatch(root -> root.unresolvedQuantity() > 0);
    }

    /** 零步提交只需各目标的分配，不保留任务谓词、配方图或整个库存快照。 */
    record Direct(QuestSubmissionSnapshot snapshot, List<List<RootAllocation>> allocations,
                  StockSnapshot sourceQuote, long revision) {}

    /** 一次服务端求解的临时结果。只有要发给客户端时才构建展示图和材料明细。 */
    record Prepared(QuestSubmissionSnapshot snapshot, CraftPlanGraph graph, Map<StackKey, Long> available,
                    List<String> missing, StockSnapshot sourceQuote) {
        boolean feasible() {
            return QuestSubmissionPlan.feasible(graph, missing);
        }

        QuestSubmissionPlan preview() {
            var view = PlanGraphProjection.from(graph);
            return new QuestSubmissionPlan(snapshot, graph, view,
                    PlanMaterialSummary.buildGraphNetMaterials(view, available), missing);
        }

        Map<QuotedVariant, Long> quotedAmounts() {
            if (sourceQuote.isEmpty()) return Map.of();
            Map<QuotedVariant, Long> amounts = new HashMap<>();
            for (var edge : graph.allocations()) {
                collect(amounts, edge.source(), edge.material(), edge.quantity());
            }
            for (var root : graph.rootDemands()) {
                for (var edge : root.allocations()) {
                    collect(amounts, edge.source(), edge.material(), edge.quantity());
                }
            }
            return Map.copyOf(amounts);
        }

        private void collect(Map<QuotedVariant, Long> amounts, MaterialSource source, MaterialKey key, long count) {
            if (source instanceof MaterialSource.InitialPool pool && pool.extensionId() != null) {
                var stack = StackKey.fromCanonical(key.item(), key.tag());
                amounts.merge(sourceQuote.quotedVariant(pool.extensionId(), stack), count, Math::addExact);
            }
        }

        Direct direct(Map<QuotedVariant, Long> amounts) {
            if (!graph.nodes().isEmpty() || !feasible()) throw new IllegalStateException("Not a direct submission");
            return new Direct(snapshot, graph.rootDemands().stream().map(RootDemand::allocations).toList(),
                    sourceQuote.forQuotedVariants(amounts.keySet()), graph.planningRevision());
        }
    }
}
