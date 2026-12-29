package com.huanghuang.rsintegration.feature.pattern;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 候选图与已核验执行图明确分离，既有执行图仍是唯一消费/产物分配事实。 */
public final class PatternCertifiedGraph {
    private PatternCertifiedGraph() {}

    public static CraftPlanGraph prepare(PureRecipePlanner.Result result,
            Map<StackKey, ? extends Number> available, PatternDemandGroups.Grouping grouping,
            @Nullable List<ScaledIngredientSpec> terminalInputs) {
        if (grouping.overflowed() || !grouping.unverified().isEmpty() || grouping.groups().isEmpty()
                || !grouping.equals(PatternDemandGroups.collect(grouping.stamp(), result))) {
            throw new IllegalArgumentException("原生委托分组与冻结消费流不一致");
        }
        var leaves = grouping.groups().stream()
                .map(group -> PatternLeaf.pending(grouping.stamp(), group.target(), group.amount())).toList();
        return PurePlanGraphAdapter.preparePatternGraph(result, available, leaves, terminalInputs);
    }

    public static CraftPlanGraph certify(CraftPlanGraph candidate, PatternPreviewBatch batch) {
        if (batch.incomplete() || batch.stock().status() != PatternBatchStock.Status.VERIFIED
                || !batch.stock().deficits().isEmpty() || batch.entries().isEmpty()) {
            throw new IllegalArgumentException("原生计划和共材核验未通过");
        }
        Map<PatternTarget, PatternPreviewBatch.Entry> entries = new HashMap<>();
        for (var entry : batch.entries()) {
            if (entry.preview().status() != NativePatternPreview.Status.OK
                    || !entry.preview().externalVerified() || entry.preview().planFingerprint().isEmpty()
                    || entries.putIfAbsent(entry.target(), entry) != null) {
                throw new IllegalArgumentException("原生委托缺少独立、完整的初始取料凭据");
            }
        }
        Map<FrozenKey, Long> expected = new HashMap<>(batch.stock().sameNetworkRsi());
        List<CraftNode> certified = new ArrayList<>(candidate.nodes().size());
        int leaves = 0;
        for (var node : candidate.nodes()) {
            if (!node.isPatternLeaf()) {
                certified.add(node);
                continue;
            }
            leaves++;
            var leaf = node.patternLeaf();
            var entry = entries.remove(leaf.target());
            if (entry == null || leaf.certified() || entry.amount() != leaf.amount()) {
                throw new IllegalArgumentException("原生证书和已冻结的单组需求不一致");
            }
            var preview = entry.preview();
            preview.external().forEach((material, quantity) -> expected.merge(material, quantity, Math::addExact));
            certified.add(node.certifyPattern(leaf.certify(preview.external(), preview.planFingerprint())));
        }
        if (leaves == 0 || !entries.isEmpty() || !expected.equals(batch.stock().required())) {
            throw new IllegalArgumentException("原生取料凭据与共享库存核验总额不一致");
        }
        var graph = new CraftPlanGraph(candidate.version(), certified, candidate.allocations(),
                candidate.rootDemands(), candidate.unresolvedDemands(), candidate.topologicalOrder(),
                candidate.planningRevision());
        CraftPlanValidator.validate(graph);
        return graph;
    }
}
