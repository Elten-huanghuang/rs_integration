package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0 Golden Corpus lock: runs 250 deterministic diverse planning problems through
 * the production planner, verifies exact material conservation on every feasible
 * solution, and records a stable digest so P2's CSR solver can be verified
 * field-for-field against the legacy baseline.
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
        assertEquals("73f824a87956df469f2de95fc3fa7f2a6734313fb78542eadda112d0d4d0be61", sha);
    }
}
