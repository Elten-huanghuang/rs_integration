package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.DeepPlanningFixture;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.AllocationId;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.graph.SupplementalPlanningPort;
import com.huanghuang.rsintegration.crafting.graph.TerminalGraphComposer;
import com.huanghuang.rsintegration.crafting.graph.UnresolvedDemand;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.plan.server.PlanResponsePublisher;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.PureDemandTreeInspector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.Feasibility;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.PlannedStep;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.Result;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.Status;
import com.huanghuang.rsintegration.crafting.planning.SelfAmplifyingRecipePolicy;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.service.CraftDisplayMaterials;
import com.huanghuang.rsintegration.crafting.service.CraftExecutionRequestService;
import com.huanghuang.rsintegration.crafting.service.CraftExecutionService;
import com.huanghuang.rsintegration.crafting.service.CraftIngredientPlanMath;
import com.huanghuang.rsintegration.crafting.service.CraftMachineBindingSupport;
import com.huanghuang.rsintegration.crafting.service.CraftMarketPlanService;
import com.huanghuang.rsintegration.crafting.service.CraftMaxCraftableSearchService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanCacheKeys;
import com.huanghuang.rsintegration.crafting.service.CraftPreviewLifecycle;
import com.huanghuang.rsintegration.crafting.service.CraftPlanDecisionRules;
import com.huanghuang.rsintegration.crafting.service.CraftPlanDecisionRules.FrozenPlanAssessment;
import com.huanghuang.rsintegration.crafting.service.CraftPlanResultDispatcher;
import com.huanghuang.rsintegration.crafting.service.CraftPlanStorageService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningGraphSupport;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftPreparationPlans;
import com.huanghuang.rsintegration.crafting.service.CraftPureExecutionPlanner;
import com.huanghuang.rsintegration.crafting.service.CraftRecipeResolver;
import com.huanghuang.rsintegration.crafting.service.CraftTerminalSteps;
import com.huanghuang.rsintegration.crafting.service.FrozenMaterialPlanning;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.service.LockedRecipeProjection;
import com.huanghuang.rsintegration.crafting.service.SupplementalPlanningCoordinator;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyRSModule;
import com.huanghuang.rsintegration.mods.farmingforblockheads.MarketRecipeWrapper;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.ModIds;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.fuzzyIng;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.graph;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.ing;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.mat;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.mcMat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GenericCraftPacketTest extends BootstrapTest {

    @BeforeAll
    static void loadServerConfig() {
        RsiTestKit.initModConfigs();
        EreAlchemyRSModule.INSTANCE.registerModType();
    }

    @Test
    void recursiveRecipeResolverRejectsAlkahestryButKeepsOrdinaryRecipes() {
        var level = mock(ServerLevel.class);
        var manager = mock(RecipeManager.class);
        when(level.getRecipeManager()).thenReturn(manager);
        var excludedId = id("reliquary:alkahestry/crafting/netherrack");
        var ordinaryId = id("reliquary:alkahestry_tome");
        Recipe<?> excluded = mock(Recipe.class), ordinary = mock(Recipe.class);
        when(excluded.getId()).thenReturn(excludedId);
        when(ordinary.getId()).thenReturn(ordinaryId);
        when(manager.byKey(excludedId)).thenAnswer(c -> Optional.of(excluded));
        when(manager.byKey(ordinaryId)).thenAnswer(c -> Optional.of(ordinary));

        assertNull(CraftRecipeResolver.resolve(level, excludedId));
        assertEquals(ordinary, CraftRecipeResolver.resolve(level, ordinaryId));
        assertEquals(excluded, manager.byKey(excludedId).orElseThrow());
    }

    @Test
    void directRecursiveTerminalPlanCountsAsASelectedPlanner() {
        assertTrue(CraftPlanningApplicationService.hasSelectedCraftingPlanner(false, true, false));
        assertFalse(CraftPlanningApplicationService.hasSelectedCraftingPlanner(false, false, false));
    }

    @Test
    void scopedAlchemyGraphIncludesWorldSpecificReusableAspectsWithoutChangingTheSharedIndex() {
        var env = RsiTestKit.mockEnv();
        var recipe = mock(Recipe.class);
        var recipeId = id("embers:alchemy/adhesive");
        var input = new IngredientSpec(Ingredient.of(Items.CLAY_BALL), 1);
        var catalyst = new IngredientSpec(Ingredient.of(Items.GOLD_INGOT), 1, DemandRole.CATALYST);
        var output = mcMat("slime_ball");
        var clay = mcMat("clay_ball");
        var gold = mcMat("gold_ingot");
        var iron = mcMat("iron_ingot");
        var node = new RecipeNode(recipeId, output, 1, List.of(ing(1, clay)),
                ModIds.ID_EMBERS_ALCHEMY, id("embers:alchemy"));
        var goldRecipe = nodeOf("gold", gold, 1, ing(1, iron));
        var shared = graph(node, goldRecipe);
        var alchemyType = ModType.byId(ModIds.ID_EMBERS_ALCHEMY);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var recipes = mockStatic(CraftRecipeResolver.class);
             var bindings = mockStatic(CraftMachineBindingSupport.class);
             var policy = mockStatic(CraftExecutionPolicy.class);
             var materials = mockStatic(RecipeIngredients.class);
             var recursiveInputs = mockStatic(CraftIngredientPlanMath.class, CALLS_REAL_METHODS)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(env.server());
            recipes.when(() -> CraftRecipeResolver.resolve(env.level(), recipeId)).thenReturn(recipe);
            bindings.when(() -> CraftMachineBindingSupport.isRecipeAvailableForPlanning(env.player(), recipe)).thenReturn(true);
            bindings.when(() -> CraftMachineBindingSupport.hasBindingForExecutionType(env.player(), recipe, alchemyType)).thenReturn(true);
            policy.when(() -> CraftExecutionPolicy.requiresBoundMachine(alchemyType)).thenReturn(true);
            policy.when(() -> CraftExecutionPolicy.requiresBoundMachine(recipe, alchemyType)).thenReturn(true);
            recursiveInputs.when(() -> CraftIngredientPlanMath.extractSingleOperationRecursiveIngredientSpecs(recipe))
                    .thenReturn(List.of(input));
            materials.when(() -> RecipeIngredients.applyPlanningIngredientContext(recipe, env.player(), List.of(input), false))
                    .thenReturn(List.of(input, catalyst));
            materials.when(() -> RecipeIngredients.applyPlanningIngredientContext(recipe, env.player(), List.of(input), true))
                    .thenReturn(List.of(input));

            var scoped = CraftPlanningApplicationService.scopedBindingAwareGraph(env.player(), shared, recipeId, false).graph();
            assertEquals(2, scoped.recipesById().get(recipeId).inputs().size());
            assertEquals(DemandRole.CATALYST, scoped.recipesById().get(recipeId).inputs().get(1).role());
            assertTrue(scoped.recipesById().containsKey(goldRecipe.recipeId()),
                    "世界相关催化剂补入后，其生产配方不能已经被依赖裁剪删除");
            var planned = PureRecipePlanner.resolve(scoped, Map.of(clay, 20L, iron, 1L),
                    SelfAmplifyingRecipePolicy.scaleTargetInputs(scoped.recipesById().get(recipeId), 20), 10);
            assertTrue(planned.feasible());
            assertEquals(1L, planned.steps().stream().filter(s -> s.recipeId().equals(goldRecipe.recipeId()))
                    .findFirst().orElseThrow().batches(), "可复用象征只需生产一份");
            assertEquals(1, shared.recipesById().get(recipeId).inputs().size());
            assertEquals(1, CraftPlanningApplicationService.scopedBindingAwareGraph(env.player(), shared, recipeId, true)
                    .graph().recipesById().get(recipeId).inputs().size());

            materials.when(() -> RecipeIngredients.applyPlanningIngredientContext(recipe, env.player(), List.of(input), false))
                    .thenReturn(List.of(input, new IngredientSpec(Ingredient.of(Items.IRON_PICKAXE), 1, DemandRole.DURABILITY)));
            assertTrue(CraftPlanningApplicationService.scopedBindingAwareGraph(env.player(), shared, recipeId, false)
                    .hasUnfrozenInputs(), "不能用缺少无法投影输入的旧节点发布假可行计划");
        }
    }

    @Test
    void blockedRootKeepsItsExplanationInPreviewButCannotExecuteOrSupplyDependencies() {
        var env = RsiTestKit.mockEnv();
        var recipe = mock(Recipe.class);
        var rootId = id("blocked_root");
        var dependencyId = id("blocked_dependency");
        String type = "test_blocked_preview_root";
        var root = new RecipeNode(rootId, matOf(Items.DIAMOND), 1,
                List.of(ing(1, matOf(Items.IRON_INGOT))), type, rootId);
        var dependency = new RecipeNode(dependencyId, matOf(Items.IRON_INGOT), 1,
                List.of(ing(1, matOf(Items.COAL))), type, dependencyId);
        CraftPrerequisiteChecks.SERVER.registerPreview((binding, steps) ->
                CraftPrerequisiteChecks.Preview.of(List.of(Component.literal("等级不足")), true), false, type);
        try (var recipes = mockStatic(CraftRecipeResolver.class);
             var bindings = mockStatic(CraftMachineBindingSupport.class);
             var policy = mockStatic(CraftExecutionPolicy.class)) {
            recipes.when(() -> CraftRecipeResolver.resolve(env.level(), rootId)).thenReturn(recipe);
            recipes.when(() -> CraftRecipeResolver.resolve(env.level(), dependencyId)).thenReturn(recipe);
            var preview = CraftPlanningGraphSupport.bindingAwareGraph(
                    env.player(), graph(root, dependency), rootId, true);
            assertTrue(preview.graph().recipesById().containsKey(rootId));
            assertFalse(preview.graph().recipesById().containsKey(dependencyId));
            var execution = CraftPlanningGraphSupport.bindingAwareGraph(
                    env.player(), graph(root, dependency), rootId, false);
            assertTrue(execution.graph().recipesById().isEmpty());
        }
    }

    @Test
    void claimedHandlerTypeOverridesLegacyRecipeClassification() {
        assertEquals(ModType.EXTERNAL_INTEGRATION, CraftPlanningApplicationService.modTypeForCachedExecution(
                ModType.EXTERNAL_INTEGRATION, ModType.byId("vanilla_furnace")));
    }

    @Test
    void missingTypeRefreshReturnsANewImmutableAvailabilityMap() {
        var player = mock(ServerPlayer.class);
        when(player.getInventory()).thenReturn(new Inventory(mock(Player.class)));
        var backend = new StorageBackendId("test");
        var endpoint = refreshEndpoint(player, backend, List.of(
                new StoredItem(StorageItemKey.fromItemStack(backend, new ItemStack(Items.BRICK, 2)), 2L)));
        var immutableAvailable = Map.copyOf(Map.of(new StackKey(Items.STICK, null), 4L));
        try (var mods = mockNoBackpacks()) {
            var refreshed = CraftExecutionRequestService.refreshMissingAvailability(
                    player, endpoint, List.of(Items.BRICK.getDescriptionId()), immutableAvailable);
            assertNotNull(refreshed);
            assertEquals(4L, refreshed.get(new StackKey(Items.STICK, null)));
            assertEquals(2L, refreshed.get(new StackKey(Items.BRICK, null)));
            assertThrows(UnsupportedOperationException.class, () -> refreshed.put(new StackKey(Items.APPLE, null), 1L));
        }
    }

    @Test
    void missingTypeRefreshDoesNotCopyAvailabilityWhenStillMissing() {
        var player = mock(ServerPlayer.class);
        when(player.getInventory()).thenReturn(new Inventory(mock(Player.class)));
        var endpoint = refreshEndpoint(player, new StorageBackendId("test"), List.of());
        Map<StackKey, Long> copyGuard = new AbstractMap<>() {
            @Override public Long get(Object key) { return new StackKey(Items.STICK, null).equals(key) ? 4L : null; }
            @Override public Set<Entry<StackKey, Long>> entrySet() { throw new AssertionError("仍缺料时不应复制整张可用材料表"); }
        };
        try (var mods = mockNoBackpacks()) {
            assertNull(CraftExecutionRequestService.refreshMissingAvailability(
                    player, endpoint, List.of(Items.BRICK.getDescriptionId()), copyGuard));
        }
    }

    @Test
    void preparationAllowsUnresolvedTerminalRootsButRejectsUnresolvedNodeInputs() {
        var nodeId = new NodeId(0);
        var outputId = new OutputPortId(nodeId, 0);
        var planks = MaterialKey.of(new ItemStack(Items.OAK_PLANKS));
        var safeNode = graphNode(nodeId, "planks", List.of(), OutputDeclaration.item(outputId, planks, 4, OutputKind.PRIMARY));
        var missingTerminal = new RootDemand(Ingredient.of(Items.DIAMOND), 1, 1, new ItemStack(Items.DIAMOND), List.of());
        assertTrue(CraftPreparationPlans.isExecutable(new CraftPlanGraph(
                1, List.of(safeNode), List.of(), List.of(missingTerminal), List.of(), List.of(nodeId))));

        var inputId = new InputPortId(nodeId, 0);
        var blockedNode = graphNode(nodeId, "planks", List.of(inputDemand(inputId, Items.STICK, 1)),
                OutputDeclaration.item(outputId, planks, 4, OutputKind.PRIMARY));
        var blocked = new CraftPlanGraph(1, List.of(blockedNode), List.of(),
                List.of(rootDemand(Items.OAK_PLANKS, 4, outputId, planks)),
                List.of(new UnresolvedDemand(inputId, Ingredient.of(Items.STICK), 1, new ItemStack(Items.STICK))),
                List.of(nodeId));
        assertFalse(CraftPreparationPlans.isExecutable(blocked));
    }

    @Test
    void unprojectableMaterialDoesNotBlockIndependentPreparation() {
        var prefix = new RecipeNode(id("plank_prefix"), matOf(Items.OAK_PLANKS), 4,
                List.of(ing(1, matOf(Items.OAK_LOG))));
        var level = mock(Level.class);
        var needs = List.of(new ScaledIngredientSpec(Ingredient.of(Items.IRON_SWORD), 1, InputConsumption.durability(1)),
                new ScaledIngredientSpec(Ingredient.of(Items.OAK_PLANKS), 4, InputConsumption.consumed()));
        var stock = Map.of(new StackKey(Items.OAK_LOG, null), 1L);
        try (var projector = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS)) {
            projector.when(() -> ImmutableRecipeGraphProjector.capture(level)).thenReturn(graph(prefix));
            var plan = FrozenMaterialPlanning.plan(needs, stock, level, null, 10_000, Map.of(), Map.of(),
                    PlanningPreferences.empty(), RegisteredMaterialSources.StockSnapshot.EMPTY, id("blade"), null);
            assertEquals(1, plan.graph().rootDemands().get(0).unresolvedQuantity());
            var shipping = CraftPreparationPlans.pruneBlocked(plan.graph());
            assertNotNull(shipping);
            assertEquals(List.of(prefix.recipeId()), shipping.nodes().stream().map(CraftNode::recipeId).toList());
            assertThrows(FrozenMaterialPlanning.UnsupportedInput.class, () -> FrozenMaterialPlanning.plan(
                    needs, stock, level, null, 10_000, Map.of(), Map.of(), PlanningPreferences.empty(),
                    RegisteredMaterialSources.StockSnapshot.EMPTY));
        }
    }

    @Test
    void partialPreparationKeepsFrozenToolVariantWhenAnotherMaterialIsMissing() {
        var prefix = new RecipeNode(id("frozen_tool_planks"), matOf(Items.OAK_PLANKS), 4,
                List.of(ing(1, matOf(Items.OAK_LOG))));
        var level = mock(Level.class);
        var tool = new ItemStack(Items.IRON_SWORD);
        tool.setDamageValue(17);
        var toolKey = StackKey.of(tool, true);
        var needs = List.of(new ScaledIngredientSpec(Ingredient.of(Items.IRON_SWORD), 1, InputConsumption.durability(1)),
                new ScaledIngredientSpec(Ingredient.of(Items.OAK_PLANKS), 4, InputConsumption.consumed()),
                new ScaledIngredientSpec(Ingredient.of(Items.DIAMOND), 1, InputConsumption.consumed()));
        var ports = List.of(new IngredientRef(List.of(ImmutableRecipeGraphProjector.material(tool, true)),
                        1, NbtMatchMode.EXACT),
                ing(4, matOf(Items.OAK_PLANKS)), ing(1, matOf(Items.DIAMOND)));
        var stock = Map.of(toolKey, 1L, new StackKey(Items.IRON_SWORD, null), 1L,
                new StackKey(Items.OAK_LOG, null), 1L);
        try (var projector = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS)) {
            projector.when(() -> ImmutableRecipeGraphProjector.capture(level)).thenReturn(graph(prefix));
            var plan = FrozenMaterialPlanning.plan(needs, stock, level, null, 10_000, Map.of(), Map.of(),
                    PlanningPreferences.empty(), RegisteredMaterialSources.StockSnapshot.EMPTY, id("blade"), ports);
            CraftPlanValidator.validate(plan.graph());
            var reservedTool = plan.graph().rootDemands().get(0);
            assertEquals(0L, reservedTool.unresolvedQuantity());
            assertEquals(MaterialKey.of(tool), reservedTool.allocations().get(0).material());
            assertEquals(1L, plan.graph().rootDemands().get(2).unresolvedQuantity());
            var shipping = CraftPreparationPlans.pruneBlocked(plan.graph());
            assertTrue(CraftPreparationPlans.isExecutable(shipping));
            assertEquals(List.of(prefix.recipeId()), shipping.nodes().stream().map(CraftNode::recipeId).toList());
            assertEquals(Items.OAK_PLANKS, shipping.rootDemands().get(0).displayHint().getItem());
        }
    }

    @Test
    void preparationShipsOnlyProducedMaterialsAndExcludesTheTerminalRecipe() {
        var terminal = id("only_prepare");
        var dependency = id("plank_prefix");
        var wood = matOf(Items.OAK_LOG);
        var plank = matOf(Items.OAK_PLANKS);
        var nugget = matOf(Items.IRON_NUGGET);
        var prefix = new RecipeNode(dependency, plank, 4, List.of(ing(1, wood)));
        var forbidden = new RecipeNode(terminal, nugget, 1, List.of(ing(1, wood)));
        var level = mock(Level.class);
        try (var projector = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS)) {
            projector.when(() -> ImmutableRecipeGraphProjector.capture(level)).thenReturn(graph(prefix, forbidden));
            var plan = FrozenMaterialPlanning.plan(List.of(
                            ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(Items.OAK_PLANKS), 2), 2),
                            ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(Items.IRON_NUGGET), 1), 1),
                            ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(Items.COAL), 1), 1)),
                    Map.of(new StackKey(Items.OAK_LOG, null), 2L, new StackKey(Items.COAL, null), 1L),
                    level, null, 10_000, Map.of(), Map.of(), PlanningPreferences.empty(),
                    RegisteredMaterialSources.StockSnapshot.EMPTY, terminal, null);
            assertEquals(1, plan.graph().rootDemands().get(1).unresolvedQuantity());
            var shipping = CraftPreparationPlans.pruneBlocked(plan.graph());
            assertNotNull(shipping);
            assertEquals(List.of(dependency), shipping.nodes().stream().map(CraftNode::recipeId).toList());
            assertEquals(1, shipping.rootDemands().size());
            assertEquals(4, shipping.rootDemands().get(0).quantity());
            assertTrue(shipping.rootDemands().get(0).allocations().get(0).source() instanceof MaterialSource.ProducerOutput);
            assertEquals(1, shipping.allocations().size());
            assertEquals(Items.OAK_LOG, shipping.allocations().get(0).material().item());
        }
    }

    @Test
    void preparationPrunesBlockedBranchAndKeepsIndependentDependencyChain() {
        NodeId rawId = new NodeId(0), safeId = new NodeId(1), blockedId = new NodeId(2), downstreamId = new NodeId(3);
        OutputPortId rawOut = new OutputPortId(rawId, 0), safeOut = new OutputPortId(safeId, 0),
                blockedOut = new OutputPortId(blockedId, 0), downstreamOut = new OutputPortId(downstreamId, 0);
        MaterialKey planks = MaterialKey.of(new ItemStack(Items.OAK_PLANKS)),
                sticks = MaterialKey.of(new ItemStack(Items.STICK)),
                gold = MaterialKey.of(new ItemStack(Items.GOLD_INGOT)),
                diamond = MaterialKey.of(new ItemStack(Items.DIAMOND));

        var rawNode = graphNode(rawId, "raw", List.of(), OutputDeclaration.item(rawOut, planks, 2, OutputKind.PRIMARY));
        var safeIn = new InputPortId(safeId, 0);
        var safeNode = graphNode(safeId, "safe", List.of(inputDemand(safeIn, Items.OAK_PLANKS, 2)),
                OutputDeclaration.item(safeOut, sticks, 4, OutputKind.PRIMARY));
        InputPortId blockedIn = new InputPortId(blockedId, 0), blockedPreparedIn = new InputPortId(blockedId, 1);
        var blockedNode = graphNode(blockedId, "blocked", List.of(
                        inputDemand(blockedIn, Items.IRON_INGOT, 1), inputDemand(blockedPreparedIn, Items.STICK, 4)),
                OutputDeclaration.item(blockedOut, gold, 1, OutputKind.PRIMARY));
        var downstreamIn = new InputPortId(downstreamId, 0);
        var downstreamNode = graphNode(downstreamId, "downstream", List.of(inputDemand(downstreamIn, Items.GOLD_INGOT, 1)),
                OutputDeclaration.item(downstreamOut, diamond, 1, OutputKind.PRIMARY));

        var g = new CraftPlanGraph(1, List.of(rawNode, safeNode, blockedNode, downstreamNode),
                List.of(alloc(0, safeIn, rawOut, planks, 2), alloc(1, blockedPreparedIn, safeOut, sticks, 4),
                        alloc(2, downstreamIn, blockedOut, gold, 1)),
                List.of(rootDemand(Items.DIAMOND, 1, downstreamOut, diamond)),
                List.of(new UnresolvedDemand(blockedIn, Ingredient.of(Items.IRON_INGOT), 1, new ItemStack(Items.IRON_INGOT))),
                List.of(rawId, safeId, blockedId, downstreamId));
        CraftPlanValidator.validate(g);

        var pruned = CraftPreparationPlans.pruneBlocked(g);
        assertEquals(List.of(rawId, safeId), pruned.topologicalOrder());
        assertEquals(2, pruned.nodes().size());
        assertEquals(1, pruned.allocations().size());
        assertTrue(pruned.unresolvedDemands().isEmpty());
        assertEquals(1, pruned.rootDemands().size());
        assertEquals(sticks, pruned.rootDemands().get(0).allocations().get(0).material());
        assertEquals(4, pruned.rootDemands().get(0).quantity());
        CraftPlanValidator.validate(pruned);
    }

    @Test
    void preparationReturnsNoGraphWhenEveryNodeIsBlocked() {
        var nodeId = new NodeId(0);
        var inputId = new InputPortId(nodeId, 0);
        var outputId = new OutputPortId(nodeId, 0);
        var planks = MaterialKey.of(new ItemStack(Items.OAK_PLANKS));
        var node = graphNode(nodeId, "blocked_only", List.of(inputDemand(inputId, Items.STICK, 1)),
                OutputDeclaration.item(outputId, planks, 1, OutputKind.PRIMARY));
        var g = new CraftPlanGraph(1, List.of(node), List.of(),
                List.of(rootDemand(Items.OAK_PLANKS, 1, outputId, planks)),
                List.of(new UnresolvedDemand(inputId, Ingredient.of(Items.STICK), 1, new ItemStack(Items.STICK))),
                List.of(nodeId));
        assertNull(CraftPreparationPlans.pruneBlocked(g));
    }

    @Test
    void materialLocksRoundTripWithDefensiveCounts() {
        var selected = new ItemStack(Items.OAK_PLANKS, 64);
        var packet = new GenericCraftPacket(id("planks"), true).withMaterialLocks(Map.of("test:planks#abc", selected));
        var decoded = roundTrip(packet);
        assertEquals(Items.OAK_PLANKS, decoded.materialLocks().get("test:planks#abc").getItem());
        assertEquals(1, decoded.materialLocks().get("test:planks#abc").getCount());
        selected.setCount(1);
        assertEquals(1, packet.materialLocks().get("test:planks#abc").getCount());
    }

    @Test
    void planningPreferencesRoundTripSeparatelyFromSessionOverrides() {
        var choice = tagged(Items.OAK_LOG, "variant", "preferred");
        var preferences = new PlanningPreferences(
                Map.of("minecraft:oak_planks", RecipeChoice.NoRecipe.INSTANCE),
                Map.of("minecraft:oak_planks#slot", choice), Set.of(id("minecraft:stick")));
        var packet = new GenericCraftPacket(id("preferences"), true,
                Map.of("minecraft:oak_planks", "minecraft:oak_planks"), null, null, 1, false, null, null)
                .withPlanningPreferences(preferences);
        var decoded = roundTrip(packet);
        assertEquals(preferences.recipeChoices(), decoded.planningPreferences().recipeChoices());
        assertEquals(preferences.excludedRecipes(), decoded.planningPreferences().excludedRecipes());
        assertTrue(ItemStack.isSameItemSameTags(
                preferences.ingredientChoices().get("minecraft:oak_planks#slot"),
                decoded.planningPreferences().ingredientChoices().get("minecraft:oak_planks#slot")));
        assertEquals("minecraft:oak_planks", decoded.forcedRecipes().get("minecraft:oak_planks"));
    }

    @Test
    void materialLockCountIsBounded() {
        var locks = new HashMap<String, ItemStack>();
        for (int i = 0; i <= 128; i++) locks.put("test:r#" + i, new ItemStack(Items.OAK_PLANKS));
        var packet = new GenericCraftPacket(id("planks"), true);
        assertThrows(IllegalArgumentException.class, () -> packet.withMaterialLocks(locks));
    }

    @Test
    void taglessRecipeDeclarationIgnoresJeiDisplayNbt() {
        var recipe = shapeless("display_nbt", new ItemStack(Items.BOOK), Ingredient.of(Items.PAPER));
        var clicked = tagged(Items.BOOK, "jei_display", "client-only");
        var selected = CraftTerminalSteps.selectTerminalGraphOutput(recipe, recipe.getResultItem(RegistryAccess.EMPTY), clicked);
        assertFalse(selected.hasTag());
        assertEquals(Items.BOOK, selected.getItem());
    }

    @Test
    void taggedRecipeDeclarationKeepsConcreteClickedVariant() {
        var declared = tagged(Items.ENCHANTED_BOOK, "level", 1);
        var recipe = shapeless("variant", declared, Ingredient.of(Items.BOOK));
        var clicked = tagged(Items.ENCHANTED_BOOK, "level", 2);
        var selected = CraftTerminalSteps.selectTerminalGraphOutput(recipe, recipe.getResultItem(RegistryAccess.EMPTY), clicked);
        assertEquals(2, selected.getTag().getInt("level"));
    }

    @Test
    void runtimeDependentOutputDropsRecipeAndClickedNbt() {
        var declared = tagged(Items.BOOK, "Damage", 0);
        var recipe = shapeless("runtime_nbt", declared, Ingredient.of(Items.PAPER));
        var clicked = declared.copy();
        clicked.getOrCreateTag().putInt("display_only", 1);
        ModRecipeHandler handler = new ModRecipeHandler() {
            @Override public ModType modType() { return ModType.GENERIC; }
            @Override public boolean canHandle(Recipe<?> ignored) { return true; }
            @Override public ItemStack getResultItem(Recipe<?> ignored, RegistryAccess access) { return declared.copy(); }
            @Override public List<IngredientSpec> getIngredients(Recipe<?> ignored) { return List.of(); }
            @Override public boolean hasRuntimeDependentPrimaryNbt(Recipe<?> ignored) { return true; }
        };
        var selected = CraftTerminalSteps.selectTerminalGraphOutput(recipe, declared, clicked, handler);
        assertEquals(Items.BOOK, selected.getItem());
        assertFalse(selected.hasTag());
    }

    @Test
    void infeasiblePurePlanningRetriesTypedPlannerForCraftableLowerLevel() {
        var smithingOutput = mat("smithing_output");
        var missing = fuzzyIng(1, smithingOutput);
        var incomplete = new Result(Feasibility.INFEASIBLE, List.of(), List.of(missing), Map.of(), Status.UNRESOLVABLE, 3, 2, 0);
        assertFalse(CraftPlanDecisionRules.isBindingBlockedShortage(incomplete, Set.of()));
        assertTrue(CraftPlanDecisionRules.isBindingBlockedShortage(incomplete, Set.of(smithingOutput.itemId())));

        var complete = new Result(Feasibility.FEASIBLE, List.of(), List.of(), Map.of(), Status.SUCCESS, 3, 0, 0);
        var bounded = new Result(Feasibility.UNKNOWN, List.of(), List.of(missing), Map.of(), Status.SEARCH_LIMIT, 3, 0, 0);
        assertFalse(CraftPlanDecisionRules.isBindingBlockedShortage(complete, Set.of()));
        assertFalse(CraftPlanDecisionRules.isBindingBlockedShortage(bounded, Set.of()));
    }

    @Test
    void typedMachineRouteRequiresEveryMissingDemandToBeBlocked() {
        var blockedOutput = mat("bound_machine_output");
        var mixed = new Result(Feasibility.INFEASIBLE, List.of(),
                List.of(fuzzyIng(1, blockedOutput), fuzzyIng(7, mcMat("prismarine_shard"))),
                Map.of(), Status.UNRESOLVABLE, 8, 2, 0);
        assertTrue(CraftPlanDecisionRules.missingTouchesBlockedOutput(mixed.missing(), Set.of(blockedOutput.itemId())));
        assertFalse(CraftPlanDecisionRules.allMissingRequireBlockedOutput(mixed.missing(), Set.of(blockedOutput.itemId())));
        assertFalse(CraftPlanDecisionRules.isBindingBlockedShortage(mixed, Set.of(blockedOutput.itemId())));

        var firstOutput = mat("first_machine_output", "{tier:1}");
        var secondOutput = mat("second_machine_output", "{tier:2}");
        var blocked = new Result(Feasibility.INFEASIBLE, List.of(),
                List.of(ing(1, firstOutput), ing(1, secondOutput)), Map.of(), Status.UNRESOLVABLE, 8, 2, 0);
        var blockedIds = Set.of(firstOutput.itemId(), secondOutput.itemId());
        assertTrue(CraftPlanDecisionRules.allMissingRequireBlockedOutput(blocked.missing(), blockedIds));
        assertTrue(CraftPlanDecisionRules.isBindingBlockedShortage(blocked, blockedIds));
    }

    @Test
    void feasiblePurePlanCanBeUsedWithoutMainThreadReplanning() {
        assertTrue(CraftPlanDecisionRules.canUsePrecomputedPlan(new Result(true, List.of(), List.of(), Map.of())));
    }

    @Test
    void boundedPureSearchStillOpensKnownMissingMaterialTree() {
        var pickaxe = mcMat("diamond_pickaxe");
        var timedOut = new Result(Feasibility.UNKNOWN, List.of(), List.of(), Map.of(), Status.TIME_LIMIT, 10, 0, 0);
        assertTrue(CraftPlanDecisionRules.canOpenBoundedMissingPlan(timedOut,
                new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.MISSING_MATERIALS, 2, pickaxe, false)));
        assertFalse(CraftPlanDecisionRules.canOpenBoundedMissingPlan(timedOut,
                new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.NODE_LIMIT, 2, pickaxe, false)));
    }

    @Test
    void timedOutPartialTraceOpensPreviewWhenDemandTreeWasComplete() {
        var diagnostic = ing(3, mat("missing_material"));
        var partialStep = new PlannedStep(id("partial_step"), 1);
        var completeTree = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.COMPLETE, 4, null, false);
        var timedOut = new Result(Feasibility.UNKNOWN, List.of(partialStep), List.of(diagnostic), Map.of(), Status.TIME_LIMIT, 10, 2, 0);
        assertTrue(CraftPlanDecisionRules.canOpenBoundedMissingPlan(timedOut, completeTree));
    }

    @Test
    void timedOutPreviewRequiresBothPartialStepsAndMissingMaterials() {
        var diagnostic = ing(3, mat("missing_material"));
        var partialStep = new PlannedStep(id("partial_step"), 1);
        var completeTree = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.COMPLETE, 4, null, false);
        var noSteps = new Result(Feasibility.UNKNOWN, List.of(), List.of(diagnostic), Map.of(), Status.TIME_LIMIT, 10, 2, 0);
        var noMissing = new Result(Feasibility.UNKNOWN, List.of(partialStep), List.of(), Map.of(), Status.TIME_LIMIT, 10, 2, 0);
        assertFalse(CraftPlanDecisionRules.canOpenBoundedMissingPlan(noSteps, completeTree));
        assertFalse(CraftPlanDecisionRules.canOpenBoundedMissingPlan(noMissing, completeTree));
    }

    @Test
    void typedResolverUsesPlanningLifetimeNotPerTickExecutionSlice() {
        assertEquals(2_000, CraftExecutionRequestService.preparationBudgetMs(2_000));
        assertEquals(1, CraftExecutionRequestService.preparationBudgetMs(0));
    }

    @Test
    void boundedPureFailuresReportComplexityInsteadOfTimeLimit() {
        for (var status : List.of(Status.TIME_LIMIT, Status.SEARCH_LIMIT, Status.STEP_LIMIT)) {
            var result = new Result(Feasibility.UNKNOWN, List.of(), List.of(), Map.of(), status, 10, 0, 0);
            assertEquals("rsi.plan.failure.complexity_limit", CraftPlanDecisionRules.purePlanningFailureKey(result, Map.of()));
        }
        var diagnostic = ing(7, mat("diagnostic_only"));
        assertEquals("rsi.plan.failure.planning_timeout", CraftPlanDecisionRules.boundedPreviewFailureKey(
                new Result(Feasibility.UNKNOWN, List.of(), List.of(diagnostic), Map.of(), Status.TIME_LIMIT, 1, 0, 0)));
        assertEquals("rsi.plan.failure.complexity_limit", CraftPlanDecisionRules.boundedPreviewFailureKey(
                new Result(Feasibility.UNKNOWN, List.of(), List.of(diagnostic), Map.of(), Status.SEARCH_LIMIT, 10, 2, 0)));
    }

    @Test
    void detectsSelfAmplifyingCraftingRecipe() {
        var duplicate = shapeless("duplicate", new ItemStack(Items.PAPER, 2), Ingredient.of(Items.PAPER), Ingredient.of(Items.STONE));
        assertTrue(CraftExecutionPolicy.isSelfAmplifyingRecipe(duplicate, RegistryAccess.EMPTY));
        assertFalse(CraftExecutionPolicy.canUseDirectCraftingReservation(duplicate, RegistryAccess.EMPTY));
    }

    @Test
    void ordinaryCraftingRecipeIsNotSelfAmplifying() {
        var ordinary = shapeless("ordinary", new ItemStack(Items.PAPER), Ingredient.of(Items.SUGAR_CANE));
        assertFalse(CraftExecutionPolicy.isSelfAmplifyingRecipe(ordinary, RegistryAccess.EMPTY));
        assertTrue(CraftExecutionPolicy.canUseDirectCraftingReservation(ordinary, RegistryAccess.EMPTY));
    }

    @Test
    void runtimeVirtualRecipesDoNotUsePhysicalMachineSlotPlanning() {
        var market = new MarketRecipeWrapper(UUID.randomUUID(), new ItemStack(Items.DIAMOND), new ItemStack(Items.EMERALD));
        assertFalse(CraftExecutionPolicy.usesPhysicalMachineInputSlots(market));
    }

    @Test
    void virtualTerminalStillUsesTypedDependencyExecution() {
        var virtual = BatchDelegateRegistry.registerVirtual("test_recursive_virtual_terminal", new String[0], GenericBatchDelegate::new);
        var recipe = shapeless("virtual_terminal", new ItemStack(Items.DIAMOND), Ingredient.of(Items.EMERALD));
        assertTrue(CraftExecutionPolicy.requiresTypedTerminalExecution(recipe, virtual));
        assertFalse(CraftExecutionPolicy.requiresTypedTerminalExecution(recipe, ModType.GENERIC));
    }

    @Test
    void marketRepeatAvailabilityUsesArithmeticInsteadOfExpandedIngredients() {
        var market = new MarketRecipeWrapper(UUID.randomUUID(), new ItemStack(Items.TOTEM_OF_UNDYING), new ItemStack(Items.EMERALD, 32));
        var available = Map.of(new StackKey(Items.EMERALD, null), 2048);
        var exact = CraftMarketPlanService.tradeAvailability(market, available, 64);
        var shortage = CraftMarketPlanService.tradeAvailability(market, available, 65);
        assertEquals(2048, exact.required());
        assertEquals(2048, exact.available());
        assertTrue(exact.feasible());
        assertEquals(2080, shortage.required());
        assertFalse(shortage.feasible());
    }

    @Test
    void previewAndExecutionCacheKeysShareTheTerminalTypeAndVariant() {
        var player = UUID.randomUUID();
        var recipe = id("crafttweaker:typed_recipe");
        var forced = Map.of("minecraft:iron", "minecraft:iron_ingot");
        var variant = tagged(Items.ENCHANTED_BOOK, "level", 2);
        assertNotEquals(CraftPlanCacheKeys.key(player, recipe, forced, 4, variant, ModType.GENERIC),
                CraftPlanCacheKeys.key(player, recipe, forced, 4, null, ModType.GENERIC));
        assertNotEquals(CraftPlanCacheKeys.key(player, recipe, forced, 4, variant, ModType.GENERIC),
                CraftPlanCacheKeys.key(player, recipe, forced, 4, variant, ModType.FARMINGFORBLOCKHEADS_MARKET));
    }

    @Test
    void asyncResultMustRemainBoundToItsOriginalRequest() {
        var playerId = UUID.randomUUID();
        var recipeId = id("recipe");
        var overrides = Map.of(id("minecraft:diamond"), id("diamond_recipe"));
        var snapshot = new PlanningSnapshot(playerId, 7, 3, recipeId, Map.of(), overrides,
                new ImmutableRecipeGraph(Map.of()), "network", "binding", false);
        assertTrue(CraftPlanDecisionRules.matchesAsyncRequest(snapshot, playerId, recipeId, 7, overrides));
        assertFalse(CraftPlanDecisionRules.matchesAsyncRequest(snapshot, playerId, recipeId, 8, overrides));
        assertFalse(CraftPlanDecisionRules.matchesAsyncRequest(snapshot, playerId, recipeId, 7, Map.of()));
    }

    @Test
    void synchronousTerminalStepUsesRequestedExecutionCount() {
        assertEquals(6, CraftTerminalSteps.genericTerminalStep(id("minecraft:iron_ingot"), 6).executions());
    }

    @Test
    void pureCraftingOperationCountSaturates() {
        assertEquals(Integer.MAX_VALUE, CraftTerminalSteps.totalExecutions(
                List.of(genericStep("first", Integer.MAX_VALUE), genericStep("second", 1))));
    }

    @Test
    void missingDirectInputsKeepPureCraftingPreviewOffTheServerThread() {
        assertNull(CraftPlanDecisionRules.unfrozenRequest(false, true, true));
        assertEquals(FrozenPlanAssessment.UNFROZEN_CONTEXT, CraftPlanDecisionRules.unfrozenRequest(true, true, true));
        assertEquals(FrozenPlanAssessment.FORCED_RECIPE_UNPROJECTED, CraftPlanDecisionRules.unfrozenRequest(false, false, true));
        assertEquals(FrozenPlanAssessment.TARGET_NOT_PROJECTED, CraftPlanDecisionRules.unfrozenRequest(false, true, false));
    }

    @Test
    void previewAndExecutionShareCoverageAndBudgetDecisions() {
        var material = mat("input");
        var missing = ing(1, material);
        var inspection = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.NODE_LIMIT, 512, material, false);
        for (long generation : List.of(0L, 9L)) {
            var snapshot = emptySnapshot(generation, id("target"), Set.of());
            for (var feasibility : Feasibility.values()) {
                var status = feasibility == Feasibility.UNKNOWN ? Status.TIME_LIMIT
                        : feasibility == Feasibility.FEASIBLE ? Status.SUCCESS : Status.UNRESOLVABLE;
                var result = new Result(feasibility, List.of(), List.of(missing), Map.of(), status, 4, 0, 0);
                var expected = switch (feasibility) {
                    case FEASIBLE -> FrozenPlanAssessment.FEASIBLE;
                    case UNKNOWN -> FrozenPlanAssessment.BUDGET_EXHAUSTED;
                    case INFEASIBLE -> FrozenPlanAssessment.PROVEN_INFEASIBLE;
                };
                assertEquals(expected, CraftPlanDecisionRules.assessFrozenPlan(snapshot, true, inspection, result));
            }
        }
    }

    @Test
    void provenPearlShortageIsNotMaskedByAnUnrelatedAmethystRecipeGap() {
        var pearl = mat("crabbersdelight:pearl");
        var amethyst = mcMat("amethyst_shard");
        var snapshot = emptySnapshot(1L, id("divine_pearl"), Set.of());
        var inspection = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, 7, amethyst, false);
        assertEquals(FrozenPlanAssessment.PROVEN_INFEASIBLE, CraftPlanDecisionRules.assessFrozenPlan(
                snapshot, true, inspection, new Result(false, List.of(), List.of(ing(1, pearl)), Map.of())));
        assertEquals(FrozenPlanAssessment.PROVEN_INFEASIBLE, CraftPlanDecisionRules.assessFrozenPlan(
                snapshot, true, inspection, new Result(false, List.of(), List.of(ing(1, pearl), ing(1, amethyst)), Map.of())));
    }

    @Test
    void quotedShortagesAndSearchLimitsPreserveTheirDiagnostics() {
        var missing = ing(6, mcMat("iron_ingot"));
        var quote = DeepPlanningFixture.paidOffer(id("source"), Items.IRON_INGOT, 4);
        var inspection = new PureDemandTreeInspector.Result(
                PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, 7, mat("unrelated_gap"), true);
        for (long generation : List.of(0L, 9L)) {
            var snapshot = emptySnapshot(generation, id("quoted_target"), Set.of()).withExtensionStock(quote, true);
            assertEquals(FrozenPlanAssessment.PROVEN_INFEASIBLE, CraftPlanDecisionRules.assessFrozenPlan(
                    snapshot, true, inspection, new Result(false, List.of(), List.of(missing), Map.of())));
            assertEquals(FrozenPlanAssessment.BUDGET_EXHAUSTED, CraftPlanDecisionRules.assessFrozenPlan(
                    snapshot, true, inspection, new Result(Feasibility.UNKNOWN, List.of(), List.of(), Map.of(), Status.SEARCH_LIMIT, 7, 0, 0)));
        }
    }

    @Test
    void frozenLockAndWholeBatchSlotBothConstrainSearchAndRecordedAllocation() {
        var recipeId = id("locked_slot");
        var oak = mcMat("oak_planks");
        var birch = mcMat("birch_planks");
        var output = mcMat("stick");
        var choices = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
        var lock = Map.of(MaterialLocks.key(recipeId, choices), new ItemStack(Items.OAK_PLANKS));
        var demand = ing(4, oak, birch).withSlotBinding(MachineSlotBinding.WHOLE_BATCH);
        var shared = graph(new RecipeNode(recipeId, output, 1, List.of(demand)));
        var env = RsiTestKit.mockEnv();
        var recipe = mock(Recipe.class);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var recipes = mockStatic(CraftRecipeResolver.class);
             var recursiveInputs = mockStatic(CraftIngredientPlanMath.class, CALLS_REAL_METHODS)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(env.server());
            recipes.when(() -> CraftRecipeResolver.resolve(env.level(), recipeId)).thenReturn(recipe);
            recursiveInputs.when(() -> CraftIngredientPlanMath.extractSingleOperationRecursiveIngredientSpecs(recipe))
                    .thenReturn(List.of(new IngredientSpec(choices, 4)));
            var frozen = LockedRecipeProjection.freeze(env.player(), shared, recipeId, false, lock);
            var locked = frozen.recipesById().get(recipeId).inputs().get(0);
            assertEquals(MachineSlotBinding.WHOLE_BATCH, locked.slotBinding());
            assertEquals(List.of(oak), locked.alternatives());
            assertEquals(List.of(oak, birch), shared.recipesById().get(recipeId).inputs().get(0).alternatives());
            assertFalse(PureRecipePlanner.resolve(frozen, Map.of(oak, 2L, birch, 4L), List.of(locked), 10).feasible());
            var planned = PureRecipePlanner.resolve(frozen, Map.of(oak, 4L, birch, 4L), List.of(locked), 10);
            assertTrue(planned.feasible());
            assertEquals(Map.of(oak, 4L), planned.materialFlow().events().stream()
                    .filter(PureRecipePlanner.MaterialUse.class::isInstance)
                    .map(PureRecipePlanner.MaterialUse.class::cast).findFirst().orElseThrow().materials());
        }
    }

    @Test
    void supplementalCoordinatorFreezesLocksForcedRecipesAndProtectedStockBeforeQueuedPlanning() throws Exception {
        var producerId = id("supplement_producer");
        var targetId = id("supplement_consumer");
        var oak = new ItemStack(Items.OAK_PLANKS);
        var birch = new ItemStack(Items.BIRCH_PLANKS);
        var log = new ItemStack(Items.OAK_LOG);
        var choices = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
        var output = matOf(Items.OAK_PLANKS);
        var shared = graph(new RecipeNode(producerId, output, 4, List.of(ing(1, matOf(Items.OAK_LOG)))));
        var env = RsiTestKit.mockEnv();
        var serverTasks = env.withCallbackQueue();
        var taskId = UUID.randomUUID();
        var revision = CraftPlanningRevision.current();
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var projection = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS);
             var materials = mockStatic(MaterialSources.class);
             var recipes = mockStatic(CraftRecipeResolver.class);
             var bindings = mockStatic(PlanningStateValidator.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(env.server());
            bindings.when(() -> PlanningStateValidator.bindingFingerprint(env.player(), Level.OVERWORLD, BlockPos.ZERO))
                    .thenReturn("test-binding");
            // 保持绑定指纹隔离，但新增样板代次复核必须调用真实逻辑，不能被静态替身默认 false 截断。
            bindings.when(() -> PlanningStateValidator.patternStateCurrent(eq(env.player()), any(PlanningSnapshot.class), isNull()))
                    .thenCallRealMethod();
            projection.when(() -> ImmutableRecipeGraphProjector.capture(env.level())).thenReturn(shared);
            materials.when(() -> MaterialSources.readAllAvailable(env.player(), null, true))
                    .thenReturn(new MaterialSources.AvailabilityLoad(
                            Map.of(StackKey.of(birch, true), 4L, StackKey.of(log, true), 1L), true));
            for (var excluded : List.of(Set.<ResourceLocation>of(), Set.of(producerId))) {
                var key = StackKey.of(oak, true);
                var request = new SupplementalPlanningPort.Request(taskId, new NodeId(0), 1, revision,
                        targetId, null, Level.OVERWORLD.location(), BlockPos.ZERO,
                        Map.of(MaterialLocks.key(targetId, choices), key), Map.of(output.resourceId(), producerId), excluded,
                        List.of(new SupplementalPlanningPort.MissingPort(new IngredientSpec(choices, 4), MachineSlotBinding.WHOLE_BATCH)),
                        Map.of(), Map.of(key, 4L), Map.of(key, 4L), PlanningPreferences.empty().materialSources());
                var result = new AtomicReference<SupplementalPlanningPort.Result>();
                var cancel = SupplementalPlanningCoordinator.INSTANCE.request(env.player(), request, result::set);
                try {
                    runPlanningUntil(env.player(), serverTasks, () -> result.get() != null);
                    if (excluded.isEmpty()) {
                        assertEquals(SupplementalPlanningPort.Status.READY, result.get().status());
                        var patch = result.get().graph();
                        assertEquals(List.of(producerId), patch.nodes().stream().map(CraftNode::recipeId).toList());
                        var root = patch.rootDemands().get(0);
                        assertEquals(MachineSlotBinding.WHOLE_BATCH, root.slotBinding());
                        assertEquals(4L, root.quantity());
                        assertTrue(root.allocations().stream().allMatch(a -> a.material().item() == Items.OAK_PLANKS
                                && a.source() instanceof MaterialSource.ProducerOutput));
                    } else {
                        assertEquals(SupplementalPlanningPort.Status.MISSING, result.get().status());
                        assertNull(result.get().graph());
                    }
                } finally {
                    cancel.run();
                }
            }
        } finally {
            CraftPlanningRuntime.removePlayer(env.playerId());
        }
    }

    @Test
    void projectedCatalystUsesPureRouteButDoesNotBypassLocksOrForcedRecipes() {
        var snapshot = emptySnapshot(0L, id("target"), Set.of());
        var inspection = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.COMPLETE, 1, null, true);
        var ok = new Result(true, List.of(), List.of(), Map.of());
        assertEquals(FrozenPlanAssessment.FEASIBLE, CraftPlanDecisionRules.assessFrozenPlan(snapshot, true, inspection, ok));
        assertEquals(FrozenPlanAssessment.FORCED_RECIPE_UNPROJECTED, CraftPlanDecisionRules.assessFrozenPlan(snapshot, false, inspection, ok));
        assertEquals(FrozenPlanAssessment.BUDGET_EXHAUSTED, CraftPlanDecisionRules.assessFrozenPlan(snapshot, true, inspection,
                new Result(Feasibility.UNKNOWN, List.of(), List.of(), Map.of(), Status.SEARCH_LIMIT, 7, 0, 0)));
        assertEquals(FrozenPlanAssessment.PROVEN_INFEASIBLE, CraftPlanDecisionRules.assessFrozenPlan(snapshot, true, inspection,
                new Result(false, List.of(), List.of(), Map.of())));
        assertEquals(FrozenPlanAssessment.SEARCH_UNAVAILABLE, CraftPlanDecisionRules.assessFrozenPlan(snapshot, true, inspection, null));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sharedBufferPreviewQueuesDependenciesAndPreservesBatchSize(boolean stocked) throws Exception {
        // 用原版材料模拟咒灰的两个输入，第一个输入必须整批使用同一变体。
        var recipe = shapeless("hex_ash", new ItemStack(Items.GRAY_DYE),
                Ingredient.of(Items.GUNPOWDER), Ingredient.of(Items.AMETHYST_SHARD));
        var upstream = shapeless("powder", new ItemStack(Items.GUNPOWDER), Ingredient.of(Items.COAL));
        var handler = mock(ModRecipeHandler.class, CALLS_REAL_METHODS);
        when(handler.modType()).thenReturn(ModType.GENERIC);
        when(handler.machineSlotBindings(recipe)).thenReturn(Map.of(0, MachineSlotBinding.SHARED_BUFFER));
        var response = new AtomicReference<PlanResponse>();
        var snapshot = new AtomicReference<PlanningSnapshot>();
        try (var ctx = new PreviewContext("slot_preview")) {
            var player = ctx.env.player();
            ctx.registerRecipes(List.of(recipe, upstream), List.of());
            ctx.env.inventory().setItem(0, new ItemStack(Items.GUNPOWDER, stocked ? 3 : 2));
            ctx.env.inventory().setItem(1, new ItemStack(Items.AMETHYST_SHARD, 3));
            ctx.env.inventory().setItem(2, new ItemStack(Items.GRAY_DYE, 64));
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(false);
            RecipeIndex.warmUpBlocking(ctx.env.level());
            try (var claims = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
                claims.when(() -> ModRecipeHandlers.claimFor(recipe))
                        .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
                requestPlan(player, recipe.getId(), 3, 1, CraftPlanningRuntime.planRequests().begin(ctx.env.playerId()),
                        false, capturingSink(response, snapshot), Map.of());
                assertTrue(CraftPlanningRuntime.typedPreviewRequests().size() > 0, "槽位目标必须使用分片预览");
                runPlanningUntil(player, ctx.callbacks, () -> response.get() != null);
                var graph = snapshot.get().recipeGraph();
                var inputs = graph.recipesById().get(recipe.getId()).inputs();
                assertEquals(MachineSlotBinding.SHARED_BUFFER, inputs.get(0).slotBinding());
                assertEquals(1L, inputs.get(0).count());
                assertEquals(3, response.get().repeatCount());
                assertEquals(stocked ? PlanOutcome.READY : PlanOutcome.MISSING_INPUTS, response.get().outcome());
                assertEquals(!stocked, graph.recipesById().containsKey(upstream.getId()));
            }
        }
    }

    private enum EstimateScenario { CANCEL, BINDING_CHANGED, COMPLETE }

    @ParameterizedTest
    @EnumSource(EstimateScenario.class)
    void largePreviewRechecksContextBeforeResumingAndReusesCachedResponse(EstimateScenario scenario)
            throws Exception {
        try (var ctx = new PreviewContext("large_preview")) {
            var player = ctx.env.player();
            var playerId = ctx.env.playerId();
            // 依赖图超过 64 个节点，实际经过分片估算和服务端恢复队列。
            List<ShapelessRecipe> recipes = new ArrayList<>();
            Item input = Items.STICK;
            for (var output : BuiltInRegistries.ITEM.stream()
                    .filter(item -> item != Items.AIR && item != Items.STICK).limit(66).toList()) {
                recipes.add(shapeless("estimate_" + recipes.size(), new ItemStack(output), Ingredient.of(input)));
                input = output;
            }
            var recipeId = recipes.get(recipes.size() - 1).getId();
            ctx.registerRecipes(recipes, List.of());
            ctx.env.inventory().setItem(0, new ItemStack(Items.STICK));
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(false);
            RecipeIndex.warmUpBlocking(ctx.env.level());
            var sink = mock(CraftPlanResultDispatcher.Sink.class);
            var requests = CraftPlanningRuntime.planRequests();
            long generation = requests.begin(playerId, 1L);
            var queue = CraftPlanningRuntime.typedPreviewRequests();
            requestPlan(player, recipeId, 1, 1, generation, false, sink, Map.of());
            // 先完成绑定采集，后台规划回到服务端后应排入并行估算。
            for (int i = 0; i < 100 && queue.size() > 0; i++) {
                queue.run(1, System.nanoTime(), -1L, r -> requests.isCurrent(r.playerId(), r.generation()));
            }
            var planned = ctx.callbacks.poll(8, TimeUnit.SECONDS);
            assertNotNull(planned);
            planned.run();
            verifyNoInteractions(sink);
            assertEquals(1, queue.run(1, System.nanoTime(), -1L, r -> requests.isCurrent(r.playerId(), r.generation())));
            assertEquals(1, queue.size(), "估算完成后应单独排队恢复");
            verifyNoInteractions(sink);
            if (scenario == EstimateScenario.CANCEL) {
                assertTrue(CraftPreviewLifecycle.closePreview(playerId, generation, true));
                assertEquals(0, queue.size());
                verifyNoInteractions(sink);
            } else if (scenario == EstimateScenario.BINDING_CHANGED) {
                var favorites = MachineFavoritesSavedData.get(player.server);
                when(favorites.priorityFingerprint(playerId)).thenReturn(1);
                queue.run(1, System.nanoTime(), -1L, r -> requests.isCurrent(r.playerId(), r.generation()));
                verify(sink).error(PlanOutcome.RUNTIME_UNAVAILABLE,
                        IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN));
                verifyNoMoreInteractions(sink);
            } else {
                runPlanningUntil(player, ctx.callbacks, () -> !mockingDetails(sink).getInvocations().isEmpty());
                var response = ArgumentCaptor.forClass(PlanResponse.class);
                verify(sink).success(response.capture(), any(PlanningSnapshot.class));
                verifyNoMoreInteractions(sink);
                var plan = response.getValue();
                assertEquals(PlanOutcome.READY, plan.outcome());
                assertTrue(plan.graph().nodes().size() > 64);
                var cached = mock(CraftPlanResultDispatcher.Sink.class);
                requestPlan(player, recipeId, 1, 2, requests.begin(playerId, 2L), false, cached, Map.of());
                verify(cached).success(same(plan), any(PlanningSnapshot.class));
                verifyNoMoreInteractions(cached);
            }
            if (scenario != EstimateScenario.COMPLETE) {
                assertNull(CraftPlanningRuntime.planCache().peekLatestForExecution(playerId));
            }
            assertEquals(0, queue.size());
            assertTrue(ctx.callbacks.isEmpty());
        }
    }

    @Test
    void virtualRecipePreviewRequiresItsCatalystButNoMachineBinding() throws Exception {
        var recipeId = id("virtual_soaking");
        var virtualType = BatchDelegateRegistry.registerVirtual("testutil_virtual_soaking", new String[0], HandlerVirtualExchangeBatchDelegate::new);
        var recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(recipeId);
        var handler = mock(ModRecipeHandler.class, CALLS_REAL_METHODS);
        when(handler.modType()).thenReturn(virtualType);
        when(handler.preferHandlerIngredients()).thenReturn(true);
        when(handler.getIngredients(recipe)).thenReturn(List.of(new IngredientSpec(Ingredient.of(Items.RAW_IRON), 1)));
        doReturn(false).when(handler).supportsBackgroundPlanning(recipe);
        try (var ctx = new PreviewContext("virtual_test");
             var claims = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
            ctx.registerRecipes(List.of(), List.<Recipe<?>>of(recipe));
            ctx.env.inventory().setItem(0, new ItemStack(Items.RAW_IRON));
            claims.when(() -> ModRecipeHandlers.claimFor(recipe)).thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
            doReturn(new ItemStack(Items.IRON_INGOT)).when(handler).getResultItem(recipe, RegistryAccess.EMPTY);
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(false);
            RecipeIndex.warmUpBlocking(ctx.env.level());

            var readySink = mock(CraftPlanResultDispatcher.Sink.class);
            doReturn(true).when(handler).isAvailableForPlanning(recipe, ctx.env.player());
            long generation = CraftPlanningRuntime.planRequests().begin(ctx.env.playerId());
            requestPlan(ctx.env.player(), recipeId, 1, 1, generation, true, readySink, Map.of());
            verify(readySink, never()).error(any(PlanOutcome.class), any(IntegrationDiagnostic.class));
            var queue = CraftPlanningRuntime.typedPreviewRequests();
            for (int tick = 0; tick < 10 && queue.size() > 0; tick++) {
                queue.run(1, System.nanoTime(), -1L, r -> r.playerId().equals(ctx.env.playerId()) && r.generation() == generation);
            }
            assertEquals(0, queue.size());
            var callback = ctx.callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(callback, "virtual preview should reach response finalization");
            callback.run();

            var response = ArgumentCaptor.forClass(PlanResponse.class);
            verify(readySink).success(response.capture(), any(PlanningSnapshot.class));
            assertEquals(PlanOutcome.READY, response.getValue().outcome());
            assertTrue(response.getValue().canConfirmExecution());

            var missingCatalystSink = mock(CraftPlanResultDispatcher.Sink.class);
            doReturn(false).when(handler).isAvailableForPlanning(recipe, ctx.env.player());
            requestPlan(ctx.env.player(), recipeId, 1, 2, CraftPlanningRuntime.planRequests().begin(ctx.env.playerId()),
                    true, missingCatalystSink, Map.of());
            verify(missingCatalystSink).error(PlanOutcome.RUNTIME_UNAVAILABLE,
                    IntegrationDiagnostic.error(IntegrationDiagnosticCode.PREREQUISITE_UNAVAILABLE));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void previewsCraftingWithOneReusableCatalystAndNoNetwork(boolean externalSupply) throws Exception {
        var alchemical = fuelRecipe("alchemical_coal", Items.COAL, Items.CHARCOAL);
        var mobius = fuelRecipe("mobius_fuel", Items.CHARCOAL, Items.BLAZE_POWDER);
        var aeternalis = fuelRecipe("aeternalis_fuel", Items.BLAZE_POWDER, Items.BLAZE_ROD);
        var recipes = List.of(alchemical, mobius, aeternalis);
        var quoteLossGeneration = new AtomicLong(-1);
        var sink = mock(CraftPlanResultDispatcher.Sink.class);
        var sourceId = id("emc");
        var stock = new AtomicReference<>(externalSupply ? DeepPlanningFixture.paidOffer(sourceId, Items.BLAZE_POWDER, 3)
                : RegisteredMaterialSources.StockSnapshot.EMPTY);
        var selection = PlanningPreferences.empty().materialSources();
        try (var ctx = new PreviewContext("inventory_test");
             var sources = mockStatic(RegisteredMaterialSources.class, CALLS_REAL_METHODS);
             var materials = mockStatic(MaterialSources.class, CALLS_REAL_METHODS);
             var ingredientSpecs = mockStatic(RecipeIngredients.class, CALLS_REAL_METHODS)) {
            var player = ctx.env.player();
            var playerId = ctx.env.playerId();
            var inventory = ctx.env.inventory();
            ctx.registerRecipes(recipes, List.of());
            inventory.setItem(0, new ItemStack(Items.COAL, 64));
            inventory.setItem(1, new ItemStack(Items.NETHER_STAR));
            if (externalSupply) inventory.setItem(2, new ItemStack(Items.BLAZE_POWDER));
            long generation = CraftPlanningRuntime.planRequests().begin(playerId);

            sources.when(() -> RegisteredMaterialSources.hasEnabled(selection)).thenReturn(true);
            sources.when(() -> RegisteredMaterialSources.capture(eq(player), isNull(), eq(selection),
                    anySet(), any(RSICraftingMaterialSources.Phase.class), any(RSICraftingMaterialSources.Plan.class),
                    isNull())).thenAnswer(c -> {
                Set<?> itemTypes = c.getArgument(3);
                RSICraftingMaterialSources.Plan p = c.getArgument(5);
                if (!itemTypes.isEmpty() && p.equals(new RSICraftingMaterialSources.Plan(aeternalis.getId(), quoteLossGeneration.get()))) {
                    stock.set(RegisteredMaterialSources.StockSnapshot.EMPTY);
                }
                return stock.get();
            });
            for (var r : recipes) {
                var specs = r.getIngredients().stream()
                        .map(i -> new IngredientSpec(i, 1, i.test(new ItemStack(Items.NETHER_STAR)) ? DemandRole.CATALYST : DemandRole.CONSUMED))
                        .toList();
                ingredientSpecs.when(() -> RecipeIngredients.extractCraftingIngredientSpecs(r)).thenReturn(specs);
                ingredientSpecs.when(() -> RecipeIngredients.extractIngredientSpecs(r)).thenReturn(specs);
            }
            RecipeIndex.warmUpBlocking(ctx.env.level());
            assertTrue(RecipeIndex.reusableCatalystRecipeIds(ctx.env.level()).contains(aeternalis.getId()));

            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(true);
            assertEquals(IntegrationDiagnosticCode.NETWORK_UNAVAILABLE,
                    CraftPlanStorageService.resolvePlanContext(player, null, null, ModType.GENERIC, null).failure());
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(false);

            requestPlan(player, aeternalis.getId(), 1, 1, generation, false, sink, Map.of());
            runPlanningUntil(player, ctx.callbacks, () -> !mockingDetails(sink).getInvocations().isEmpty());
            var response = ArgumentCaptor.forClass(PlanResponse.class);
            var snapshot = ArgumentCaptor.forClass(PlanningSnapshot.class);
            verify(sink).success(response.capture(), snapshot.capture());
            verifyNoMoreInteractions(sink);
            var plan = response.getValue();
            assertEquals(PlanOutcome.READY, plan.outcome());
            assertNull(plan.storageReference());
            assertEquals(1L, plan.materials().entrySet().stream()
                    .filter(e -> e.getKey().item() == Items.NETHER_STAR).mapToLong(e -> e.getValue().needed()).sum());
            CraftPlanningRuntime.planCache().retainForRequest(playerId, 1, snapshot.getValue());
            var repeated = mock(CraftPlanResultDispatcher.Sink.class);
            requestPlan(player, aeternalis.getId(), 1, 2, CraftPlanningRuntime.planRequests().begin(playerId), true, repeated, Map.of());
            verify(repeated).success(same(plan), any(PlanningSnapshot.class));
            materials.verify(() -> MaterialSources.readAllAvailable(player, null, false), times(externalSupply ? 1 : 2));
            sources.verify(() -> RegisteredMaterialSources.capture(player, null, selection, Set.of(),
                    RSICraftingMaterialSources.Phase.PLAN, new RSICraftingMaterialSources.Plan(aeternalis.getId(), generation), null));
            assertEquals(externalSupply, snapshot.getValue().extensionPlanning());

            var confirmation = CraftPlanningApplicationService.findValidatedExecutionPlan(player, aeternalis.getId(),
                    Map.of(), 1, plan.targetResult(), ModType.GENERIC, null, null, null, Map.of(), 1);
            assertFalse(confirmation.rejected());
            assertNotNull(confirmation.entry());
            assertNotNull(confirmation.entry().purePlan());
            var executionGraph = CraftTerminalSteps.composeEquivalentTerminalGraph(
                    confirmation.entry().resolvedGraph(), CraftTerminalSteps.genericTerminalStep(aeternalis.getId(), 1),
                    new ItemStack(Items.BLAZE_ROD), ctx.env.level());
            var executions = new HashMap<ResourceLocation, Integer>();
            for (var node : executionGraph.nodes()) {
                executions.merge(node.recipeId(), node.executions(), Integer::sum);
                assertEquals(1, node.inputs().stream().filter(i -> i.role() == DemandRole.CATALYST).mapToLong(InputDemand::quantity).sum());
                if (!node.recipeId().equals(aeternalis.getId())) {
                    assertEquals(1, node.outputs().stream()
                            .filter(o -> o.kind() == OutputKind.CATALYST_RETURN && o.material().item() == Items.NETHER_STAR)
                            .mapToLong(OutputDeclaration::quantity).sum());
                }
            }
            if (externalSupply) {
                assertEquals(Map.of(aeternalis.getId(), 1), executions);
                var allocated = new HashMap<ResourceLocation, Long>();
                plan.graph().visitExtensionAllocations((src, st, cnt) -> {
                    assertEquals(Items.BLAZE_POWDER, st.getItem());
                    allocated.merge(src, cnt, Long::sum);
                });
                assertEquals(Map.of(sourceId, 3L), allocated);
                assertEquals(1, inventory.getItem(2).getCount());
            } else {
                assertEquals(Map.of(alchemical.getId(), 16, mobius.getId(), 4, aeternalis.getId(), 1), executions);
            }
            assertEquals(1, executionGraph.allocations().stream()
                    .filter(a -> a.material().item() == Items.NETHER_STAR && a.source() instanceof MaterialSource.InitialPool)
                    .mapToLong(MaterialAllocation::quantity).sum());
            if (!externalSupply) {
                checkPreviewWithNewQuotes(player, aeternalis.getId(), plan, sourceId, stock, ctx.callbacks);
                inventory.setItem(0, ItemStack.EMPTY);
                inventory.setItem(2, new ItemStack(Items.BLAZE_POWDER, 8));
                MaterialSources.invalidateFor(player);
                stock.set(DeepPlanningFixture.paidOffer(sourceId, Items.BLAZE_POWDER, 32));
                long maxGen = CraftPlanningRuntime.planRequests().begin(playerId);
                checkMaximumWithQuotes(player, aeternalis.getId(), sourceId, ctx.callbacks, maxGen);
                sources.verify(() -> RegisteredMaterialSources.capture(player, null, selection, Set.of(),
                        RSICraftingMaterialSources.Phase.PLAN, new RSICraftingMaterialSources.Plan(aeternalis.getId(), maxGen), null));
                long lossGen = CraftPlanningRuntime.planRequests().begin(playerId);
                quoteLossGeneration.set(lossGen);
                var afterLoss = searchMaximum(player, aeternalis.getId(), 7L, lossGen, ctx.callbacks);
                assertEquals(2, afterLoss.repeatCount(), "the old maximum is no longer feasible; published plan outcome: " + afterLoss.outcome());
                assertTrue(afterLoss.canConfirmExecution());
            }
        }
    }

    @Test
    void quotedPreviewPublishesPureAllocationsAndRejectsRepricedConfirmation() throws Exception {
        var recipeId = id("quoted_preview");
        var source = id("quoted_provider");
        var recipe = shapeless("quoted_preview", new ItemStack(Items.DIAMOND), Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.GOLD_INGOT));
        var quote = new AtomicReference<>(DeepPlanningFixture.sharedOffers(source, 10, 1, Items.IRON_INGOT, Items.GOLD_INGOT));
        var selection = PlanningPreferences.empty().materialSources();
        var response = new AtomicReference<PlanResponse>();
        var snapshot = new AtomicReference<PlanningSnapshot>();
        var sink = capturingSink(response, snapshot);
        try (var ctx = new PreviewContext("quote_test");
             var sources = mockStatic(RegisteredMaterialSources.class, CALLS_REAL_METHODS)) {
            var player = ctx.env.player();
            var playerId = ctx.env.playerId();
            ctx.registerRecipes(List.of(recipe), List.of());
            sources.when(() -> RegisteredMaterialSources.hasEnabled(selection)).thenReturn(true);
            sources.when(() -> RegisteredMaterialSources.capture(eq(player), isNull(), eq(selection),
                    anySet(), any(RSICraftingMaterialSources.Phase.class), any(RSICraftingMaterialSources.Plan.class), isNull()))
                    .thenAnswer(c -> quote.get());
            RecipeIndex.warmUpBlocking(ctx.env.level());
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(false);
            requestPlan(player, recipeId, 2, 1, CraftPlanningRuntime.planRequests().begin(playerId), false, sink, Map.of());
            runPlanningUntil(player, ctx.callbacks, () -> response.get() != null);
            var plan = response.get();
            assertTrue(plan.canConfirmExecution());
            assertTrue(snapshot.get().extensionPlanning());
            assertEquals(Map.of(source, 4L), quotedQuantities(plan));
            CraftPlanningRuntime.planCache().retainForRequest(playerId, 1, snapshot.get());
            CraftPlanningRuntime.planCache().retainForRequest(playerId, 2, snapshot.get());
            var confirmed = CraftPlanningApplicationService.findValidatedExecutionPlan(player, recipeId, Map.of(), 2,
                    plan.targetResult(), ModType.GENERIC, null, null, null, Map.of(), 1);
            assertFalse(confirmed.rejected());
            assertNotNull(confirmed.entry());
            assertNotNull(confirmed.entry().purePlan());
            quote.set(DeepPlanningFixture.sharedOffers(source, 10, 2, Items.IRON_INGOT, Items.GOLD_INGOT));
            var repriced = CraftPlanningApplicationService.findValidatedExecutionPlan(player, recipeId, Map.of(), 2,
                    plan.targetResult(), ModType.GENERIC, null, null, null, Map.of(), 2);
            assertEquals(RegisteredMaterialSources.QUOTE_CHANGED, repriced.rejectionKey());

            for (boolean cancel : List.of(true, false)) {
                long nextGen = CraftPlanningRuntime.planRequests().begin(playerId);
                var discarded = mock(CraftPlanResultDispatcher.Sink.class);
                requestPlan(player, recipeId, 3, 3, nextGen, false, discarded, Map.of());
                var callback = ctx.callbacks.poll(5, TimeUnit.SECONDS);
                assertNotNull(callback);
                if (cancel) CraftPlanningRuntime.planRequests().cancel(playerId, nextGen);
                else CraftPlanningRevision.bump();
                callback.run();
                if (cancel) {
                    var notifyCancellation = ctx.callbacks.poll(5, TimeUnit.SECONDS);
                    if (notifyCancellation != null) notifyCancellation.run();
                }
                verifyNoInteractions(discarded);
                assertEquals(0, CraftPlanningRuntime.typedPreviewRequests().size());
            }
        }
    }

    @Test
    void frozenPlanReportsBindingFailureOnlyWhenAllMissingDemandsRequireBlockedOutputs() {
        var blocked = mat("blocked");
        var raw = mat("raw");
        var snapshot = emptySnapshot(1L, id("target"), Set.of(blocked.itemId()));
        var inspection = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.MISSING_MATERIALS, 2, blocked, false);
        for (var demands : List.of(List.of(ing(1, blocked)), List.of(ing(1, blocked, raw)), List.of(ing(1, blocked), ing(1, raw)))) {
            var decision = CraftPlanDecisionRules.assessFrozenPlan(snapshot, true, inspection,
                    new Result(false, List.of(), demands, Map.of()));
            assertEquals(demands.size() == 1 && demands.get(0).alternatives().size() == 1
                    ? FrozenPlanAssessment.BINDING_BLOCKED_DEPENDENCY : FrozenPlanAssessment.PROVEN_INFEASIBLE, decision);
            assertTrue(decision.previewable());
            if (decision == FrozenPlanAssessment.BINDING_BLOCKED_DEPENDENCY) assertFalse(decision.usable());
        }
    }

    @Test
    void absentBiomancyNeverLoadsItsOptionalRecipeResolver() {
        try (var modList = mockStatic(ModList.class)) {
            var loaded = mock(ModList.class);
            modList.when(ModList::get).thenReturn(loaded);
            when(loaded.isLoaded(ModIds.BIOMANCY)).thenReturn(false);
            var level = mock(ServerLevel.class);
            when(level.getRecipeManager()).thenReturn(mock(RecipeManager.class));
            assertNull(CraftRecipeResolver.resolve(level, id("display_recipe")));
        }
    }

    @Test
    void backgroundSmithingPlanRetainsSmithingTerminalSemantics() {
        if (ModType.findById("smithing") == null) {
            BatchDelegateRegistry.register("smithing", new String[]{
                    "net.minecraft.world.item.crafting.SmithingTransformRecipe",
                    "net.minecraft.world.item.crafting.SmithingTrimRecipe"},
                    new String[]{"smithing_table"}, new String[]{"smithing"}, () -> null);
        }
        var step = CraftTerminalSteps.backgroundPhysicalTerminalStep(id("background_smithing"), ModType.byId("smithing"), true, 4);
        assertEquals(ModType.byId("smithing"), step.modType());
        assertEquals(id("minecraft:smithing"), step.recipeTypeId());
        assertFalse(step.inferMode());
        assertEquals(4, step.executions());
    }

    @ParameterizedTest
    @EnumSource(TerminalMode.class)
    void pureMaterialPrefixPreservesSelectedTerminalQuantityAndSettlement(TerminalMode mode) {
        var recipeId = id("selected_terminal");
        var output = new ItemStack(Items.DIAMOND);
        var recipe = mock(Recipe.class);
        var handler = mock(ModRecipeHandler.class);
        when(handler.terminalMode(recipe)).thenReturn(mode);
        when(handler.hasStructuredOutputContract(recipe)).thenReturn(true);
        when(handler.getDeclaredOutputs(recipe, RegistryAccess.EMPTY)).thenReturn(List.of(
                RecipeOutputSpec.item(MaterialKey.of(output), 1, 0, 1, OutputKind.PRIMARY,
                        OutputProbability.probabilistic(0.25, 16, "test:terminal"), false, null)));
        var env = RsiTestKit.mockEnv();
        doReturn(Optional.of(recipe)).when(env.recipes()).byKey(recipeId);
        var raw = matOf(Items.IRON_INGOT);
        var middle = matOf(Items.GOLD_INGOT);
        var supplied = matOf(Items.EMERALD);
        var g = graph(nodeOf("prefix_one", middle, 1L, ing(1L, raw)), nodeOf("prefix_two", supplied, 1L, ing(1L, middle)));
        var available = Map.of(StackKey.of(new ItemStack(Items.IRON_INGOT), true), 3L);
        var stock = ImmutableRecipeGraphProjector.projectAvailability(available);
        var result = PureRecipePlanner.resolve(g, stock, List.of(ing(3L, supplied)), 100);
        assertTrue(result.feasible());
        assertFalse(PureRecipePlanner.resolve(g, stock, List.of(ing(1L, matOf(Items.DIAMOND))), 100).feasible());
        var prefix = PurePlanGraphAdapter.toInputGraph(result, available,
                List.of(new ScaledIngredientSpec(Ingredient.of(Items.EMERALD), 3L, InputConsumption.consumed())));

        try (var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
            handlers.when(() -> ModRecipeHandlers.claimFor(recipe)).thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
            var step = CraftTerminalSteps.selectedTerminalStep(recipeId, ModType.GENERIC, false, 3, mode, output);
            var execution = CraftTerminalSteps.composeEquivalentTerminalGraph(prefix, step, output, env.level());
            var terminal = execution.nodes().get(execution.nodes().size() - 1);
            assertEquals(3, terminal.executions());
            assertEquals(3, terminal.inputs().get(0).quantity());
            assertEquals(2, execution.nodes().size() - 1);
            if (mode == TerminalMode.SIDE_EFFECT) {
                assertTrue(terminal.outputs().isEmpty());
                assertTrue(execution.rootDemands().isEmpty());
            } else {
                assertEquals(0L, terminal.outputs().get(0).guaranteedMinimum());
                assertEquals(mode == TerminalMode.ACTUAL_OUTPUT, terminal.outputs().get(0).targetProducing());
                assertEquals(3L, execution.rootDemands().get(0).quantity());
            }
        }
    }

    @Test
    void physicalMachineRecipesRequireABindingContext() {
        assertTrue(CraftExecutionPolicy.requiresBoundMachine(ModType.CUSTOM_GUI));
        assertFalse(CraftExecutionPolicy.requiresBoundMachine(ModType.GENERIC));
        assertFalse(CraftExecutionPolicy.requiresBoundMachine(null));

        var smithing = new SmithingTransformRecipe(id("smithing_gate"),
                Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                Ingredient.of(Items.DIAMOND_CHESTPLATE), Ingredient.of(Items.NETHERITE_INGOT),
                new ItemStack(Items.NETHERITE_CHESTPLATE));
        assertTrue(CraftExecutionPolicy.requiresBoundMachine(smithing, ModType.GENERIC));

        var customCrafting = shapeless("slashblade:custom_crafting_gate", new ItemStack(Items.DIAMOND), Ingredient.of(Items.STICK));
        assertFalse(CraftExecutionPolicy.requiresBoundMachine(customCrafting, ModType.CUSTOM_GUI));
    }

    @Test
    void pureCraftingStepRetainsSameOutputMachineRecipeAsAlternative() {
        var crafting = shapeless("goety:magic_emerald_craft", new ItemStack(Items.EMERALD), Ingredient.of(Items.LAPIS_LAZULI));
        var infuser = shapeless("goety:magic_emerald", new ItemStack(Items.EMERALD), Ingredient.of(Items.REDSTONE));
        var craftingType = id("minecraft:crafting");
        var step = new ResolutionStep(crafting.getId(), ModType.GENERIC, craftingType, List.of(), List.of(), false, 1, null, null);
        var index = Map.of(Items.EMERALD, List.of(
                new RecipeCatalogEntry(crafting, ModType.GENERIC, craftingType),
                new RecipeCatalogEntry(infuser, ModType.CUSTOM_GUI, craftingType)));
        var enriched = CraftDisplayMaterials.attachIndexedAlternatives(List.of(step), index, RegistryAccess.EMPTY);
        assertEquals(List.of(infuser.getId()), enriched.get(0).alternativeIds());
        assertEquals(List.of(ModType.CUSTOM_GUI.id()), enriched.get(0).alternativeModTypes());
    }

    @Test
    void terminalInputGraphCoversWholeBatchWithoutScalingCatalysts() {
        var scaled = CraftIngredientPlanMath.scaleIngredientSpecs(List.of(
                new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1, DemandRole.CONSUMED),
                new IngredientSpec(Ingredient.of(Items.BUCKET), 1, DemandRole.CATALYST)), 6);
        assertEquals(6, scaled.get(0).count());
        assertEquals(DemandRole.CONSUMED, scaled.get(0).role());
        assertEquals(1, scaled.get(1).count());
        assertEquals(DemandRole.CATALYST, scaled.get(1).role());
    }

    @Test
    void selfAmplifyingTerminalScalesCostsButKeepsOneSeed() {
        var scaled = CraftIngredientPlanMath.scaleTerminalIngredientSpecs(List.of(
                        new IngredientSpec(Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 1),
                        new IngredientSpec(Ingredient.of(Items.DIAMOND), 7),
                        new IngredientSpec(Ingredient.of(Items.NETHERRACK), 1)),
                new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 2), 6);
        assertEquals(1, scaled.get(0).count());
        assertEquals(42, scaled.get(1).count());
        assertEquals(6, scaled.get(2).count());
    }

    @Test
    void selfAmplifyingTerminalCannotBypassTheSeedChainPlanner() {
        var ok = new DirectMaterialAllocator.Result(true, List.of(), -1, 0);
        var template = new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 2);
        var templateSpecs = CraftIngredientPlanMath.scaleTerminalIngredientSpecs(List.of(
                new IngredientSpec(Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 1),
                new IngredientSpec(Ingredient.of(Items.DIAMOND), 7),
                new IngredientSpec(Ingredient.of(Items.NETHERRACK), 1)), template, 1024);
        assertFalse(CraftIngredientPlanMath.useDirectTerminalPlan(ok, templateSpecs, template));

        var planks = new ItemStack(Items.OAK_PLANKS, 4);
        var ordinarySpecs = CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                List.of(new IngredientSpec(Ingredient.of(Items.OAK_LOG), 1)), planks, 16);
        assertTrue(CraftIngredientPlanMath.useDirectTerminalPlan(ok, ordinarySpecs, planks));
    }

    @Test
    void directTerminalInputGraphPreservesPreviewAllocationsForExecution() {
        var specs = List.of(ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(Items.DIAMOND), 1), 2));
        var allocation = DirectMaterialAllocator.allocateScaled(specs, Map.of(new StackKey(Items.DIAMOND, null), 2L));
        var g = CraftIngredientPlanMath.directTerminalInputGraph(specs, allocation);
        assertEquals(1, g.rootDemands().size());
        assertEquals(2L, g.rootDemands().get(0).quantity());
        assertEquals(2L, g.rootDemands().get(0).allocations().stream().mapToLong(RootAllocation::quantity).sum());
        assertTrue(g.nodes().isEmpty());
        assertTrue(g.unresolvedDemands().isEmpty());
        assertTrue(CraftTerminalSteps.canComposeEquivalentTerminalGraph(g, List.of(), List.of()));
        assertFalse(CraftTerminalSteps.canComposeEquivalentTerminalGraph(g, List.of(), List.of("minecraft:diamond")));
    }

    @Test
    void directTerminalInputGraphComposesOnlyThePreviewedTerminalNode() {
        var output = new ItemStack(Items.DIAMOND);
        var specs = List.of(ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(Items.COAL), 1), 1));
        var inputGraph = CraftIngredientPlanMath.directTerminalInputGraph(specs,
                DirectMaterialAllocator.allocateScaled(specs, Map.of(new StackKey(Items.COAL, null), 1L)));
        var terminal = genericStep("direct_terminal", 1);
        var complete = TerminalGraphComposer.compose(inputGraph, terminal, List.of(
                TerminalGraphComposer.TerminalOutput.item(MaterialKey.of(output), output.getCount(),
                        OutputKind.PRIMARY, OutputProbability.guaranteed(), false)));
        assertEquals(1, complete.nodes().size());
        assertEquals(terminal.recipeId(), complete.nodes().get(0).recipeId());
        assertEquals(List.of(terminal.recipeId()), complete.nodes().stream().map(CraftNode::recipeId).toList());
    }

    @Test
    void shapedDisplayKeepsCatalystRoleAlignedAcrossEmptySlots() {
        var displayed = List.of(Ingredient.EMPTY, Ingredient.of(Items.DIAMOND), Ingredient.of(Items.IRON_INGOT));
        var specs = List.of(IngredientSpec.EMPTY,
                new IngredientSpec(Ingredient.of(Items.DIAMOND), 1, DemandRole.CATALYST),
                new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1, DemandRole.CONSUMED));
        assertEquals(List.of(DemandRole.CONSUMED, DemandRole.CATALYST, DemandRole.CONSUMED),
                CraftIngredientPlanMath.alignInputRoles(displayed, specs));
    }

    @Test
    void bulkIngredientConsumptionScalesWithVariantsNotRepeatCount() {
        var available = new HashMap<>(Map.of(Items.DIAMOND, 1024L));
        assertEquals(Map.of(Items.DIAMOND, 1024L),
                CraftIngredientPlanMath.consumeIngredientCountInPlace(Ingredient.of(Items.DIAMOND), 1024, available));
        assertEquals(0, available.get(Items.DIAMOND));
    }

    @Test
    void anyNbtShortageRemainsARealMaterialShortage() {
        assertFalse(CraftPlanDecisionRules.hasPureNbtMismatch(
                List.of(fuzzyIng(1, mcMat("diamond_sword"))),
                Map.of(new StackKey(Items.DIAMOND_SWORD, "{Damage:7}"), 1)));
    }

    @Test
    void exactNbtShortageIsReportedOnlyWhenSameItemStockIsSufficient() {
        var demand = ing(2, mat("minecraft:diamond_sword", "{Damage:0}"));
        assertTrue(CraftPlanDecisionRules.hasPureNbtMismatch(List.of(demand), Map.of(new StackKey(Items.DIAMOND_SWORD, "{Damage:7}"), 2)));
        assertFalse(CraftPlanDecisionRules.hasPureNbtMismatch(List.of(demand), Map.of(new StackKey(Items.DIAMOND_SWORD, "{Damage:7}"), 1)));
    }

    @Test
    void unboundMachineRecipesAreRemovedWithoutHidingUsableAlternatives() {
        var output = mcMat("diamond");
        var input = ing(1, mcMat("coal"));
        var unbound = new RecipeNode(id("unbound"), output, 1, List.of(input), "test_machine", id("machine"));
        var crafting = nodeOf("crafting", output, 1, input);

        var withAlternative = CraftPlanningApplicationService.filterRecipeGraph(
                graph(unbound, crafting), n -> !"test_machine".equals(n.modTypeId()));
        assertEquals(List.of(crafting), withAlternative.graph().recipesByOutput().get(output));
        assertTrue(withAlternative.blockedOutputIds().isEmpty());

        var onlyUnbound = CraftPlanningApplicationService.filterRecipeGraph(graph(unbound), n -> false);
        assertFalse(onlyUnbound.graph().recipesByOutput().containsKey(output));
        assertEquals(Set.of(output.itemId()), onlyUnbound.blockedOutputIds());
        assertTrue(CraftPlanDecisionRules.missingTouchesBlockedOutput(List.of(ing(1, output)), onlyUnbound.blockedOutputIds()));
    }

    @Test
    void runtimeUnavailableRecipesAreRemovedWithoutBeingReportedAsUnboundMachines() {
        var output = mcMat("diamond");
        var unavailableVirtual = new RecipeNode(id("virtual"), output, 1, List.of(ing(1, mcMat("coal"))), "test_virtual", id("virtual"));
        var filtered = CraftPlanningApplicationService.filterRecipeGraph(graph(unavailableVirtual), n -> false, n -> false);
        assertFalse(filtered.graph().recipesByOutput().containsKey(output));
        assertTrue(filtered.blockedOutputIds().isEmpty());
    }

    @Test
    void combinedRecipeFilterEvaluatesMachineStateOnlyAfterRuntimeState() {
        var output = mcMat("diamond");
        var input = ing(1, mcMat("coal"));
        var runtimeRejected = nodeOf("runtime_rejected", output, 1, input);
        var usable = nodeOf("usable", output, 1, input);
        var runtimeChecks = new AtomicInteger();
        var machineChecks = new AtomicInteger();
        var filtered = CraftPlanningApplicationService.filterRecipeGraph(graph(runtimeRejected, usable),
                n -> { runtimeChecks.incrementAndGet(); return n != runtimeRejected; },
                n -> { machineChecks.incrementAndGet(); return true; });
        assertEquals(2, runtimeChecks.get());
        assertEquals(1, machineChecks.get());
        assertEquals(List.of(usable), filtered.graph().recipesByOutput().get(output));
        assertTrue(filtered.blockedOutputIds().isEmpty());
    }

    @Test
    void boundedPlannerLogSummaryDoesNotSerializeNbtAlternatives() {
        var item = id("minecraft:iron_chestplate");
        var alternatives = new ArrayList<MaterialRef>();
        for (int i = 0; i < 100; i++) alternatives.add(new MaterialRef(item, "{display:{Name:\"variant-" + i + "\"}}"));
        var summary = CraftPlanDecisionRules.summarizePureDemands(List.of(new IngredientRef(alternatives, 7, NbtMatchMode.ANY)));
        assertTrue(summary.contains("minecraft:iron_chestplate"));
        assertTrue(summary.contains("count=7"));
        assertTrue(summary.contains("alternatives=100"));
        assertFalse(summary.contains("variant-"));
        assertTrue(summary.length() < 256);
    }

    @Test
    void invalidOutputDestinationOrdinalsDefaultToRs() {
        assertEquals(OutputDestination.RS_NETWORK, OutputDestination.byOrdinal(-1));
        assertEquals(OutputDestination.RS_NETWORK, OutputDestination.byOrdinal(99));
    }

    @Test
    void packetRoundTripPreservesPlayerInventoryDestination() {
        var original = new GenericCraftPacket(id("player_output"), false, Map.of(), null, null, 1, false, null,
                new ItemStack(Items.DIAMOND), 42L, OutputDestination.PLAYER_INVENTORY);
        assertEquals(OutputDestination.PLAYER_INVENTORY, roundTrip(original).outputDestination());
    }

    @Test
    void lockedPreviewConfirmationAndDirectExecutionUseTheSameVariant() throws Exception {
        var recipeId = id("locked_crafting");
        var input = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
        var output = new ItemStack(Items.STICK);
        var recipe = shapeless("locked_crafting", output, input);
        var producer = shapeless("locked_planks", new ItemStack(Items.OAK_PLANKS), Ingredient.of(Items.OAK_LOG));
        var locks = Map.of(MaterialLocks.key(recipeId, input), new ItemStack(Items.OAK_PLANKS));
        var preview = new AtomicReference<PlanResponse>();
        var snapshot = new AtomicReference<PlanningSnapshot>();
        var launched = new AtomicReference<CraftPlanGraph>();
        var sink = capturingSink(preview, snapshot);
        try (var ctx = new PreviewContext("locked_crafting");
             var legacyRoute = mockStatic(CraftExecutionRequestService.class);
             var execution = mockStatic(CraftExecutionService.class)) {
            var player = ctx.env.player();
            var playerId = ctx.env.playerId();
            var inventory = ctx.env.inventory();
            ctx.registerRecipes(List.of(recipe, producer), List.of());
            inventory.setItem(0, new ItemStack(Items.OAK_LOG));
            inventory.setItem(1, new ItemStack(Items.BIRCH_PLANKS, 8));
            stubLaunch(execution, player, recipeId, output, locks, launched);
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(false);
            RecipeIndex.warmUpBlocking(ctx.env.level());
            long requestId = 35L;
            var cache = spy(CraftPlanningRuntime.planCache());
            try (var runtime = mockStatic(CraftPlanningRuntime.class, CALLS_REAL_METHODS)) {
                runtime.when(CraftPlanningRuntime::planCache).thenReturn(cache);
                requestPlan(player, recipeId, 1, requestId, CraftPlanningRuntime.planRequests().begin(playerId), false, sink, locks);
                runPlanningUntil(player, ctx.callbacks, () -> preview.get() != null);
                verify(cache, never()).findForReplan(any());
            }
            assertTrue(preview.get().canConfirmExecution());
            CraftPlanningRuntime.planCache().retainForRequest(playerId, requestId, snapshot.get());
            var confirmed = CraftPlanningApplicationService.findValidatedExecutionPlan(player, recipeId, Map.of(), 1,
                    preview.get().targetResult(), ModType.GENERIC, null, null, null, locks, requestId);
            assertFalse(confirmed.rejected());
            assertNotNull(confirmed.entry().purePlan());
            assertEquals(List.of(Items.OAK_LOG), confirmed.entry().resolvedGraph().allocations().stream().map(a -> a.material().item()).toList());
            assertEquals(List.of(matOf(Items.OAK_PLANKS)),
                    confirmed.entry().snapshot().recipeGraph().recipesById().get(recipeId).inputs().get(0).alternatives());

            assertTrue(queueDirect(player, recipe, recipeId, output, locks));
            runPlanningUntil(player, ctx.callbacks, () -> launched.get() != null);
            assertEquals(List.of(Items.OAK_LOG, Items.OAK_PLANKS),
                    launched.get().allocations().stream().map(a -> a.material().item()).toList());

            inventory.setItem(0, ItemStack.EMPTY);
            launched.set(null);
            assertTrue(queueDirect(player, recipe, recipeId, output, locks));
            var missing = ctx.callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(missing);
            missing.run();
            assertNull(launched.get());

            inventory.setItem(0, new ItemStack(Items.OAK_LOG));
            stubLaunch(execution, player, recipeId, output, Map.of(), launched);
            assertTrue(queueDirect(player, recipe, recipeId, output, Map.of()));
            runPlanningUntil(player, ctx.callbacks, () -> launched.get() != null);
            assertEquals(List.of(Items.BIRCH_PLANKS), launched.get().allocations().stream().map(a -> a.material().item()).toList());
            legacyRoute.verifyNoInteractions();
        }
    }

    // ── Local Builders & Fixtures ──

    private static MaterialRef matOf(Item item) { return ImmutableRecipeGraphProjector.material(new ItemStack(item), true); }

    private static RecipeNode nodeOf(String recipeId, MaterialRef out, long count, IngredientRef... inputs) {
        return new RecipeNode(id(recipeId), out, count, List.of(inputs));
    }

    private static ShapelessRecipe shapeless(String recipeId, ItemStack output, Ingredient... inputs) {
        return new ShapelessRecipe(id(recipeId), "", CraftingBookCategory.MISC, output, NonNullList.of(Ingredient.EMPTY, inputs));
    }

    private static ItemStack tagged(Item item, String key, String value) {
        var s = new ItemStack(item);
        s.getOrCreateTag().putString(key, value);
        return s;
    }

    private static ItemStack tagged(Item item, String key, int value) {
        var s = new ItemStack(item);
        s.getOrCreateTag().putInt(key, value);
        return s;
    }

    private static GenericCraftPacket roundTrip(GenericCraftPacket packet) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            packet.encode(buf);
            return GenericCraftPacket.decode(buf);
        } finally {
            buf.release();
        }
    }

    private static CraftStorageEndpoint refreshEndpoint(ServerPlayer player, StorageBackendId backend, List<StoredItem> items) {
        var session = mock(StorageSession.class);
        when(session.countDerivedContainer(any(), any())).thenReturn(0L);
        var endpoint = mock(CraftStorageEndpoint.class);
        when(endpoint.session()).thenReturn(session);
        when(endpoint.snapshot(eq(player), anySet())).thenReturn(StorageSnapshotResult.success(new StorageSnapshot(backend, items)));
        return endpoint;
    }

    private static MockedStatic<ModList> mockNoBackpacks() {
        var modList = mock(ModList.class);
        when(modList.isLoaded("sophisticatedbackpacks")).thenReturn(false);
        var mods = mockStatic(ModList.class);
        mods.when(ModList::get).thenReturn(modList);
        return mods;
    }

    private static CraftNode graphNode(NodeId id, String path, List<InputDemand> inputs, OutputDeclaration output) {
        return new CraftNode(id, id(path), ModType.GENERIC.id(), null, 1, List.of(), List.of(), false, null, null, inputs, List.of(output));
    }

    private static InputDemand inputDemand(InputPortId port, Item item, long qty) {
        return new InputDemand(port, Ingredient.of(item), qty, DemandRole.CONSUMED, new ItemStack(item));
    }

    private static MaterialAllocation alloc(int id, InputPortId in, OutputPortId out, MaterialKey mat, long qty) {
        return new MaterialAllocation(new AllocationId(id), in, new MaterialSource.ProducerOutput(out), mat, qty);
    }

    private static RootDemand rootDemand(Item item, long qty, OutputPortId out, MaterialKey mat) {
        return new RootDemand(Ingredient.of(item), qty, 0, new ItemStack(item),
                List.of(new RootAllocation(new MaterialSource.ProducerOutput(out), mat, qty)));
    }

    private static ResolutionStep genericStep(String path, int executions) {
        return new ResolutionStep(id(path), ModType.GENERIC, id("minecraft:crafting"), List.of(), List.of(), false, executions);
    }

    private static PlanningSnapshot emptySnapshot(long generation, ResourceLocation target, Set<ResourceLocation> blocked) {
        return new PlanningSnapshot(UUID.randomUUID(), generation, 7L, target, Map.of(), Map.of(),
                new ImmutableRecipeGraph(Map.of()), "network", "binding", blocked, false);
    }

    private static CraftPlanResultDispatcher.Sink capturingSink(AtomicReference<PlanResponse> resp, AtomicReference<PlanningSnapshot> snap) {
        var sink = mock(CraftPlanResultDispatcher.Sink.class);
        doAnswer(c -> {
            resp.set(c.getArgument(0));
            if (snap != null) snap.set(c.getArgument(1));
            return null;
        }).when(sink).success(any(PlanResponse.class), any(PlanningSnapshot.class));
        return sink;
    }

    private static void requestPlan(ServerPlayer player, ResourceLocation recipeId, int count, long requestId,
            long generation, boolean allowCache, CraftPlanResultDispatcher.Sink sink, Map<String, ItemStack> locks) {
        CraftPlanningApplicationService.tryBuildPlan(player, recipeId, Map.of(), null, null, count, null, null,
                requestId, generation, null, null, allowCache, false, sink, null, locks, null, PlanningPreferences.empty());
    }

    private static boolean queueDirect(ServerPlayer player, CraftingRecipe recipe, ResourceLocation recipeId,
            ItemStack output, Map<String, ItemStack> locks) {
        return CraftPureExecutionPlanner.queue(player, recipe, recipeId, Map.of(), null, null, 1, false, null,
                output, OutputDestination.PLAYER_INVENTORY, MachineSelectionMode.AUTO, null, null, locks, PlanningPreferences.empty());
    }

    private static void stubLaunch(MockedStatic<CraftExecutionService> execution, ServerPlayer player,
            ResourceLocation recipeId, ItemStack output, Map<String, ItemStack> locks, AtomicReference<CraftPlanGraph> launched) {
        execution.when(() -> CraftExecutionService.launchGraph(eq(player), isNull(), any(CraftPlanGraph.class),
                eq(recipeId), isNull(), eq(output), eq(OutputDestination.PLAYER_INVENTORY), eq(MachineSelectionMode.AUTO),
                isNull(), isNull(), eq(Map.of()), eq(locks), eq(0L), any())).thenAnswer(c -> {
            launched.set(c.getArgument(2));
            return null;
        });
    }

    private static PlanResponse searchMaximum(ServerPlayer player, ResourceLocation recipeId, long requestId,
            long generation, LinkedBlockingQueue<Runnable> serverTasks) throws InterruptedException {
        var selection = PlanningPreferences.empty().materialSources();
        var maximum = new AtomicReference<PlanResponse>();
        try (var publisher = mockStatic(PlanResponsePublisher.class)) {
            publisher.when(() -> PlanResponsePublisher.send(eq(player), any(PlanResponse.class),
                    eq(requestId), eq(generation), eq(selection))).thenAnswer(c -> { maximum.set(c.getArgument(1)); return null; });
            CraftMaxCraftableSearchService.start(player, new CraftMaxCraftableSearchService.Request(recipeId, Map.of(),
                    null, null, null, null, requestId, null, Map.of(), PlanningPreferences.empty(), false), generation);
            runPlanningUntil(player, serverTasks, () -> maximum.get() != null);
        }
        return maximum.get();
    }

    private static void checkPreviewWithNewQuotes(ServerPlayer player, ResourceLocation recipeId, PlanResponse previous,
            ResourceLocation sourceId, AtomicReference<RegisteredMaterialSources.StockSnapshot> stock,
            LinkedBlockingQueue<Runnable> serverTasks) throws InterruptedException {
        var unrelated = mock(CraftPlanResultDispatcher.Sink.class);
        stock.set(DeepPlanningFixture.paidOffer(sourceId, Items.GOLD_INGOT, 4));
        requestPlan(player, recipeId, 1, 3, CraftPlanningRuntime.planRequests().begin(player.getUUID()), false, unrelated, Map.of());
        verify(unrelated).success(same(previous), any(PlanningSnapshot.class));

        stock.set(DeepPlanningFixture.paidOffer(sourceId, Items.BLAZE_POWDER, 4));
        var updated = new AtomicReference<PlanResponse>();
        requestPlan(player, recipeId, 1, 4, CraftPlanningRuntime.planRequests().begin(player.getUUID()),
                false, capturingSink(updated, null), Map.of());
        runPlanningUntil(player, serverTasks, () -> updated.get() != null);
        assertTrue(updated.get().canConfirmExecution());
        assertEquals(List.of(recipeId), updated.get().steps().stream().map(step -> step.recipeId()).toList());
        assertEquals(Map.of(sourceId, 4L), quotedQuantities(updated.get()));
    }

    private static void checkMaximumWithQuotes(ServerPlayer player, ResourceLocation recipeId, ResourceLocation sourceId,
            LinkedBlockingQueue<Runnable> serverTasks, long generation) throws InterruptedException {
        var maximum = searchMaximum(player, recipeId, 5L, generation, serverTasks);
        assertTrue(maximum.canConfirmExecution());
        assertEquals(10, maximum.repeatCount());
        assertEquals(Map.of(sourceId, 32L), quotedQuantities(maximum));

        var manual = new AtomicReference<PlanResponse>();
        requestPlan(player, recipeId, 10, 6, CraftPlanningRuntime.planRequests().begin(player.getUUID()),
                false, capturingSink(manual, null), Map.of());
        runPlanningUntil(player, serverTasks, () -> manual.get() != null);
        assertTrue(manual.get().canConfirmExecution());
        assertEquals(10, manual.get().repeatCount());
        assertEquals(quotedQuantities(maximum), quotedQuantities(manual.get()));
    }

    private static Map<ResourceLocation, Long> quotedQuantities(PlanResponse plan) {
        var allocated = new HashMap<ResourceLocation, Long>();
        plan.graph().visitExtensionAllocations((source, stack, count) -> allocated.merge(source, count, Long::sum));
        return allocated;
    }

    private static void runPlanningUntil(ServerPlayer player, LinkedBlockingQueue<Runnable> serverTasks,
            BooleanSupplier completed) throws InterruptedException {
        var queue = CraftPlanningRuntime.typedPreviewRequests();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!completed.getAsBoolean() && System.nanoTime() < deadline) {
            queue.run(1, System.nanoTime(), -1, r -> r.playerId().equals(player.getUUID()));
            var callback = serverTasks.poll(queue.size() > 0 ? 0 : 10, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        assertTrue(completed.getAsBoolean(), "planning should publish a completed response");
    }

    private static ShapelessRecipe fuelRecipe(String name, Item input, Item output) {
        Ingredient fuel = Ingredient.of(input);
        return new ShapelessRecipe(id("projecte:" + name), "", CraftingBookCategory.MISC, new ItemStack(output),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.NETHER_STAR), fuel, fuel, fuel, fuel)) {
            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingContainer container) {
                var remaining = NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
                for (int slot = 0; slot < container.getContainerSize(); slot++) {
                    if (container.getItem(slot).is(Items.NETHER_STAR)) {
                        remaining.set(slot, container.getItem(slot).copyWithCount(1));
                    }
                }
                return remaining;
            }
        };
    }

    private static final class PreviewContext implements AutoCloseable {
        final RsiTestKit.MockEnv env;
        final LinkedBlockingQueue<Runnable> callbacks;
        private final boolean previousRequireNetwork;
        private final MockedStatic<ServerLifecycleHooks> lifecycle;
        private final MockedStatic<ModList> mods;
        private final MockedStatic<AltarBindingRegistry> bindings;
        private final MockedStatic<MachineFavoritesSavedData> favorites;

        PreviewContext(String name) {
            this.env = RsiTestKit.mockEnv(name);
            this.callbacks = env.withCallbackQueue();
            this.previousRequireNetwork = RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.get();
            this.lifecycle = mockStatic(ServerLifecycleHooks.class);
            this.mods = mockStatic(ModList.class);
            this.bindings = mockStatic(AltarBindingRegistry.class);
            this.favorites = mockStatic(MachineFavoritesSavedData.class);
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(env.server());
            mods.when(ModList::get).thenReturn(mock(ModList.class));
            favorites.when(() -> MachineFavoritesSavedData.get(env.server()))
                    .thenReturn(mock(MachineFavoritesSavedData.class));
        }

        void registerRecipes(List<? extends Recipe<?>> listed, List<? extends Recipe<?>> byKeyOnly) {
            if (!listed.isEmpty()) doReturn(listed).when(env.recipes()).getRecipes();
            for (var r : listed) { var id = r.getId(); doReturn(Optional.of(r)).when(env.recipes()).byKey(id); }
            for (var r : byKeyOnly) { var id = r.getId(); doReturn(Optional.of(r)).when(env.recipes()).byKey(id); }
        }

        @Override
        public void close() {
            try {
                RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(previousRequireNetwork);
                CraftPlanningRuntime.removePlayer(env.playerId());
                RecipeIndex.invalidate();
            } finally {
                favorites.close();
                bindings.close();
                mods.close();
                lifecycle.close();
            }
        }
    }
}
