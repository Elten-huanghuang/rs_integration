package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RawTagIdentity;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.PatternDependencyBoundaries;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.feature.pattern.PatternPreviewBatch;
import com.huanghuang.rsintegration.feature.pattern.PatternPendingPreview;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternExecutionGate;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternExecutionProof;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatternConfirmationServiceTest extends BootstrapTest {
    private static final MaterialSourceSelection NETWORK = new MaterialSourceSelection(false, true, false);
    private static final String DIGEST = "a".repeat(64);

    @Test
    void materialLockDoesNotHideIndependentPatternDemandInEitherPortOrder() {
        var recipeId = ResourceLocation.parse("rsi_test:locked_pattern_root");
        var choices = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
        var selected = new ItemStack(Items.OAK_PLANKS);
        var locks = Map.of(MaterialLocks.key(recipeId, choices), selected);
        var oak = RsiTestKit.mcMat("oak_planks");
        var birch = RsiTestKit.mcMat("birch_planks");
        var iron = RsiTestKit.mcMat("iron_ingot");
        var output = RsiTestKit.mcMat("stick");
        var target = PatternTarget.of(new ItemStack(Items.IRON_INGOT));
        var a = new IngredientRef(List.of(oak, birch), 1, NbtMatchMode.ANY);
        var b = new IngredientRef(List.of(iron), 1, NbtMatchMode.EXACT).withRawTagIdentity(RawTagIdentity.ABSENT);
        var ordinary = new RecipeNode(ResourceLocation.parse("rsi_test:ordinary_iron"),
                iron, 1, List.of(new IngredientRef(List.of(RsiTestKit.mcMat("gold_ingot")), 1, NbtMatchMode.ANY)));
        var env = RsiTestKit.mockEnv();
        var recipe = mock(Recipe.class);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var recipes = mockStatic(CraftRecipeResolver.class);
             var recursiveInputs = mockStatic(CraftIngredientPlanMath.class, CALLS_REAL_METHODS)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(env.server());
            recipes.when(() -> CraftRecipeResolver.resolve(env.level(), recipeId)).thenReturn(recipe);
            for (int aPort = 0; aPort < 2; aPort++) {
                var declaredA = new IngredientSpec(choices, 1);
                var declaredB = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1);
                recursiveInputs.when(() -> CraftIngredientPlanMath.extractSingleOperationRecursiveIngredientSpecs(recipe))
                        .thenReturn(aPort == 0 ? List.of(declaredA, declaredB) : List.of(declaredB, declaredA));
                var root = new RecipeNode(recipeId, output, 1, aPort == 0 ? List.of(a, b) : List.of(b, a));
                for (boolean ordinaryExists : List.of(false, true)) {
                    var graph = new ImmutableRecipeGraph(ordinaryExists
                            ? Map.of(output, List.of(root), iron, List.of(ordinary))
                            : Map.of(output, List.of(root)));
                    var request = mock(PatternRequest.class);
                    when(request.stamp()).thenReturn(new PatternStamp(null, null, PatternStamp.Mode.AUTHORIZED, 1, 0));
                    when(request.probe(target)).thenReturn(PatternRequest.Decision.HIT);
                    var matcher = LockedRecipeProjection.patternLockedPorts(env.player(), locks);
                    var resolver = new PatternDependencyBoundaries(request, Map.of(), PlanningPreferences.empty(), locks, matcher);
                    var cut = ImmutableRecipeGraphProjector.captureRequestDependencies(graph, recipeId,
                            resource -> {
                                assertNotEquals(iron.itemId(), resource);
                                return List.of();
                            }, resolver);
                    var frozen = LockedRecipeProjection.freeze(env.player(), cut, recipeId, false, locks);
                    var inputs = frozen.recipesById().get(recipeId).inputs();
                    assertNull(inputs.get(aPort).patternBoundary());
                    assertEquals(List.of(oak), inputs.get(aPort).alternatives());
                    var edge = inputs.get(1 - aPort).patternBoundary();
                    assertNotNull(edge);
                    assertEquals(target, edge.target());
                    assertTrue(edge.unknown());
                    assertFalse(frozen.recipesById().containsKey(ordinary.recipeId()));
                    var unresolved = PureRecipePlanner.resolve(frozen, Map.of(oak, 1L), inputs, 32);
                    assertTrue(unresolved.hasPendingPatterns());
                    assertFalse(unresolved.feasible());
                    assertTrue(PureRecipePlanner.resolve(frozen, Map.of(oak, 1L, iron, 1L), inputs, 32).feasible());
                    verify(request, times(1)).probe(target);
                    // 真实动态边与声明位置不同且不满足声明锁时，不能误认成显式普通边。
                    assertTrue(resolver.resolve(root, aPort, b).unknown());
                    verify(request, times(2)).probe(target);
                }
            }
        }
    }

    @Test
    void ordinaryServerRequiresExplicitOptInAutoCraftingAndLiveServerThread() {
        var player = mock(ServerPlayer.class);
        // 普通服务器而不是 GameTestServer：使用与生产完全相同的门，不能依赖测试专用绕过。
        var server = mock(MinecraftServer.class);
        when(player.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        var previousPattern = RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW;
        var previousAuto = RSIntegrationConfig.ENABLE_AUTO_CRAFTING;
        var pattern = mock(ForgeConfigSpec.BooleanValue.class);
        var auto = mock(ForgeConfigSpec.BooleanValue.class);
        try {
            RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW = pattern;
            RSIntegrationConfig.ENABLE_AUTO_CRAFTING = auto;
            when(pattern.get()).thenReturn(false);
            when(auto.get()).thenReturn(true);
            assertFalse(PatternExecutionGate.enabled(player), "默认/明确关闭时不准入");
            when(pattern.get()).thenReturn(true);
            when(auto.get()).thenReturn(false);
            assertFalse(PatternExecutionGate.enabled(player), "自动合成关闭时保持只读");
            when(auto.get()).thenReturn(true);
            assertTrue(PatternExecutionGate.enabled(player));
            when(player.hasDisconnected()).thenReturn(true);
            assertFalse(PatternExecutionGate.enabled(player));
            when(player.hasDisconnected()).thenReturn(false);
            when(player.isRemoved()).thenReturn(true);
            assertFalse(PatternExecutionGate.enabled(player));
            when(player.isRemoved()).thenReturn(false);
            when(server.isSameThread()).thenReturn(false);
            assertFalse(PatternExecutionGate.enabled(player));
            when(server.isSameThread()).thenReturn(true);
            when(auto.get()).thenThrow(new IllegalStateException("unavailable configuration"));
            assertFalse(PatternExecutionGate.enabled(player));
        } finally {
            RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW = previousPattern;
            RSIntegrationConfig.ENABLE_AUTO_CRAFTING = previousAuto;
        }
    }

    @Test
    void confirmingRawTargetOwnerNetworkQuantityAndSourcesMustMatchTheCertifiedReceipt() {
        var player = mock(ServerPlayer.class);
        var stamp = stamp();
        when(player.getUUID()).thenReturn(stamp.player());
        var recipe = ResourceLocation.parse("test:target");
        var otherKey = MaterialLocks.key(ResourceLocation.parse("test:other"), Ingredient.of(Items.GOLD_INGOT));
        var selected = new ItemStack(Items.GOLD_INGOT);
        var prefs = new PlanningPreferences(Map.of(), Map.of(otherKey, selected), Set.of(), MaterialSourceSelection.ALL);
        var snapshot = new PlanningSnapshot(stamp.player(), 1, CraftPlanningRevision.current(), recipe,
                Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "network", "binding", Set.of(),
                false, prefs).withBindingAnchor(Level.OVERWORLD, null).withPatternStamp(stamp);
        var output = new ItemStack(Items.IRON_INGOT);
        var target = PatternTarget.of(output);
        var initial = new PatternInitialUse(stamp, prefs.materialSources(), Map.of(), PatternInitialUse.Detail.NONE);
        var proof = new PatternExecutionProof(stamp, target, 1, target, 1, initial, Map.of(), Map.of());
        var plan = new PlanResponse(true, "", output, List.of(), Map.of(), List.of(), recipe.toString(),
                List.of(), 1, PlanOutcome.READY, List.of());
        var entry = new PlanCache.Entry(plan, snapshot, null, null, false, 1, proof);

        assertTrue(matches(entry, player, recipe, 1, output, stamp.reference(), prefs));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            prefs.write(buffer);
            var decoded = PlanningPreferences.read(buffer);
            assertEquals(prefs, decoded);
            assertEquals(prefs.hashCode(), decoded.hashCode());
            assertTrue(matches(entry, player, recipe, 1, output, stamp.reference(), decoded));
        } finally {
            buffer.release();
        }
        selected.getOrCreateTag().putInt("variant", 1);
        var changedTag = new PlanningPreferences(Map.of(), Map.of(otherKey, selected), Set.of());
        assertFalse(matches(entry, player, recipe, 1, output, stamp.reference(), changedTag));
        var locks = Map.of(MaterialLocks.key(recipe, Ingredient.of(Items.IRON_INGOT, Items.GOLD_INGOT)), output);
        assertFalse(PatternConfirmationService.matchesConfirmation(entry, player, recipe, Map.of(),
                Level.OVERWORLD.location(), null, 1, false, null, output, OutputDestination.RS_NETWORK,
                MachineSelectionMode.AUTO, stamp.reference(), locks, prefs));
        var emptyTag = output.copy();
        emptyTag.setTag(new CompoundTag());
        assertFalse(matches(entry, player, recipe, 1, emptyTag, stamp.reference(), prefs));
        assertFalse(matches(entry, player, recipe, 2, output, stamp.reference(), prefs));
        assertFalse(matches(entry, player, recipe, 1, output,
                new StorageReference(stamp.reference().backendId(), "another-network"), prefs));
        var changedSources = new PlanningPreferences(Map.of(), prefs.ingredientChoices(), Set.of(), NETWORK);
        assertFalse(matches(entry, player, recipe, 1, output, stamp.reference(), changedSources));
        var mismatchedProof = new PatternExecutionProof(stamp, target, 1, target, 1,
                new PatternInitialUse(stamp, NETWORK, Map.of(), PatternInitialUse.Detail.NONE), Map.of(), Map.of());
        var invalidEntry = new PlanCache.Entry(plan, snapshot, null, null, false, 1, mismatchedProof);
        assertFalse(matches(invalidEntry, player, recipe, 1, output, stamp.reference(), prefs));
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        assertFalse(matches(entry, player, recipe, 1, output, stamp.reference(), prefs));
    }

    @Test
    void evenMatchingCertifiedReceiptCannotOverrideExplicitRootNoRecipeOrExclusion() {
        var player = mock(ServerPlayer.class);
        var stamp = stamp();
        when(player.getUUID()).thenReturn(stamp.player());
        var recipe = ResourceLocation.parse("minecraft:oak_planks");
        var output = new ItemStack(Items.OAK_PLANKS, 4);
        var target = PatternTarget.of(output);
        var initial = new PatternInitialUse(stamp, MaterialSourceSelection.ALL,
                Map.of(), PatternInitialUse.Detail.NONE);
        var proof = new PatternExecutionProof(stamp, target, 4, target, 4, initial, Map.of(), Map.of());
        var plan = new PlanResponse(true, "", output, List.of(), Map.of(), List.of(), recipe.toString(),
                List.of(), 1, PlanOutcome.READY, List.of());
        for (var prefs : List.of(
                new PlanningPreferences(Map.of("minecraft:oak_planks", RecipeChoice.NoRecipe.INSTANCE),
                        Map.of(), Set.of(), MaterialSourceSelection.ALL),
                new PlanningPreferences(Map.of(), Map.of(), Set.of(recipe), MaterialSourceSelection.ALL))) {
            // 故意构造所有其它字段、来源及代次一致的旧证书，禁止选择仍绝不能确认该根。
            var snapshot = routeSnapshot(stamp, recipe, prefs).withBindingAnchor(Level.OVERWORLD, null);
            var entry = new PlanCache.Entry(plan, snapshot, null, null, false, 1, proof);
            assertFalse(matches(entry, player, recipe, 1, output, stamp.reference(), prefs));
        }
    }

    @Test
    void rootPreferenceResponsesRetainTheirDistinctDiagnosticsAndSameExactMaterialAccounting() {
        var recipe = ResourceLocation.parse("test:explicitly_disabled");
        var target = new ItemStack(Items.OAK_PLANKS);
        target.getOrCreateTag().putString("variant", "selected");
        var other = target.copy();
        other.getOrCreateTag().putString("variant", "other");
        var stock = Map.of(StackKey.of(target, true), 2L, StackKey.of(other, true), 20L);
        var excluded = CraftPlanPreferenceResponses.excluded(recipe, target, 4, stock);
        var noRecipe = CraftPlanPreferenceResponses.noRecipe(recipe, target, 4, stock);
        assertEquals(IntegrationDiagnosticCode.RECIPE_EXCLUDED, excluded.diagnostics().get(0).code());
        assertEquals(IntegrationDiagnosticCode.MISSING_MATERIALS, noRecipe.diagnostics().get(0).code());
        assertEquals(List.of(Component.translatable("rsi.plan.failure.recipe_excluded")), excluded.modWarnings());
        assertEquals(List.of(Component.translatable("rsi.plan.failure.no_recipe")), noRecipe.modWarnings());
        for (var plan : List.of(excluded, noRecipe)) {
            assertEquals(recipe.toString(), plan.recipeId());
            assertEquals(PlanOutcome.NO_RECIPE, plan.outcome());
            assertFalse(plan.success());
            assertFalse(plan.canConfirmExecution());
            assertNull(plan.graph());
            assertEquals(4, plan.repeatCount());
            assertEquals(Map.of(IngredientKey.of(target), new PlanResponse.Availability(4, 2, 2)), plan.materials());
            assertEquals(List.of(target.getDescriptionId()), plan.missing());
        }
    }

    @Test
    void nativeRecalculationMustPreserveFingerprintExactOutsideMaterialAndSuccess() {
        var stamp = stamp();
        var target = PatternTarget.of(new ItemStack(Items.SANDSTONE));
        var sand = FrozenKey.item(new ItemStack(Items.SAND));
        var leaf = new PatternLeaf(stamp, target, 1, Map.of(sand, 4L), DIGEST);
        assertTrue(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.OK,
                Map.of(sand, 4L), DIGEST, true)));
        assertFalse(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.OK,
                Map.of(sand, 3L), DIGEST, true)));
        assertFalse(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.OK,
                Map.of(sand, 4L), "b".repeat(64), true)));
        assertFalse(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.OK,
                Map.of(sand, 4L), "", true)));
        assertFalse(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.MISSING,
                Map.of(), "", false)));
        var altered = new ItemStack(Items.SAND);
        altered.setTag(new CompoundTag());
        assertFalse(PatternConfirmationService.matchesNative(leaf, preview(NativePatternPreview.Status.OK,
                Map.of(FrozenKey.item(altered), 4L), DIGEST, true)));
    }

    @Test
    void combinedBillCannotConfirmShortageOrOrdinaryAliasOrOtherMaterialSource() {
        var stamp = stamp();
        var item = new ItemStack(Items.IRON_INGOT);
        var exact = FrozenKey.item(item);
        var emptyTag = item.copy();
        emptyTag.setTag(new CompoundTag());
        var alias = FrozenKey.item(emptyTag);
        var lines = Map.of(exact, new PatternInitialUse.InitialLine(StackKey.of(item, true), 2, alias));
        var initial = new PatternInitialUse(stamp, NETWORK, lines, PatternInitialUse.Detail.NONE);
        var verified = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED, Map.of(exact, 6L),
                Map.of(exact, 2L), Map.of(), PatternInitialUse.Detail.NONE);
        assertTrue(PatternConfirmationService.sameNetworkOnly(initial, verified));
        var conflict = new PatternBatchStock.Check(PatternBatchStock.Status.CONFLICT, Map.of(exact, 6L),
                Map.of(exact, 2L), Map.of(exact, 1L), PatternInitialUse.Detail.SHORTAGE);
        assertFalse(PatternConfirmationService.sameNetworkOnly(initial, conflict));
        var changedRaw = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED, Map.of(alias, 6L),
                Map.of(alias, 2L), Map.of(), PatternInitialUse.Detail.NONE);
        assertFalse(PatternConfirmationService.sameNetworkOnly(initial, changedRaw));
        assertTrue(PatternConfirmationService.sameNetworkOnly(new PatternInitialUse(stamp, MaterialSourceSelection.ALL,
                lines, PatternInitialUse.Detail.NONE), verified));
        assertFalse(PatternConfirmationService.sameNetworkOnly(new PatternInitialUse(stamp,
                new MaterialSourceSelection(true, false, true), lines, PatternInitialUse.Detail.NONE), verified));
    }

    @Test
    void selectedInventoryAndBackpackDoNotBlockActualAllNetworkFundingOrReadPersonalItems() {
        var stamp = stamp();
        var log = FrozenKey.item(new ItemStack(Items.OAK_LOG));
        var cobble = FrozenKey.item(new ItemStack(Items.COBBLESTONE));
        var emptyStack = new ItemStack(Items.COBBLESTONE);
        emptyStack.setTag(new CompoundTag());
        var alias = FrozenKey.item(emptyStack);
        var lines = Map.of(cobble, new PatternInitialUse.InitialLine(
                StackKey.plain(Items.COBBLESTONE), 8, alias));
        var output = new ItemStack(Items.LEVER);
        var target = PatternTarget.of(output);
        var preview = preview(NativePatternPreview.Status.OK, Map.of(log, 2L), DIGEST, true);
        var base = PatternPendingPreview.root(ResourceLocation.parse("minecraft:lever"), output,
                1, null, null, null, null, stamp.reference(), new PatternBoundary(target, false));
        for (var sources : List.of(NETWORK, new MaterialSourceSelection(true, true, false),
                new MaterialSourceSelection(false, true, true), MaterialSourceSelection.ALL)) {
            var initial = new PatternInitialUse(stamp, sources, lines, PatternInitialUse.Detail.NONE);
            var stock = PatternBatchStock.verify(initial, List.of(preview), keys -> {
                assertEquals(Set.of(log, cobble, alias), keys);
                return Map.of(log, 2L, cobble, 8L, alias, 0L);
            }, items -> fail("原网已足够时，不应额外扫描或预留个人物品"), requested -> {
                assertEquals(Map.of(log, 2L, cobble, 8L), requested);
                return requested;
            });
            assertEquals(PatternBatchStock.Status.VERIFIED, stock.status());
            assertEquals(Map.of(cobble, 8L), stock.sameNetworkRsi());
            assertTrue(PatternConfirmationService.sameNetworkOnly(initial, stock));
            var proof = new PatternExecutionProof(stamp, target, 1, target, 1, initial,
                    stock.required(), stock.sameNetworkRsi());
            assertEquals(sources, proof.initial().sources());
            var batch = new PatternPreviewBatch(List.of(new PatternPreviewBatch.Entry(target, 1, preview)),
                    stock, false, initial);
            var presentation = PatternPendingPreview.withNativeResults(base, batch);
            assertTrue(presentation.diagnostics().stream().noneMatch(row ->
                    List.of("network_only_required", "native_carried_input").contains(row.arguments().get(1))));
        }
    }

    @Test
    void actualOrdinaryCarriedShareCannotBecomeExecutionProofAndIsReportedOnlyForVerifiedShare() {
        var stamp = stamp();
        var log = FrozenKey.item(new ItemStack(Items.OAK_LOG));
        var cobble = FrozenKey.item(new ItemStack(Items.COBBLESTONE));
        var logical = StackKey.plain(Items.COBBLESTONE);
        var output = new ItemStack(Items.LEVER);
        var target = PatternTarget.of(output);
        var initial = new PatternInitialUse(stamp, MaterialSourceSelection.ALL,
                Map.of(cobble, new PatternInitialUse.InitialLine(logical, 8, null)), PatternInitialUse.Detail.NONE);
        var preview = preview(NativePatternPreview.Status.OK, Map.of(log, 2L), DIGEST, true);
        var stock = PatternBatchStock.verify(initial, List.of(preview), keys -> Map.of(log, 2L, cobble, 5L),
                items -> {
                    assertEquals(Set.of(Items.COBBLESTONE), items);
                    return Map.of(logical, 3L);
                }, required -> {
                    assertEquals(Map.of(log, 2L, cobble, 5L), required);
                    return required;
                });
        assertEquals(PatternBatchStock.Status.VERIFIED, stock.status());
        assertEquals(Map.of(cobble, 5L), stock.sameNetworkRsi());
        assertFalse(PatternConfirmationService.sameNetworkOnly(initial, stock));
        assertThrows(IllegalArgumentException.class, () -> new PatternExecutionProof(stamp,
                target, 1, target, 1, initial, stock.required(), stock.sameNetworkRsi()));
        var base = PatternPendingPreview.root(ResourceLocation.parse("minecraft:lever"), output,
                1, null, null, null, null, stamp.reference(), new PatternBoundary(target, false));
        var entry = new PatternPreviewBatch.Entry(target, 1, preview);
        var plan = PatternPendingPreview.withNativeResults(base, new PatternPreviewBatch(List.of(entry), stock, false, initial));
        assertFalse(plan.canConfirmExecution());
        var carried = plan.diagnostics().stream().filter(row -> row.arguments().get(1).equals("native_carried_input")).toList();
        assertEquals(1, carried.size());
        assertEquals(List.of("minecraft:cobblestone", "ABSENT", "3"), carried.get(0).arguments().subList(2, 5));
        assertTrue(plan.diagnostics().stream().noneMatch(row -> row.arguments().get(1).equals("network_only_required")));
        var unknown = PatternPendingPreview.withNativeResults(base, new PatternPreviewBatch(List.of(entry),
                PatternBatchStock.unknown(PatternInitialUse.Detail.CARRIED_UNVERIFIED), false, initial));
        assertTrue(unknown.diagnostics().stream().noneMatch(row -> row.arguments().get(1).equals("native_carried_input")));
    }

    @Test
    void nativeInputsAvailableOnlyInPersonalInventoryCannotFundNetworkEvenWhenSelected() {
        var stamp = stamp();
        var log = FrozenKey.item(new ItemStack(Items.OAK_LOG));
        var initial = new PatternInitialUse(stamp, MaterialSourceSelection.ALL, Map.of(), PatternInitialUse.Detail.NONE);
        var result = PatternBatchStock.verify(initial,
                List.of(preview(NativePatternPreview.Status.OK, Map.of(log, 2L), DIGEST, true)),
                keys -> Map.of(log, 1L), items -> fail("原生原料不得从随身来源补齐"), required -> Map.of(log, 1L));
        assertEquals(PatternBatchStock.Status.CONFLICT, result.status());
        assertEquals(Map.of(log, 1L), result.deficits());
        assertFalse(PatternConfirmationService.sameNetworkOnly(initial, result));

        var disabled = new PatternInitialUse(stamp, new MaterialSourceSelection(true, false, true),
                Map.of(), PatternInitialUse.Detail.NONE);
        var unfunded = PatternBatchStock.verify(disabled,
                List.of(preview(NativePatternPreview.Status.OK, Map.of(), DIGEST, true)),
                keys -> fail("未启用存储网络"), items -> fail("未启用存储网络"),
                required -> fail("未启用存储网络"));
        assertEquals(PatternInitialUse.Detail.NETWORK_SOURCE_DISABLED, unfunded.detail());
        assertFalse(PatternConfirmationService.sameNetworkOnly(disabled, unfunded));
    }

    @Test
    void actualNativeMembershipSeparatesUnrelatedHistoryFromRealRecipeAndIngredientConstraints() {
        var stamp = stamp();
        var root = ResourceLocation.parse("minecraft:oak_stairs");
        var planks = ResourceLocation.parse("minecraft:oak_planks");
        var history = new HashMap<String, RecipeChoice>();
        var materials = new HashMap<String, ItemStack>();
        for (int i = 0; i < 26; i++) history.put("rsi_test:other_output_" + i,
                new RecipeChoice.Normal(ResourceLocation.parse("rsi_test:other_recipe_" + i)));
        for (int i = 0; i < 3; i++) {
            var id = ResourceLocation.parse("rsi_test:other_material_" + i);
            materials.put(MaterialLocks.key(id, Ingredient.of(Items.GOLD_INGOT)), new ItemStack(Items.GOLD_INGOT));
        }
        var unrelated = ResourceLocation.parse("minecraft:gold_ingot_from_gold_block");
        var scope = new NativePatternPreview.RouteScope(Set.of(
                new NativePatternPreview.ProducedRoute(root, root, root),
                new NativePatternPreview.ProducedRoute(planks, planks, planks)));
        var actual = new NativePatternPreview(NativePatternPreview.Status.OK, List.of(), 98, Map.of(), true,
                1, DIGEST, scope);
        var prefs = new PlanningPreferences(history, materials, Set.of(unrelated), MaterialSourceSelection.ALL);
        assertTrue(PatternConfirmationService.compatibleNativeRoutes(routeSnapshot(stamp, root, prefs),
                null, List.of(actual)));

        // 实际子树确实采用用户指定的标准配方时可验证兼容；若要求另一路线、禁止制造或删掉其 recipe，则拒绝。
        history.put(planks.toString(), new RecipeChoice.Normal(planks));
        assertTrue(PatternConfirmationService.compatibleNativeRoutes(routeSnapshot(stamp, root,
                new PlanningPreferences(history, materials, Set.of(unrelated))), null, List.of(actual)));
        history.put(planks.toString(), new RecipeChoice.Normal(ResourceLocation.parse("rsi_test:alternate_planks")));
        assertFalse(PatternConfirmationService.compatibleNativeRoutes(routeSnapshot(stamp, root,
                new PlanningPreferences(history, materials, Set.of(unrelated))), null, List.of(actual)));
        history.put(planks.toString(), RecipeChoice.NoRecipe.INSTANCE);
        assertFalse(PatternConfirmationService.compatibleNativeRoutes(routeSnapshot(stamp, root,
                new PlanningPreferences(history, materials, Set.of(unrelated))), null, List.of(actual)));
        history.remove(planks.toString());
        assertFalse(PatternConfirmationService.compatibleNativeRoutes(routeSnapshot(stamp, root,
                new PlanningPreferences(history, materials, Set.of(planks))), null, List.of(actual)));

        materials.put(MaterialLocks.key(planks, Ingredient.of(Items.OAK_LOG, Items.STRIPPED_OAK_LOG)),
                new ItemStack(Items.OAK_LOG));
        assertFalse(PatternConfirmationService.compatibleNativeRoutes(routeSnapshot(stamp, root,
                new PlanningPreferences(history, materials, Set.of(unrelated))), null, List.of(actual)));
        assertFalse(PatternConfirmationService.compatibleNativeRoutes(routeSnapshot(stamp, root,
                prefs), null, List.of(preview(NativePatternPreview.Status.OK, Map.of(), DIGEST, true))));
    }

    @Test
    void nativeRouteMembershipUsesExactPreferenceBeforeGeneralAndRejectsUnknownProcessingRecipe() {
        var stamp = stamp();
        var root = ResourceLocation.parse("minecraft:oak_stairs");
        var item = new ItemStack(Items.DIAMOND_SWORD);
        item.getOrCreateTag().putInt("variant", 1);
        var itemId = ResourceLocation.parse("minecraft:diamond_sword");
        var exact = PlanningPreferences.preferenceKey(item);
        var recipe = ResourceLocation.parse("rsi_test:sword_recipe");
        var exactPreference = new PlanningPreferences(Map.of(itemId.toString(), RecipeChoice.NoRecipe.INSTANCE,
                exact.toString(), new RecipeChoice.Normal(recipe)), Map.of(), Set.of());
        var scope = new NativePatternPreview.RouteScope(Set.of(
                new NativePatternPreview.ProducedRoute(itemId, exact, recipe)));
        var verified = new NativePatternPreview(NativePatternPreview.Status.OK, List.of(), 0, Map.of(), true, 1, DIGEST, scope);
        assertTrue(PatternConfirmationService.compatibleNativeRoutes(routeSnapshot(stamp, root, exactPreference), null, List.of(verified)));
        var processing = new NativePatternPreview(NativePatternPreview.Status.OK, List.of(), 0, Map.of(), true, 1, DIGEST,
                new NativePatternPreview.RouteScope(Set.of(new NativePatternPreview.ProducedRoute(itemId, exact, null))));
        assertFalse(PatternConfirmationService.compatibleNativeRoutes(routeSnapshot(stamp, root, exactPreference), null, List.of(processing)));
    }

    private static PlanningSnapshot routeSnapshot(PatternStamp stamp, ResourceLocation recipe, PlanningPreferences prefs) {
        return new PlanningSnapshot(stamp.player(), 1, CraftPlanningRevision.current(), recipe,
                Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "", "", Set.of(), false, prefs).withPatternStamp(stamp);
    }

    @Test
    void successfulCalculationWithoutSafeWriteProofHasSpecificDiagnosticInsteadOfIdentityFailure() {
        var stamp = stamp();
        var player = mock(ServerPlayer.class);
        var recipe = ResourceLocation.parse("minecraft:oak_planks");
        var output = new ItemStack(Items.OAK_PLANKS, 4);
        var target = PatternTarget.of(output);
        var prefs = new PlanningPreferences(Map.of(), Map.of(), Set.of(), MaterialSourceSelection.ALL);
        var snapshot = routeSnapshot(stamp, recipe, prefs);
        var key = new PlanCache.Key(stamp.player(), recipe, Map.of(), 1, "");
        var base = PatternPendingPreview.root(recipe, output, 1, null, null, null, null, stamp.reference(),
                new PatternBoundary(target, false));
        var initial = new PatternInitialUse(stamp, MaterialSourceSelection.ALL, Map.of(), PatternInitialUse.Detail.NONE);
        var stock = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED, Map.of(), Map.of(), Map.of(),
                PatternInitialUse.Detail.NONE);
        var sink = mock(CraftPlanResultDispatcher.Sink.class);
        try (var gate = mockStatic(PatternExecutionGate.class)) {
            gate.when(() -> PatternExecutionGate.enabled(player)).thenReturn(true);
            for (var status : List.of(NativePatternPreview.Status.OK, NativePatternPreview.Status.MISSING)) {
                var preview = new NativePatternPreview(status, List.of(), 0, Map.of(), true, 1, "");
                var batch = new PatternPreviewBatch(List.of(new PatternPreviewBatch.Entry(target, 4, preview)),
                        stock, false, initial);
                var blocked = PatternPreviewGraph.publish(player, key, snapshot, base, null, batch, sink);
                assertNotNull(blocked);
                assertEquals("native_certification_blocked", blocked.arguments().get(1));
                assertEquals(status == NativePatternPreview.Status.OK ? "WRITE_FENCE" : "NATIVE_STATUS",
                        blocked.arguments().get(2));
            }
            var noProof = new NativePatternPreview(NativePatternPreview.Status.OK, List.of(), 0, Map.of(), false, 1, "");
            var blocked = PatternPreviewGraph.publish(player, key, snapshot, base, null,
                    new PatternPreviewBatch(List.of(new PatternPreviewBatch.Entry(target, 4, noProof)),
                            stock, false, initial), sink);
            assertNotNull(blocked);
            assertEquals("EVIDENCE", blocked.arguments().get(2));
        }
        verifyNoInteractions(sink);
    }

    @Test
    void allDelegatedGroupsMustMatchUniqueExactTargetsQuantitiesAndTheSummedSharedStock() {
        var stamp = stamp();
        var sand = FrozenKey.item(new ItemStack(Items.SAND));
        var first = new PatternLeaf(stamp, PatternTarget.of(new ItemStack(Items.SANDSTONE)), 1,
                Map.of(sand, 4L), DIGEST);
        var second = new PatternLeaf(stamp, PatternTarget.of(new ItemStack(Items.GLASS)), 2,
                Map.of(sand, 2L), DIGEST);
        var leaves = List.of(first, second);
        var firstEntry = new PatternPreviewBatch.Entry(first.target(), first.amount(),
                preview(NativePatternPreview.Status.OK, first.external(), DIGEST, true));
        var secondEntry = new PatternPreviewBatch.Entry(second.target(), second.amount(),
                preview(NativePatternPreview.Status.OK, second.external(), DIGEST, true));
        var entries = List.of(firstEntry, secondEntry);
        var all = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED,
                Map.of(sand, 7L), Map.of(sand, 1L), Map.of(), PatternInitialUse.Detail.NONE);
        assertTrue(PatternConfirmationService.matchesBatch(leaves, new PatternPreviewBatch(entries, all, false)));
        assertFalse(PatternConfirmationService.matchesBatch(leaves, new PatternPreviewBatch(entries, all, true)));
        assertFalse(PatternConfirmationService.matchesBatch(leaves, new PatternPreviewBatch(List.of(firstEntry), all, false)));
        assertFalse(PatternConfirmationService.matchesBatch(leaves,
                new PatternPreviewBatch(List.of(firstEntry, firstEntry), all, false)));
        var individualOnly = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED,
                Map.of(sand, 5L), Map.of(sand, 1L), Map.of(), PatternInitialUse.Detail.NONE);
        assertFalse(PatternConfirmationService.matchesBatch(leaves, new PatternPreviewBatch(entries, individualOnly, false)));
        var changed = new PatternPreviewBatch.Entry(second.target(), 3L, secondEntry.preview());
        assertFalse(PatternConfirmationService.matchesBatch(leaves,
                new PatternPreviewBatch(List.of(firstEntry, changed), all, false)));
    }

    private static boolean matches(PlanCache.Entry entry, ServerPlayer player, ResourceLocation recipe, int repeat,
                                   ItemStack output, StorageReference storage, PlanningPreferences preferences) {
        return PatternConfirmationService.matchesConfirmation(entry, player, recipe, Map.of(), Level.OVERWORLD.location(),
                null, repeat, false, null, output, OutputDestination.RS_NETWORK, MachineSelectionMode.AUTO,
                storage, Map.of(), preferences);
    }

    private static PatternStamp stamp() {
        return new PatternStamp(new StorageReference(new StorageBackendId("refinedstorage"), "test"),
                UUID.randomUUID(), PatternStamp.Mode.AUTHORIZED, 1, 1);
    }

    private static NativePatternPreview preview(NativePatternPreview.Status status, Map<FrozenKey, Long> external,
                                                 String digest, boolean verified) {
        return new NativePatternPreview(status, List.of(), 0, external, verified, 1L, digest);
    }
}
