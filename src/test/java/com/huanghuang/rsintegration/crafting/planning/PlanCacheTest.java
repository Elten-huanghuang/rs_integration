package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.feature.pattern.PatternPendingPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import net.minecraft.world.item.Items;

import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternExecutionProof;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import net.minecraft.world.item.crafting.Ingredient;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanCacheTest extends BootstrapTest {
    @Test
    void discardingAPreviewOnlyRevokesThatPlayersRequestEvenWhenTwoRequestsShareAnEntry() {
        var cache = new PlanCache(100);
        var key = key("shared_preview");
        var snapshot = snapshot(key);
        cache.put(key, plan(), snapshot, 1);
        cache.retainForRequest(key.playerId(), 10, snapshot);
        cache.retainForRequest(key.playerId(), 11, snapshot);
        var unrelated = key("other_player");
        var otherSnapshot = snapshot(unrelated);
        cache.put(unrelated, plan(), otherSnapshot, 2);
        cache.retainForRequest(unrelated.playerId(), 10, otherSnapshot);

        cache.discardPreview(key.playerId(), 11);
        assertNull(cache.publishedPlan(key.playerId(), 11));
        assertNotNull(cache.peekForRequest(key, 10));
        assertNotNull(cache.peekForExecution(key));

        cache.discardPreview(key.playerId(), 10);
        assertNull(cache.peekForRequest(key, 10));
        assertNull(cache.peekForExecution(key));
        assertNotNull(cache.peekForRequest(unrelated, 10));
        assertNotNull(cache.get(key, 2));
    }

    @Test
    void replanHintsSurviveTtlButRespectBusinessIdentityAndDoNotConsumeLeases() {
        PlanCache cache = new PlanCache(10);
        PlanCache.Key key = key("replan");
        PlanningSnapshot original = snapshot(key);
        cache.put(key, plan(), original, 1);
        cache.retainForRequest(key.playerId(), 10, original);
        var published = cache.peekForRequest(key, 10);
        assertNull(cache.get(key, 20));
        assertSame(published, cache.findForReplan(key));
        assertSame(published, cache.peekForRequest(key, 10));
        assertNull(cache.findForReplan(new PlanCache.Key(key.playerId(), key.recipeId(), Map.of(), 2, "")));
        assertNull(cache.findForReplan(new PlanCache.Key(key.playerId(), key.recipeId(), Map.of(), 1, "other")));
        assertNull(cache.findForReplan(new PlanCache.Key(key.playerId(), key.recipeId(), Map.of(), 1, "",
                Map.of("slot", "locked"))));
        assertNull(cache.findForReplan(new PlanCache.Key(key.playerId(), key.recipeId(), Map.of(), 1, "",
                Map.of(), new PlanningPreferences(Map.of(), Map.of(), Set.of(key.recipeId())))));
        cache.invalidateSnapshot(original);
        assertSame(published, cache.findForReplan(key));
        assertSame(published, cache.peekForRequest(key, 10));
    }

    @Test
    void publishedRequestsRetainIndependentRoutesBeyondDeduplicationTtl() {
        PlanCache cache = new PlanCache(10);
        PlanCache.Key first = key("first_task");
        PlanCache.Key second = new PlanCache.Key(first.playerId(), new ResourceLocation("test", "second_task"),
                Map.of(), 1, "");
        PlanningSnapshot firstSnapshot = snapshot(first);
        cache.put(first, plan(), firstSnapshot, 100);
        cache.retainForRequest(first.playerId(), 10, firstSnapshot);
        PlanCache.Entry firstEntry = cache.peekForRequest(first, 10);
        PlanningSnapshot secondSnapshot = snapshot(second);
        cache.put(second, plan(), secondSnapshot, 101);
        cache.retainForRequest(second.playerId(), 20, secondSnapshot);

        assertNull(cache.get(first, 120));
        assertSame(firstEntry, cache.peekForRequest(first, 10));
        assertTrue(cache.consumeForRequest(first.playerId(), 10, firstEntry));
        assertFalse(cache.consumeForRequest(first.playerId(), 10, firstEntry));
        assertNull(cache.peekForRequest(first, 10));
        assertNotNull(cache.peekForRequest(second, 20));
        assertSame(cache.peekLatestForExecution(second.playerId()), cache.peekForRequest(second, 20));
    }

    @Test
    void sameRecipeRequestsKeepTheirOwnSnapshotAndRejectIdentityChanges() {
        PlanCache cache = new PlanCache(100);
        PlanCache.Key key = key("same_target");
        PlanningSnapshot before = snapshot(key);
        cache.put(key, plan(), before, 1);
        cache.retainForRequest(key.playerId(), 10, before);
        PlanningSnapshot after = new PlanningSnapshot(key.playerId(), 2, key.recipeRevision(), key.recipeId(),
                Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "new_network", "", false);
        cache.put(key, plan(), after, 2);
        cache.retainForRequest(key.playerId(), 20, after);
        assertSame(before, cache.peekForRequest(key, 10).snapshot());
        assertSame(after, cache.peekForRequest(key, 20).snapshot());
        assertNull(cache.peekForRequest(new PlanCache.Key(UUID.randomUUID(), key.recipeId(), Map.of(), 1, ""), 10));
        assertNull(cache.peekForRequest(new PlanCache.Key(key.playerId(), key.recipeId(), Map.of(), 2, ""), 10));
        assertNull(cache.peekForRequest(new PlanCache.Key(key.playerId(), key.recipeId(), Map.of(), 1, "",
                Map.of("material", "changed")), 10));
        assertNull(cache.peekForRequest(new PlanCache.Key(key.playerId(), key.recipeId(), Map.of(), 1, "",
                Map.of(), PlanningPreferences.empty(), key.recipeRevision() + 1), 10));
        cache.invalidateSnapshot(before);
        assertSame(before, cache.peekForRequest(key, 10).snapshot());
        assertNotNull(cache.peekForRequest(key, 20));
        cache.removePlayer(key.playerId());
        assertNull(cache.peekForRequest(key, 20));
    }

    @Test
    void publishedRequestsObeyExistingCountAndNodeBudgets() {
        PlanCache cache = new PlanCache(100, 2, 3);
        PlanCache.Key first = key("request_capacity_first");
        PlanCache.Key second = new PlanCache.Key(first.playerId(),
                new ResourceLocation("test", "request_capacity_second"), Map.of(), 1, "");
        PlanCache.Key third = new PlanCache.Key(first.playerId(),
                new ResourceLocation("test", "request_capacity_third"), Map.of(), 1, "");
        PlanningSnapshot firstSnapshot = snapshot(first);
        cache.put(first, plan(), firstSnapshot, 1);
        cache.retainForRequest(first.playerId(), 10, firstSnapshot);
        PlanningSnapshot secondSnapshot = snapshot(second);
        cache.put(second, plan(), secondSnapshot, 2);
        cache.retainForRequest(second.playerId(), 20, secondSnapshot);
        PlanningSnapshot thirdSnapshot = snapshot(third);
        cache.put(third, plan(), thirdSnapshot, 3);
        cache.retainForRequest(third.playerId(), 30, thirdSnapshot);
        assertNotNull(cache.peekForRequest(first, 10));
        assertNotNull(cache.peekForRequest(second, 20));
        assertNotNull(cache.peekForRequest(third, 30));
        cache.put(third, planWithGraph(3), thirdSnapshot, 4);
        cache.retainForRequest(third.playerId(), 40, thirdSnapshot);
        assertNull(cache.peekForRequest(first, 10));
        assertNotNull(cache.peekForRequest(second, 20));
        assertNotNull(cache.peekForRequest(third, 30));
        assertNotNull(cache.peekForRequest(third, 40));
        cache.put(third, plan(), thirdSnapshot, 5);
        cache.retainForRequest(third.playerId(), 50, thirdSnapshot);
        assertNull(cache.peekForRequest(second, 20));
        assertNull(cache.peekForRequest(third, 30));
        assertNotNull(cache.peekForRequest(third, 40));
        cache.clear();
        assertNull(cache.peekForRequest(third, 40));
        assertNull(cache.peekForRequest(third, 50));
    }

    @Test
    void currentWidePlanStaysConfirmableEvenWhenItExceedsTheHistoryBudget() {
        PlanCache cache = new PlanCache(10, 1, 256);
        PlanCache.Key first = key("wide");
        var snapshot = snapshot(first);
        PlanResponse wide = planWithGraph(1023);
        cache.put(first, wide, snapshot, 1);
        cache.retainForRequest(first.playerId(), 10, snapshot);
        assertNull(cache.get(first, 2));
        assertSame(wide, cache.publishedPlan(first.playerId(), 10).plan());

        PlanCache.Key other = key("other_player");
        cache.put(other, planWithGraph(1023), snapshot(other), 2);
        cache.retainForRequest(other.playerId(), 20, snapshot(other));
        var entry = cache.peekForRequest(first, 10);
        assertNotNull(entry);
        assertSame(wide, entry.plan());
        assertTrue(cache.consumeForRequest(first.playerId(), 10, entry));
        assertFalse(cache.consumeForRequest(first.playerId(), 10, entry));
        assertNotNull(cache.peekForRequest(other, 20));
    }

    @Test
    void embersModePartitionsPreviewAndConfirmationLeases() {
        PlanCache cache = new PlanCache(100);
        PlanCache.Key calculated = key("alchemy");
        PlanCache.Key inferred = new PlanCache.Key(calculated.playerId(), calculated.recipeId(),
                Map.of(), 1, "", Map.of(), PlanningPreferences.empty(), calculated.recipeRevision(), true);
        PlanningSnapshot snapshot = snapshot(calculated);
        cache.put(calculated, plan(), snapshot, 1);
        cache.retainForRequest(calculated.playerId(), 10, snapshot);

        assertNotNull(cache.peekForRequest(calculated, 10));
        assertNull(cache.peekForRequest(inferred, 10));
        assertNull(cache.peekForExecution(inferred));
        assertNull(cache.get(inferred, 2));
    }

    @Test
    void materialLocksPartitionPreviewCacheKeys() {
        UUID player = UUID.randomUUID();
        ResourceLocation recipe = new ResourceLocation("test", "planks");
        PlanCache.Key oak = new PlanCache.Key(player, recipe, Map.of(), 1, "",
                Map.of("test:planks#tag", "minecraft:oak_planks"));
        PlanCache.Key birch = new PlanCache.Key(player, recipe, Map.of(), 1, "",
                Map.of("test:planks#tag", "minecraft:birch_planks"));

        assertNotEquals(oak, birch);
    }

    @Test
    void planningPreferencesPartitionPreviewCacheKeys() {
        UUID player = UUID.randomUUID();
        ResourceLocation recipe = new ResourceLocation("test", "crystal_matrix_ingot");
        PlanningPreferences preferences = new PlanningPreferences(
                Map.of("avaritia:crystal_matrix_ingot",
                        RecipeChoice.NoRecipe.INSTANCE),
                Map.of(), Set.of());
        PlanCache.Key automatic = new PlanCache.Key(
                player, recipe, Map.of(), 1, "", Map.of(), PlanningPreferences.empty());
        PlanCache.Key stockOnly = new PlanCache.Key(
                player, recipe, Map.of(), 1, "", Map.of(), preferences);

        assertNotEquals(automatic, stockOnly);
    }

    @Test
    void evictsOldestEntryAtConfiguredCapacity() {
        PlanCache cache = new PlanCache(1_000, 2);
        PlanResponse plan = new PlanResponse(false, "", ItemStack.EMPTY, java.util.List.of(),
                Map.of(), java.util.List.of(), "", null, null, 0, 0, 0,
                java.util.List.of(), 1);
        PlanCache.Key first = null;
        for (int index = 0; index < 3; index++) {
            PlanCache.Key key = new PlanCache.Key(UUID.randomUUID(),
                    new ResourceLocation("test", "capacity_" + index), Map.of(), 1, "");
            if (index == 0) first = key;
            PlanningSnapshot snapshot = new PlanningSnapshot(key.playerId(), 1, key.recipeRevision(),
                    key.recipeId(), Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()),
                    "", "", false);
            cache.put(key, plan, snapshot, index);
        }

        assertEquals(2, cache.size());
        assertNull(cache.get(first, 3));
    }

    @Test
    void evictsByGraphNodeBudgetBeforeEntryCapacity() {
        PlanCache cache = new PlanCache(1_000, 10, 3);
        PlanCache.Key first = key("weighted_first");
        PlanCache.Key second = key("weighted_second");

        cache.put(first, planWithGraph(2), snapshot(first), 1);
        cache.put(second, planWithGraph(2), snapshot(second), 2);

        assertEquals(1, cache.size());
        assertNull(cache.get(first, 3));
        assertNotNull(cache.get(second, 3));
    }

    @Test
    void expiresEntriesAndRemovesPlayerEntries() {
        PlanCache cache = new PlanCache(10);
        PlanCache.Key key = new PlanCache.Key(UUID.randomUUID(), new ResourceLocation("test", "r"), Map.of(), 1, "");
        PlanResponse plan = new PlanResponse(false, "", ItemStack.EMPTY, java.util.List.of(), Map.of(), java.util.List.of(), "", null, null, 0, 0, 0, java.util.List.of(), 1);
        PlanningSnapshot snapshot = new PlanningSnapshot(key.playerId(), 1, key.recipeRevision(),
                key.recipeId(), Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()),
                "", "", false);
        cache.put(key, plan, snapshot, 100);
        assertNotNull(cache.get(key, 105));
        assertNull(cache.get(key, 111));
        cache.put(key, plan, snapshot, 100);
        cache.removePlayer(key.playerId());
        assertNull(cache.get(key, 100));
        assertNull(cache.takeForExecution(key));
    }

    @Test
    void displayedPlanRemainsExecutableAfterPreviewDeduplicationExpires() {
        PlanCache cache = new PlanCache(10);
        PlanCache.Key key = key("visible_plan");
        PlanResponse plan = plan();
        PlanningSnapshot snapshot = snapshot(key);
        CraftPlanGraph typedGraph = new CraftPlanGraph(
                CraftPlanGraph.CURRENT_VERSION, java.util.List.of(), java.util.List.of(),
                java.util.List.of(), java.util.List.of(), java.util.List.of());

        cache.put(key, plan, snapshot, null, typedGraph, 100);

        assertNull(cache.get(key, 111));
        PlanCache.Entry leased = cache.takeForExecution(key);
        assertNotNull(leased);
        assertSame(typedGraph, leased.resolvedGraph());
        assertNull(cache.takeForExecution(key));
    }

    @Test
    void previewLookupDoesNotRenewAConsumedExecutionLease() {
        PlanCache cache = new PlanCache(10);
        PlanCache.Key key = key("consumed_lease");
        cache.put(key, plan(), snapshot(key), 100);

        assertNotNull(cache.takeForExecution(key));
        // Preview data remains available for display deduplication, but the
        // execution lease must stay consumed.
        assertNotNull(cache.get(key, 100));
        assertNull(cache.takeForExecution(key));
    }

    @Test
    void executionLeaseMustBeValidatedBeforeItsExactEntryIsConsumed() {
        PlanCache cache = new PlanCache(10);
        PlanCache.Key key = key("validated_lease");
        cache.put(key, plan(), snapshot(key), 100);

        PlanCache.Entry previewed = cache.peekForExecution(key);

        assertNotNull(previewed);
        assertNotNull(cache.peekForExecution(key));
        assertTrue(cache.consumeForExecution(key, previewed));
        assertNull(cache.peekForExecution(key));
        assertNull(cache.takeForExecution(key));
    }

    @Test
    void unrelatedEntryCannotConsumeAnotherPlayersExecutionLease() {
        PlanCache cache = new PlanCache(10);
        PlanCache.Key key = key("lease_identity");
        cache.put(key, plan(), snapshot(key), 100);
        PlanCache.Entry unrelated = new PlanCache.Entry(
                plan(), snapshot(key), null, null, 99);

        assertNotNull(cache.peekForExecution(key));
        assertFalse(cache.consumeForExecution(key, unrelated));
        assertNotNull(cache.peekForExecution(key));
        assertTrue(cache.consumeForExecution(key, cache.peekForExecution(key)));
        assertNull(cache.peekForExecution(key));
    }

    @Test
    void latestExecutionLeaseCanBeConsumedAfterSemanticValidation() {
        PlanCache cache = new PlanCache(10);
        PlanCache.Key key = key("semantic_lease");
        cache.put(key, plan(), snapshot(key), 100);

        PlanCache.Entry previewed = cache.peekLatestForExecution(key.playerId());

        assertNotNull(previewed);
        assertTrue(cache.consumeLatestForExecution(key.playerId(), previewed));
        assertNull(cache.peekLatestForExecution(key.playerId()));
    }

    @Test
    void aNewPreviewResponseGrantsAnotherSingleExecutionLease() {
        PlanCache cache = new PlanCache(10);
        PlanCache.Key key = key("reissued_lease");
        cache.put(key, plan(), snapshot(key), 100);

        assertNotNull(cache.takeForExecution(key));
        assertTrue(cache.grantExecutionLease(key, 100));
        assertNotNull(cache.takeForExecution(key));
        assertNull(cache.takeForExecution(key));
    }

    @Test
    void newerDisplayedPlanReplacesOnlyThatPlayersExecutionLease() {
        PlanCache cache = new PlanCache(10);
        UUID player = UUID.randomUUID();
        PlanCache.Key oldKey = new PlanCache.Key(player,
                new ResourceLocation("test", "old"), Map.of(), 1, "");
        PlanCache.Key currentKey = new PlanCache.Key(player,
                new ResourceLocation("test", "current"), Map.of(), 1, "");

        cache.put(oldKey, plan(), snapshot(oldKey), 100);
        cache.put(currentKey, plan(), snapshot(currentKey), 101);

        assertNull(cache.takeForExecution(oldKey));
        assertNotNull(cache.takeForExecution(currentKey));
    }

    @Test
    void retainsOptionalPurePlanForValidatedExecution() {
        PlanCache cache = new PlanCache(100);
        PlanCache.Key key = new PlanCache.Key(UUID.randomUUID(),
                new ResourceLocation("test", "pure"), Map.of(), 1, "");
        PlanResponse plan = new PlanResponse(true, "", ItemStack.EMPTY, java.util.List.of(),
                Map.of(), java.util.List.of(), key.recipeId().toString());
        PlanningSnapshot snapshot = new PlanningSnapshot(key.playerId(), 1, 1,
                key.recipeId(), Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()),
                "", "", false);
        PureRecipePlanner.Result pure = new PureRecipePlanner.Result(
                true, java.util.List.of(), java.util.List.of(), Map.of());

        cache.put(key, plan, snapshot, pure, 1);

        assertSame(pure, cache.get(key, 2).purePlan());
    }

    @Test
    void executionLeaseIsBoundToRecipeRevision() {
        PlanCache cache = new PlanCache(100);
        PlanCache.Key current = key("revisioned");
        PlanCache.Key stale = new PlanCache.Key(
                current.playerId(), current.recipeId(), current.forcedRecipes(),
                current.repeatCount(), current.clickedOutputToken(), current.materialLocks(),
                current.preferences(), current.recipeRevision() + 1L);

        cache.put(current, plan(), snapshot(current), 1);

        assertNull(cache.takeForExecution(stale));
        assertNotNull(cache.takeForExecution(current));
    }

    @Test
    void refreshInvalidatesTheOldSnapshotAndItsExecutionLeaseOnly() {
        PlanCache cache = new PlanCache(1_000);
        PlanCache.Key stale = key("stale_snapshot");
        PlanCache.Key otherPlayer = key("other_player");
        PlanningSnapshot oldSnapshot = snapshot(stale);
        cache.put(stale, plan(), oldSnapshot, 100);
        cache.put(otherPlayer, plan(), snapshot(otherPlayer), 100);
        cache.invalidateSnapshot(oldSnapshot);
        assertNull(cache.get(stale, 100));
        assertNull(cache.peekForExecution(stale));
        assertNotNull(cache.get(otherPlayer, 100));
        assertNotNull(cache.peekForExecution(otherPlayer));

        cache.put(stale, plan(), oldSnapshot, 100);
        PlanningSnapshot newer = new PlanningSnapshot(stale.playerId(), 2, stale.recipeRevision(),
                stale.recipeId(), Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "", "", false);
        cache.put(stale, plan(), newer, 101);
        cache.invalidateSnapshot(oldSnapshot);
        assertSame(newer, cache.get(stale, 101).snapshot());
        assertSame(newer, cache.peekForExecution(stale).snapshot());
    }

    private static PlanCache.Key key(String path) {
        return new PlanCache.Key(UUID.randomUUID(),
                new ResourceLocation("test", path), Map.of(), 1, "");
    }

    private static PlanResponse plan() {
        return new PlanResponse(true, "", ItemStack.EMPTY, java.util.List.of(),
                Map.of(), java.util.List.of(), "test:plan");
    }

    private static PlanResponse planWithGraph(int nodeCount) {
        List<PlanGraphView.NodeView> nodes = new ArrayList<>(nodeCount);
        List<Integer> order = new ArrayList<>(nodeCount);
        for (int nodeId = 0; nodeId < nodeCount; nodeId++) {
            nodes.add(new PlanGraphView.NodeView(nodeId,
                    new ResourceLocation("test", "node_" + nodeId),
                    "generic", 1, ItemStack.EMPTY, List.of(), List.of()));
            order.add(nodeId);
        }
        PlanGraphView graph = new PlanGraphView(CraftPlanGraph.CURRENT_VERSION, nodes,
                List.of(), List.of(), List.of(), order);
        return new PlanResponse(true, "", ItemStack.EMPTY, List.of(),
                Map.of(), List.of(), "test:weighted",
                null, null, 0, 0, 0, List.of(), 1,
                null, null, null, 0L, false, false, false, null,
                Set.of(), Map.of(), null, graph, false,
                List.of(), Map.of());
    }

    @Test
    void pendingPatternCanBePublishedButNeverGrantsLeaseOrConsumesConfirmedRequest() {
        var cache = new PlanCache(100);
        var key = key("pattern_read_only");
        var snapshot = snapshot(key);
        var output = new ItemStack(Items.IRON_INGOT);
        var response = PatternPendingPreview.root(key.recipeId(), output, 3, null, null,
                null, null, null, new PatternBoundary(PatternTarget.of(output), false));
        assertFalse(response.canConfirmExecution());
        assertTrue(response.executionBlocked());
        assertEquals("3", response.diagnostics().get(0).arguments().get(3));
        cache.put(key, response, snapshot, 1L);
        assertNull(cache.peekForExecution(key));
        assertFalse(cache.grantExecutionLease(key, 2L));
        cache.retainForRequest(key.playerId(), 7L, snapshot);
        assertTrue(cache.isPatternReadOnlyRequest(key.playerId(), 7L));
        var published = cache.peekForRequest(key, 7L);
        assertNotNull(published);
        assertFalse(cache.consumeForRequest(key.playerId(), 7L, published));
    }

    @Test
    void readOnlyLatestSummariesUseHistoryBudgetButKeepSmallRetryMarkers() {
        var cache = new PlanCache(100, 1, 256);
        var ordinary = key("ordinary_latest");
        var older = key("older_pattern");
        var newer = key("newer_pattern");
        var ordinarySnapshot = snapshot(ordinary);
        var ordinaryPlan = planWithGraph(1023);
        cache.put(ordinary, ordinaryPlan, ordinarySnapshot, 1);
        cache.retainForRequest(ordinary.playerId(), 1, ordinarySnapshot);

        var oldSnapshot = snapshot(older);
        var newSnapshot = snapshot(newer);
        var output = new ItemStack(Items.IRON_INGOT);
        var oldPlan = PatternPendingPreview.root(older.recipeId(), output, 1, null, null,
                null, null, null, new PatternBoundary(PatternTarget.of(output), false));
        var newPlan = PatternPendingPreview.root(newer.recipeId(), output, 2, null, null,
                null, null, null, new PatternBoundary(PatternTarget.of(output), false));
        cache.put(older, oldPlan, oldSnapshot, 2);
        cache.retainForRequest(older.playerId(), 2, oldSnapshot, 2, oldPlan);
        cache.put(newer, newPlan, newSnapshot, 3);
        cache.retainForRequest(newer.playerId(), 3, newSnapshot, 3, newPlan);
        assertNull(cache.publishedPlan(older.playerId(), 2));
        assertTrue(cache.isPatternReadOnlyRequest(older.playerId(), 2));
        assertNotNull(cache.publishedPlan(newer.playerId(), 3));
        assertNotNull(cache.peekForRequest(ordinary, 1));
        assertNotNull(cache.peekForExecution(ordinary));

        cache.removePlayer(older.playerId());
        assertFalse(cache.isPatternReadOnlyRequest(older.playerId(), 2));
        cache.clear();
        assertFalse(cache.isPatternReadOnlyRequest(newer.playerId(), 3));
    }

    @Test
    void immediatelyEvictedReadOnlySummaryStillRecordsActuallyPublishedRequestId() {
        var cache = new PlanCache(100, 1, 1);
        var key = key("tiny_pattern_budget");
        var snapshot = snapshot(key);
        var output = new ItemStack(Items.IRON_INGOT);
        var response = PatternPendingPreview.root(key.recipeId(), output, 1, null, null,
                null, null, null, new PatternBoundary(PatternTarget.of(output), false));
        cache.put(key, response, snapshot, 1);
        assertNull(cache.get(key, 2));
        cache.retainForRequest(key.playerId(), 99, snapshot, 1, response);
        assertNull(cache.publishedPlan(key.playerId(), 99));
        assertTrue(cache.isPatternReadOnlyRequest(key.playerId(), 99));
        cache.discardPreview(key.playerId(), 99);
        assertTrue(cache.isPatternReadOnlyRequest(key.playerId(), 99));
    }

    @Test
    void latestCertifiedRequestsShareGlobalCountBudgetWithoutRevokingAnotherPlayersLatest() {
        var cache = new PlanCache(100, 1, 65536);
        var key = key("pattern_first");
        var other = key("pattern_second");
        var first = certified(key);
        var second = certified(other);
        assertTrue(cache.putCertifiedPattern(key, first.plan(), first.snapshot(), first.graph(), first.proof(), 10, 1));
        assertFalse(cache.putCertifiedPattern(other, second.plan(), second.snapshot(), second.graph(), second.proof(), 10, 2));
        assertNotNull(cache.peekCertifiedPattern(key.playerId(), 10, 2));
        assertNull(cache.peekCertifiedPattern(other.playerId(), 10, 2));

        var ordinary = key("ordinary");
        var ordinarySnapshot = snapshot(ordinary);
        cache.put(ordinary, plan(), ordinarySnapshot, 3);
        cache.retainForRequest(ordinary.playerId(), 7, ordinarySnapshot);
        assertNotNull(cache.peekForRequest(ordinary, 7));
        assertNotNull(cache.peekForExecution(ordinary));
        assertNull(cache.peekForExecution(key));

        // 同一玩家换成新请求可释放自己的旧凭据，释放后旧 ID 仍不能重放。
        assertTrue(cache.putCertifiedPattern(key, first.plan(), first.snapshot(), first.graph(), first.proof(), 11, 4));
        assertNull(cache.publishedPlan(key.playerId(), 10));
        assertTrue(cache.isPatternReadOnlyRequest(key.playerId(), 10));
        assertFalse(cache.putCertifiedPattern(key, first.plan(), first.snapshot(), first.graph(), first.proof(), 10, 5));
        assertNotNull(cache.peekCertifiedPattern(key.playerId(), 11, 5));
        assertNotNull(cache.peekForRequest(ordinary, 7));
    }

    @Test
    void certifiedHistoryAndLatestShareWeightBudgetAndTicksReclaimExpiredProofs() {
        var key = key("weighted_first");
        var other = key("weighted_second");
        var first = certified(key);
        var second = certified(other);
        var weight = PlanCache.entryWeight(new PlanCache.Entry(first.plan(), first.snapshot(), null,
                first.graph(), false, 0, first.proof()));
        var cache = new PlanCache(10, 8, Math.toIntExact(2 * weight));
        assertTrue(cache.putCertifiedPattern(key, first.plan(), first.snapshot(), first.graph(), first.proof(), 1, 1));
        assertTrue(cache.putCertifiedPattern(key, first.plan(), first.snapshot(), first.graph(), first.proof(), 2, 2));
        assertTrue(cache.putCertifiedPattern(other, second.plan(), second.snapshot(), second.graph(), second.proof(), 1, 3));
        assertNull(cache.publishedPlan(key.playerId(), 1));
        assertTrue(cache.isPatternReadOnlyRequest(key.playerId(), 1));
        assertNotNull(cache.publishedPlan(key.playerId(), 2));
        assertNotNull(cache.publishedPlan(other.playerId(), 1));

        // 不查询或确认缓存，模拟 Tick 在 TTL 恰好结束时回收。
        cache.expireCertifiedPatterns(12);
        assertNull(cache.publishedPlan(key.playerId(), 2));
        assertTrue(cache.isPatternReadOnlyRequest(key.playerId(), 2));
        assertNotNull(cache.publishedPlan(other.playerId(), 1));
        cache.expireCertifiedPatterns(13);
        assertNull(cache.publishedPlan(other.playerId(), 1));
        assertFalse(cache.putCertifiedPattern(other, second.plan(), second.snapshot(), second.graph(), second.proof(), 1, 14));
        assertTrue(cache.putCertifiedPattern(other, second.plan(), second.snapshot(), second.graph(), second.proof(), 2, 14));
        var next = cache.peekCertifiedPattern(other.playerId(), 2, 14);
        assertTrue(cache.consumeCertifiedPattern(other.playerId(), 2, next, 14));
        assertFalse(cache.consumeCertifiedPattern(other.playerId(), 2, next, 14));
        assertTrue(cache.isPatternReadOnlyRequest(other.playerId(), 2));
        assertTrue(cache.putCertifiedPattern(other, second.plan(), second.snapshot(), second.graph(), second.proof(), 3, 14));
        cache.removePlayer(other.playerId());
        assertFalse(cache.isPatternReadOnlyRequest(other.playerId(), 2));
        assertNull(cache.publishedPlan(other.playerId(), 3));
    }

    @Test
    void concurrentCertifiedPublishersCannotOversubscribeCapacityOrLoseAcceptedLeases() throws Exception {
        var cache = new PlanCache(100, 3, 65536);
        var keys = new ArrayList<PlanCache.Key>();
        var fixtures = new ArrayList<Certified>();
        for (int i = 0; i < 12; i++) {
            var current = key("cert_concurrent_" + i);
            keys.add(current);
            fixtures.add(certified(current));
        }
        var ready = new CountDownLatch(keys.size());
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(keys.size());
        var tasks = new ArrayList<Future<Boolean>>();
        try {
            for (int i = 0; i < keys.size(); i++) {
                var current = keys.get(i);
                var fixture = fixtures.get(i);
                tasks.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) return false;
                    return cache.putCertifiedPattern(current, fixture.plan(), fixture.snapshot(), fixture.graph(),
                            fixture.proof(), 1, 1);
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            int accepted = 0;
            for (int i = 0; i < tasks.size(); i++) {
                if (tasks.get(i).get(10, TimeUnit.SECONDS)) {
                    accepted++;
                    assertNotNull(cache.publishedPlan(keys.get(i).playerId(), 1));
                } else {
                    assertNull(cache.publishedPlan(keys.get(i).playerId(), 1));
                }
            }
            assertEquals(3, accepted);
            cache.expireCertifiedPatterns(101);
            for (var current : keys) assertNull(cache.publishedPlan(current.playerId(), 1));
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void certifiedPatternHasSeparateExpiringOneTimeExplicitLease() {
        var cache = new PlanCache(100, 8, 65536);
        var key = key("pattern_certified");
        var fixture = certified(key);
        assertTrue(cache.putCertifiedPattern(key, fixture.plan(), fixture.snapshot(), fixture.graph(), fixture.proof(), 11, 1));
        assertNull(cache.peekForExecution(key));
        assertFalse(cache.grantExecutionLease(key, 2));
        assertFalse(cache.putCertifiedPattern(key, fixture.plan(), fixture.snapshot(), fixture.graph(), fixture.proof(), 11, 2));
        assertNull(cache.peekCertifiedPattern(UUID.randomUUID(), 11, 2));
        var entry = cache.peekCertifiedPattern(key.playerId(), 11, 2);
        assertNotNull(entry);
        assertFalse(cache.consumeForRequest(key.playerId(), 11, entry));
        assertTrue(cache.consumeCertifiedPattern(key.playerId(), 11, entry, 2));
        assertFalse(cache.consumeCertifiedPattern(key.playerId(), 11, entry, 2));
        assertTrue(cache.isPatternReadOnlyRequest(key.playerId(), 11));
        assertNull(cache.peekCertifiedPattern(key.playerId(), 11, 2));
    }

    @Test
    void expiredCertifiedPatternCannotBeConsumedEvenByOriginalPlayer() {
        var cache = new PlanCache(10, 8, 65536);
        var key = key("pattern_certified_expired");
        var fixture = certified(key);
        assertTrue(cache.putCertifiedPattern(key, fixture.plan(), fixture.snapshot(), fixture.graph(), fixture.proof(), 12, 1));
        var entry = cache.peekCertifiedPattern(key.playerId(), 12, 2);
        assertNotNull(entry);
        assertNull(cache.peekCertifiedPattern(key.playerId(), 12, 12));
        assertFalse(cache.consumeCertifiedPattern(key.playerId(), 12, entry, 12));
        assertTrue(cache.isPatternReadOnlyRequest(key.playerId(), 12));
    }

    private record Certified(PlanResponse plan, PlanningSnapshot snapshot, CraftPlanGraph graph,
                             PatternExecutionProof proof) {}

    private static Certified certified(PlanCache.Key key) {
        var stamp = new PatternStamp(new StorageReference(new StorageBackendId("refinedstorage"), "test"),
                key.playerId(), PatternStamp.Mode.AUTHORIZED, 1, 1);
        var snap = snapshot(key).withPatternStamp(stamp);
        var output = new ItemStack(Items.SANDSTONE);
        var target = PatternTarget.of(output);
        var sand = FrozenKey.item(new ItemStack(Items.SAND));
        var leaf = new PatternLeaf(stamp, target, 1, Map.of(sand, 4L), "a".repeat(64));
        var node = CraftNode.nativePattern(new NodeId(0), leaf);
        var root = new RootDemand(Ingredient.of(output), 1, 0, output,
                List.of(new RootAllocation(new MaterialSource.ProducerOutput(new OutputPortId(node.id(), 0)),
                        MaterialKey.of(output), 1)));
        var graph = new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION, List.of(node), List.of(),
                List.of(root), List.of(), List.of(node.id()), key.recipeRevision());
        var plan = new PlanResponse(true, "", output, List.of(), Map.of(), List.of(),
                key.recipeId().toString(), List.of(), 1, PlanOutcome.READY,
                List.of(IntegrationDiagnostic.patternPending("minecraft:sandstone", 1, false)));
        var initial = new PatternInitialUse(stamp, snap.preferences().materialSources(),
                Map.of(), PatternInitialUse.Detail.NONE);
        var proof = new PatternExecutionProof(stamp, target, 1, target, 1, initial,
                Map.of(sand, 4L), Map.of());
        return new Certified(plan, snap, graph, proof);
    }

    private static PlanningSnapshot snapshot(PlanCache.Key key) {
        return new PlanningSnapshot(key.playerId(), 1, key.recipeRevision(), key.recipeId(),
                Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "", "", false);
    }
}
