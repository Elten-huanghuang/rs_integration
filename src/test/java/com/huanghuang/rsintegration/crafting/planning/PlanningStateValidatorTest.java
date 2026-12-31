package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponseDraft;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class PlanningStateValidatorTest extends BootstrapTest {
    @Test
    void cachedGraphIgnoresUnrelatedInventoryChurn() {
        PlanningSnapshot cached = snapshot(Map.of(
                new StackKey(Items.COAL, null), 1L,
                new StackKey(Items.DIAMOND, null), 64L), "network:old");
        PlanningSnapshot current = snapshot(Map.of(
                new StackKey(Items.COAL, null), 1L,
                new StackKey(Items.EMERALD, null), 12L), "network:new");

        assertTrue(PlanningStateValidator.sameRelevantState(cached, current,
                planRequiring(new ItemStack(Items.COAL), 1)));
    }

    @Test
    void cachedGraphRejectsMissingPlannedSupply() {
        PlanningSnapshot cached = snapshot(Map.of(
                new StackKey(Items.COAL, null), 1L), "network:old");
        PlanningSnapshot current = snapshot(Map.of(
                new StackKey(Items.DIAMOND, null), 64L), "network:new");

        assertFalse(PlanningStateValidator.sameRelevantState(cached, current,
                planRequiring(new ItemStack(Items.COAL), 1)));
    }

    @Test
    void cachedGraphRejectsDifferentNetworkIdentity() {
        PlanningSnapshot cached = snapshot(Map.of(
                new StackKey(Items.COAL, null), 1L), "first:inventory");
        PlanningSnapshot current = snapshot(Map.of(
                new StackKey(Items.COAL, null), 1L), "second:inventory");

        assertFalse(PlanningStateValidator.sameRelevantState(cached, current,
                planRequiring(new ItemStack(Items.COAL), 1)));
    }

    @Test
    void completeStateRejectsChangedInventoryQuantity() {
        PlanningSnapshot cached = snapshot(Map.of(
                new StackKey(Items.COAL, null), 8L), "network:inventory");
        PlanningSnapshot current = snapshot(Map.of(
                new StackKey(Items.COAL, null), 3L), "network:inventory");

        assertFalse(PlanningStateValidator.sameState(cached, current));
    }

    @Test
    void failedPreviewStateIgnoresOnlyUnrelatedItemTypes() {
        Map<StackKey, Long> previous = Map.of(
                new StackKey(Items.COAL, null), 2L,
                new StackKey(Items.DIAMOND, null), 64L);
        Map<StackKey, Long> unrelatedChange = Map.of(
                new StackKey(Items.COAL, null), 2L,
                new StackKey(Items.EMERALD, null), 12L);
        Map<StackKey, Long> relevantChange = Map.of(
                new StackKey(Items.COAL, null), 1L,
                new StackKey(Items.DIAMOND, null), 64L);

        assertTrue(PlanningStateValidator.sameRelevantInventory(
                previous, unrelatedChange, Set.of(Items.COAL)));
        assertFalse(PlanningStateValidator.sameRelevantInventory(
                previous, relevantChange, Set.of(Items.COAL)));
    }

    @Test
    void successfulPreviewIgnoresChurnWhileRequiredQuantityRemainsAvailable() {
        PlanningSnapshot original = snapshot(Map.of(new StackKey(Items.COAL, null), 64L), "network:old");
        PlanResponse plan = planRequiring(new ItemStack(Items.COAL), 8);
        assertFalse(PlanningStateValidator.previewNeedsRefresh(original, plan,
                Map.of(new StackKey(Items.COAL, null), 12L, new StackKey(Items.DIAMOND, null), 100L)));
        assertFalse(PlanningStateValidator.previewNeedsRefresh(original, plan,
                Map.of(new StackKey(Items.COAL, null), 8L)));
        assertTrue(PlanningStateValidator.previewNeedsRefresh(original, plan,
                Map.of(new StackKey(Items.COAL, null), 7L)));
        assertTrue(PlanningStateValidator.previewNeedsRefresh(original, plan, Map.of()));
    }

    @Test
    void differentNbtCannotReplaceThePlannedSupply() {
        ItemStack required = new ItemStack(Items.COAL);
        required.getOrCreateTag().putString("grade", "a");
        PlanningSnapshot original = snapshot(Map.of(new StackKey(Items.COAL, "{grade:\"a\"}"), 8L), "network:old");
        assertTrue(PlanningStateValidator.previewNeedsRefresh(original, planRequiring(required, 8),
                Map.of(new StackKey(Items.COAL, "{grade:\"b\"}"), 64L)));
    }

    @Test
    void initialSupplySumsAllEdgesAndRootAllocationsButExcludesProducedItems() {
        ItemStack coal = new ItemStack(Items.COAL);
        PlanGraphView graph = new PlanGraphView(1, List.of(), List.of(
                new PlanGraphView.EdgeView(0, 0, new PlanGraphView.SourceView(true, -1, -1), coal, 3),
                new PlanGraphView.EdgeView(1, 0, new PlanGraphView.SourceView(true, -1, -1), coal, 4),
                new PlanGraphView.EdgeView(2, 0, new PlanGraphView.SourceView(false, 0, 0), coal, 100)),
                List.of(new PlanGraphView.RootView(coal, 2, 0, List.of(
                        new PlanGraphView.RootEdgeView(new PlanGraphView.SourceView(true, -1, -1), coal, 2)))),
                List.of(), List.of());
        PlanResponse plan = planWithGraph(graph);
        assertFalse(PlanningStateValidator.hasRequiredInitialSupply(plan, Map.of(new StackKey(Items.COAL, null), 8L)));
        assertTrue(PlanningStateValidator.hasRequiredInitialSupply(plan, Map.of(new StackKey(Items.COAL, null), 9L)));
    }

    @Test
    void missingPreviewRefreshesForSuppliedMaterialsButNotUnrelatedChurn() {
        PlanningSnapshot original = snapshot(Map.of(new StackKey(Items.COAL, null), 2L), "network:old");
        PlanResponse plan = missingCoal();
        assertTrue(PlanningStateValidator.previewNeedsRefresh(original, plan,
                Map.of(new StackKey(Items.COAL, null), 8L)));
        assertFalse(PlanningStateValidator.previewNeedsRefresh(original, plan,
                Map.of(new StackKey(Items.COAL, null), 2L, new StackKey(Items.DIAMOND, null), 64L)));
        assertFalse(PlanningStateValidator.previewNeedsRefresh(original, plan, Map.of()));
    }

    @Test
    void missingPreviewRecognizesNewAlternativesAndIntermediateProducts() {
        MaterialRef coal = new MaterialRef(BuiltInRegistries.ITEM.getKey(Items.COAL), "");
        MaterialRef charcoal = new MaterialRef(BuiltInRegistries.ITEM.getKey(Items.CHARCOAL), "");
        MaterialRef intermediate = new MaterialRef(BuiltInRegistries.ITEM.getKey(Items.COAL_BLOCK), "");
        RecipeNode node = new RecipeNode(new ResourceLocation("test", "intermediate"), intermediate, 1,
                List.of(new IngredientRef(List.of(coal, charcoal), 9)));
        PlanningSnapshot original = new PlanningSnapshot(UUID.randomUUID(), 1, 7,
                new ResourceLocation("test", "target"), Map.of(), Map.of(),
                new ImmutableRecipeGraph(Map.of(intermediate, List.of(node))), "network:old", "binding", false);
        assertTrue(PlanningStateValidator.previewNeedsRefresh(original, missingCoal(),
                Map.of(new StackKey(Items.CHARCOAL, null), 9L)));
        assertTrue(PlanningStateValidator.previewNeedsRefresh(original, missingCoal(),
                Map.of(new StackKey(Items.COAL_BLOCK, null), 1L)));
        assertTrue(PlanningStateValidator.previewNeedsRefresh(original, missingCoal(),
                Map.of(new StackKey(Items.COAL, "{grade:\"new\"}"), 9L)));
    }

    @Test
    void networkIdsWithColonsRetainTheirEntireIdentity() {
        Map<StackKey, Long> available = Map.of(new StackKey(Items.COAL, null), 8L);
        StorageBackendId backend = new StorageBackendId("rs");
        StorageReference first = new StorageReference(backend, "minecraft:overworld:10:20:30");
        StorageReference second = new StorageReference(backend, "minecraft:overworld:11:20:30");
        PlanningSnapshot original = snapshot(available, PlanningStateValidator.networkFingerprint(first, available));
        assertTrue(PlanningStateValidator.sameRelevantState(original,
                snapshot(available, PlanningStateValidator.networkFingerprint(first, Map.of())),
                planRequiring(new ItemStack(Items.COAL), 8)));
        assertFalse(PlanningStateValidator.sameRelevantState(original,
                snapshot(available, PlanningStateValidator.networkFingerprint(second, available)),
                planRequiring(new ItemStack(Items.COAL), 8)));
    }

    @Test
    void livePreviewSurvivesSupplyLossButExecutionAndContextChecksStayStrict() {
        ServerPlayer player = RsiTestKit.mockEnv().player();
        UUID playerId = player.getUUID();
        PlanRequestService requests = mock(PlanRequestService.class);
        when(requests.isCurrent(playerId, 1)).thenReturn(true);
        StorageReference reference = new StorageReference(new StorageBackendId("test"), "dimension:network:1");
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        PlanningSnapshot original = new PlanningSnapshot(playerId, 1, CraftPlanningRevision.current(),
                new ResourceLocation("test", "target"), Map.of(new StackKey(Items.COAL, null), 8L), Map.of(),
                new ImmutableRecipeGraph(Map.of()), PlanningStateValidator.networkFingerprint(reference, Map.of()),
                "binding", false).withPatternStamp(PatternRequest.open(player, endpoint.session()).stamp());
        PlanResponse plan = planRequiring(new ItemStack(Items.COAL), 8);
        PlanResponseDraft draft = mock(PlanResponseDraft.class);
        when(draft.graph()).thenReturn(plan.graph());
        when(draft.success()).thenReturn(true);
        try (var endpoints = mockStatic(CraftStorageEndpoints.class);
             var materials = mockStatic(MaterialSources.class);
             var validator = mockStatic(PlanningStateValidator.class, CALLS_REAL_METHODS)) {
            endpoints.when(() -> CraftStorageEndpoints.resolve(reference, player)).thenReturn(Optional.of(endpoint));
            validator.when(() -> PlanningStateValidator.bindingFingerprint(player, Level.OVERWORLD, BlockPos.ZERO))
                    .thenReturn("binding");
            materials.when(() -> MaterialSources.readAvailableForTypes(player, endpoint, Set.of(Items.COAL),
                    original.preferences().materialSources()))
                    .thenReturn(new MaterialSources.AvailabilityLoad(Map.of(), true));

            assertTrue(PlanningStateValidator.revalidatePreview(player, original, draft,
                    Level.OVERWORLD, BlockPos.ZERO, requests, reference));
            assertTrue(PlanningStateValidator.previewInventoryChanged(player, original, plan,
                    Level.OVERWORLD, BlockPos.ZERO, reference));
            assertFalse(PlanningStateValidator.revalidateForExecution(player, original, plan,
                    Level.OVERWORLD, BlockPos.ZERO, reference));

            StorageReference other = new StorageReference(reference.backendId(), "dimension:network:2");
            endpoints.when(() -> CraftStorageEndpoints.resolve(other, player)).thenReturn(Optional.of(endpoint));
            assertFalse(PlanningStateValidator.revalidatePreview(player, original, draft,
                    Level.OVERWORLD, BlockPos.ZERO, requests, other));
            when(requests.isCurrent(playerId, 1)).thenReturn(false);
            assertFalse(PlanningStateValidator.revalidatePreview(player, original, draft,
                    Level.OVERWORLD, BlockPos.ZERO, requests, reference));
            when(requests.isCurrent(playerId, 1)).thenReturn(true);
            validator.when(() -> PlanningStateValidator.bindingFingerprint(player, Level.OVERWORLD, BlockPos.ZERO))
                    .thenReturn("new_binding");
            assertFalse(PlanningStateValidator.revalidatePreview(player, original, draft,
                    Level.OVERWORLD, BlockPos.ZERO, requests, reference));
        }
    }

    @Test
    void executionGraphRejectsAnOutdatedToolIdentityAndAcceptsTheReplannedTool() {
        var player = RsiTestKit.mockEnv().player();
        var inventory = player.getInventory();
        var tool = new ItemStack(Items.IRON_AXE);
        tool.setDamageValue(1);
        var toolAfterUse = tool.copy();
        toolAfterUse.setDamageValue(2);
        var original = new PlanningSnapshot(player.getUUID(), 1, CraftPlanningRevision.current(),
                ResourceLocation.parse("test:target"), Map.of(StackKey.of(tool, true), 1L), Map.of(),
                new ImmutableRecipeGraph(Map.of()), PlanningStateValidator.networkFingerprint(null, Map.of()),
                "binding", false).withPatternStamp(PatternRequest.open(player, null).stamp());
        inventory.items.set(0, toolAfterUse);
        inventory.items.set(1, new ItemStack(Items.DIAMOND, 5));

        try (var endpoints = mockStatic(CraftEndpointSelection.class);
             var validator = mockStatic(PlanningStateValidator.class, CALLS_REAL_METHODS)) {
            endpoints.when(() -> CraftEndpointSelection.resolveEndpointForCraft(player, Level.OVERWORLD, BlockPos.ZERO))
                    .thenReturn(Optional.empty());
            validator.when(() -> PlanningStateValidator.bindingFingerprint(player, Level.OVERWORLD, BlockPos.ZERO))
                    .thenReturn("binding");

            assertEquals(PlanningStateValidator.ExecutionState.STALE,
                    PlanningStateValidator.executionGraphState(player, original, executionGraphRequiring(tool),
                            Level.OVERWORLD, BlockPos.ZERO, null));
            assertEquals(PlanningStateValidator.ExecutionState.CURRENT,
                    PlanningStateValidator.executionGraphState(player, original, executionGraphRequiring(toolAfterUse),
                            Level.OVERWORLD, BlockPos.ZERO, null));
        }
    }

    private static CraftPlanGraph executionGraphRequiring(ItemStack stack) {
        var material = MaterialKey.of(stack);
        var root = new RootDemand(Ingredient.of(stack), 1, 0, stack,
                List.of(new RootAllocation(new MaterialSource.InitialPool(material), material, 1)));
        return new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION, List.of(), List.of(), List.of(root),
                List.of(), List.of());
    }

    @Test
    void unreadableNetworkCannotTriggerARequoteOrBlockSufficientCarriedStock() {
        var player = RsiTestKit.mockEnv().player();
        var endpoint = mock(CraftStorageEndpoint.class);
        var reference = new StorageReference(new StorageBackendId("test"), "dimension:network:1");
        var original = new PlanningSnapshot(player.getUUID(), 1, CraftPlanningRevision.current(),
                new ResourceLocation("test", "target"), Map.of(), Map.of(),
                new ImmutableRecipeGraph(Map.of()), PlanningStateValidator.networkFingerprint(reference, Map.of()),
                "binding", false).withPatternStamp(PatternRequest.open(player, endpoint.session()).stamp());
        var sources = original.preferences().materialSources();
        var coal = new ItemStack(Items.COAL);
        var carried = Map.of(StackKey.of(coal, true), 8L);
        var nativePlan = planRequiring(coal, 8);
        var quotedPlan = planWithGraph(new PlanGraphView(1, List.of(), List.of(
                new PlanGraphView.EdgeView(0, 0,
                        new PlanGraphView.SourceView(true, -1, -1, ResourceLocation.parse("test:emc")),
                        coal, 8)), List.of(), List.of(), List.of()));

        try (var endpoints = mockStatic(CraftStorageEndpoints.class);
             var materials = mockStatic(MaterialSources.class);
             var extensions = mockStatic(RegisteredMaterialSources.class);
             var validator = mockStatic(PlanningStateValidator.class, CALLS_REAL_METHODS)) {
            endpoints.when(() -> CraftStorageEndpoints.resolve(reference, player)).thenReturn(Optional.of(endpoint));
            validator.when(() -> PlanningStateValidator.bindingFingerprint(player, Level.OVERWORLD, BlockPos.ZERO))
                    .thenReturn("binding");
            materials.when(() -> MaterialSources.readAvailableForTypes(player, endpoint, Set.of(Items.COAL), sources))
                    .thenReturn(new MaterialSources.AvailabilityLoad(Map.of(), false),
                            new MaterialSources.AvailabilityLoad(carried, false),
                            new MaterialSources.AvailabilityLoad(carried, false),
                            new MaterialSources.AvailabilityLoad(carried, true),
                            new MaterialSources.AvailabilityLoad(Map.of(), true));

            assertEquals(PlanningStateValidator.ExecutionState.STOCK_UNAVAILABLE,
                    PlanningStateValidator.executionState(player, original, nativePlan.graph(),
                            Level.OVERWORLD, BlockPos.ZERO, reference));
            assertTrue(PlanningStateValidator.revalidateForExecution(player, original, nativePlan,
                    Level.OVERWORLD, BlockPos.ZERO, reference));
            assertEquals(PlanningStateValidator.ExecutionState.STOCK_UNAVAILABLE,
                    PlanningStateValidator.executionState(player, original, quotedPlan.graph(),
                            Level.OVERWORLD, BlockPos.ZERO, reference));
            extensions.verifyNoInteractions();

            extensions.when(() -> RegisteredMaterialSources.capture(player, endpoint, sources, Set.of(Items.COAL),
                    RSICraftingMaterialSources.Phase.REVALIDATE,
                    new RSICraftingMaterialSources.Plan(original.recipeId(), original.requestGeneration()), null))
                    .thenReturn(RegisteredMaterialSources.StockSnapshot.EMPTY);
            assertEquals(PlanningStateValidator.ExecutionState.QUOTE_CHANGED,
                    PlanningStateValidator.executionState(player, original, quotedPlan.graph(),
                            Level.OVERWORLD, BlockPos.ZERO, reference));
            assertEquals(PlanningStateValidator.ExecutionState.QUOTE_CHANGED,
                    PlanningStateValidator.executionState(player, original, quotedPlan.graph(),
                            Level.OVERWORLD, BlockPos.ZERO, reference));
        }
    }

    @Test
    void patternRevisionChangesInvalidateOrdinarySnapshotEvenWhenAllOtherStateMatches() {
        var before = snapshot(Map.of(), "network");
        var first = before.withPatternStamp(new PatternStamp(null, before.playerId(),
                PatternStamp.Mode.AUTHORIZED, 1L, 1L));
        var changed = first.withPatternStamp(new PatternStamp(null, before.playerId(),
                PatternStamp.Mode.AUTHORIZED, 2L, 1L));
        var revoked = first.withPatternStamp(new PatternStamp(null, before.playerId(),
                PatternStamp.Mode.UNAVAILABLE, 0L, 1L));
        var reenabled = first.withPatternStamp(new PatternStamp(null, before.playerId(),
                PatternStamp.Mode.AUTHORIZED, 1L, 2L));
        for (var newer : List.of(changed, revoked, reenabled, before)) {
            assertFalse(PlanningStateValidator.sameState(first, newer));
            assertFalse(PlanningStateValidator.sameRelevantState(first, newer, planRequiring(new ItemStack(Items.COAL), 1)));
        }
        assertTrue(PlanningStateValidator.sameState(first, first));
        assertEquals(first.patternStamp(), first.withNetworkStockReadable(false)
                .withBindingAnchor(Level.OVERWORLD, BlockPos.ZERO).withRecipeGraph(
                        first.recipeGraph(), Set.of(), false, Map.of()).patternStamp());
    }

    @Test
    void oldCallbackCannotUseValidCacheEntryFromNewPatternRevision() {
        var player = mock(ServerPlayer.class);
        UUID playerId = UUID.randomUUID();
        var recipe = ResourceLocation.parse("test:target");
        long revision = CraftPlanningRevision.current();
        var first = new PlanningSnapshot(playerId, 1L, revision, recipe, Map.of(), Map.of(),
                new ImmutableRecipeGraph(Map.of()), "network", "binding", false)
                .withPatternStamp(new PatternStamp(null, playerId, PatternStamp.Mode.AUTHORIZED, 1L, 1L));
        var newest = new PlanningSnapshot(playerId, 2L, revision, recipe, Map.of(), Map.of(),
                first.recipeGraph(), "network", "binding", false)
                .withPatternStamp(new PatternStamp(null, playerId, PatternStamp.Mode.AUTHORIZED, 2L, 1L));
        var cache = new PlanCache(100L);
        var key = new PlanCache.Key(playerId, recipe, Map.of(), 1, "");
        cache.put(key, planRequiring(new ItemStack(Items.COAL), 1), newest, 1L);
        try (var lookup = mockStatic(PatternRequest.class)) {
            lookup.when(() -> PatternRequest.isCurrent(player, null, first.patternStamp())).thenReturn(false);
            lookup.when(() -> PatternRequest.isCurrent(player, null, newest.patternStamp())).thenReturn(true);
            assertFalse(PlanningStateValidator.callbackStateCurrent(player, first, null));
            assertTrue(PlanningStateValidator.callbackStateCurrent(player, newest, null));
            assertEquals(newest, cache.get(key, 2L).snapshot());
            assertEquals(newest, cache.peekForExecution(key).snapshot());
        }
    }

    private static PlanResponse missingCoal() {
        return new PlanResponse(false, "", ItemStack.EMPTY, List.of(),
                Map.of(IngredientKey.of(new ItemStack(Items.COAL)), new PlanResponse.Availability(8, 2)),
                List.of("coal"), "test:target", List.of(), 1, PlanOutcome.MISSING_INPUTS, List.of());
    }

    private static PlanningSnapshot snapshot(Map<StackKey, Long> available,
                                             String networkFingerprint) {
        return new PlanningSnapshot(UUID.fromString("00000000-0000-0000-0000-000000000001"),
                1L, 7L, new ResourceLocation("test", "target"), available, Map.of(),
                new ImmutableRecipeGraph(Map.of()), networkFingerprint, "binding", false);
    }

    private static PlanResponse planRequiring(ItemStack stack, int quantity) {
        PlanGraphView graph = new PlanGraphView(1, List.of(), List.of(
                new PlanGraphView.EdgeView(0, 0,
                        new PlanGraphView.SourceView(true, -1, -1), stack, quantity)),
                List.of(), List.of(), List.of());
        return planWithGraph(graph);
    }

    private static PlanResponse planWithGraph(PlanGraphView graph) {
        return new PlanResponse(true, "", ItemStack.EMPTY, List.of(), Map.of(), List.of(),
                "test:target", null, null, 0, 0, 0, List.of(), 1,
                null, null, null, 0L, false, false, false, null, Set.of(), Map.of(),
                null, graph);
    }
}
