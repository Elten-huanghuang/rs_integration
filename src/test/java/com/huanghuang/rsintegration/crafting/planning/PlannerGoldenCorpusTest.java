package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 运行 250 个固定规划样本，独立复算材料守恒，并锁定当前实现的有序步骤与剩余库存。
 * 摘要用于检测后续结果变化，不能替代与独立旧实现的逐字段对照。
 */
class PlannerGoldenCorpusTest {
    @Test
    void goldenCorpusConservesMaterialsAndProducesStableDigest() {
        List<RsiTestKit.PlannerCase> corpus = RsiTestKit.buildPlannerGoldenCorpus();
        assertEquals(250, corpus.size());

        int feasibleCount = 0;
        StringBuilder digest = new StringBuilder();
        for (RsiTestKit.PlannerCase c : corpus) {
            PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                    c.graph(), c.stock(), c.roots(), 64, 30_000, 4096, Long.MAX_VALUE);
            digest.append(c.index()).append(':')
                    .append(c.kind()).append(':')
                    .append(result.status()).append(':')
                    .append(result.feasible()).append(':')
                    .append(result.steps().size()).append('\n');
            for (PureRecipePlanner.PlannedStep step : result.steps()) {
                digest.append(step.recipeId()).append('|')
                        .append(step.batches()).append('|')
                        .append(materialIdentity(step.demandedOutput())).append('\n');
            }
            digest.append("remaining=").append(result.remaining().size()).append('\n');
            result.remaining().entrySet().stream()
                    .sorted(Comparator.comparing(entry -> materialIdentity(entry.getKey())))
                    .forEach(entry -> digest.append(materialIdentity(entry.getKey()))
                            .append('=').append(entry.getValue()).append('\n'));

            if (!result.feasible()) {
                continue;
            }
            feasibleCount++;

            // Verify every step exists in the graph and total mass is strictly conserved
            // for single-alternative/exact inputs (exact replay check for co_product & dag_diamond).
            if (c.kind().equals("dag_diamond") || c.kind().equals("multi_producer")
                    || c.kind().equals("co_product") || c.kind().equals("cyclic")) {
                Map<MaterialRef, Long> replay = new HashMap<>(c.stock());
                for (PureRecipePlanner.PlannedStep step : result.steps()) {
                    var recipe = c.graph().recipesById().get(step.recipeId());
                    assertTrue(recipe != null, "step recipe missing from graph: " + step.recipeId());
                    assertTrue(step.batches() > 0, "non-positive batch count: " + step);
                    for (var input : recipe.inputs()) {
                        MaterialRef mat = input.alternatives().get(0);
                        replay.merge(mat, -input.count() * step.batches(), Long::sum);
                    }
                    recipe.guaranteedOutputs().forEach((mat, cnt) ->
                            replay.merge(mat, cnt * step.batches(), Long::sum));
                }
                for (var root : c.roots()) {
                    replay.merge(root.alternatives().get(0), -root.count(), Long::sum);
                }
                replay.values().removeIf(v -> v == 0L);
                assertTrue(replay.values().stream().allMatch(v -> v > 0L),
                        "negative balance in case " + c.index() + " (" + c.kind() + "): " + replay);
                assertEquals(replay, result.remaining(),
                        "remaining stock mismatch in case " + c.index() + " (" + c.kind() + ")");
            }
        }

        assertTrue(feasibleCount > 80 && feasibleCount < 230,
                "corpus should contain rich mix of feasible and infeasible cases, got " + feasibleCount);
        String sha = RsiTestKit.sha256Hex(digest.toString());
        assertEquals(184, feasibleCount);
        assertEquals("7c3bebe4f5880c8e378139fe5eec0029fcef029514cf2e32a2f931ae8fe7cd14", sha);
    }

    private static String materialIdentity(MaterialRef material) {
        if (material == null) return "null";
        return material.kind() + "|" + material.resourceId()
                + "|" + material.nbt().length() + ":" + material.nbt()
                + "|" + material.runtimeNbt() + "|" + material.constrainedNbt();
    }
}
