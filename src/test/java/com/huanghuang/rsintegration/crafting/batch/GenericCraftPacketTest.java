package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.CraftDisplayMaterials;
import com.huanghuang.rsintegration.crafting.service.CraftExecutionRequestService;
import com.huanghuang.rsintegration.crafting.service.CraftExecutionService;
import com.huanghuang.rsintegration.crafting.service.CraftIngredientPlanMath;
import com.huanghuang.rsintegration.crafting.service.CraftMachineBindingSupport;
import com.huanghuang.rsintegration.crafting.service.CraftMarketPlanService;
import com.huanghuang.rsintegration.crafting.service.CraftMaxCraftableSearchService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanCacheKeys;
import com.huanghuang.rsintegration.crafting.service.CraftPlanDecisionRules;
import com.huanghuang.rsintegration.crafting.service.CraftPlanResultDispatcher;
import com.huanghuang.rsintegration.crafting.service.CraftPlanStorageService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.service.CraftPreparationPlans;
import com.huanghuang.rsintegration.crafting.service.CraftPureExecutionPlanner;
import com.huanghuang.rsintegration.crafting.service.CraftRecipeResolver;
import com.huanghuang.rsintegration.crafting.service.CraftTerminalSteps;
import com.huanghuang.rsintegration.crafting.service.FrozenMaterialPlanning;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.service.LockedRecipeProjection;
import com.huanghuang.rsintegration.crafting.service.SupplementalPlanningCoordinator;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.mojang.authlib.GameProfile;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.plan.server.PlanResponsePublisher;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.DeepPlanningFixture;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.graph.SupplementalPlanningPort;
import com.huanghuang.rsintegration.crafting.graph.TerminalGraphComposer;
import com.huanghuang.rsintegration.crafting.graph.UnresolvedDemand;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.service.CraftPlanDecisionRules.FrozenPlanAssessment;
import com.huanghuang.rsintegration.crafting.planning.PureDemandTreeInspector;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.crafting.planning.SelfAmplifyingRecipePolicy;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyRSModule;
import com.huanghuang.rsintegration.mods.farmingforblockheads.MarketRecipeWrapper;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ModIds;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.server.ServerLifecycleHooks;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.AbstractMap;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertNull;

class GenericCraftPacketTest extends BootstrapTest {

    @Test
    void recursiveRecipeResolverRejectsAlkahestryButKeepsOrdinaryRecipes() {
        ServerLevel level = mock(ServerLevel.class);
        RecipeManager manager = mock(RecipeManager.class);
        when(level.getRecipeManager()).thenReturn(manager);
        Recipe<?> excluded = mock(Recipe.class);
        ResourceLocation excludedId = new ResourceLocation("reliquary", "alkahestry/crafting/netherrack");
        when(excluded.getId()).thenReturn(excludedId);
        when(manager.byKey(excludedId)).thenAnswer(call -> Optional.of(excluded));
        Recipe<?> ordinary = mock(Recipe.class);
        ResourceLocation ordinaryId = new ResourceLocation("reliquary", "alkahestry_tome");
        when(ordinary.getId()).thenReturn(ordinaryId);
        when(manager.byKey(ordinaryId)).thenAnswer(call -> Optional.of(ordinary));

        assertNull(CraftRecipeResolver.resolve(level, excludedId));
        assertEquals(ordinary, CraftRecipeResolver.resolve(level, ordinaryId));
        // 仅 RSI 递归入口过滤，原版配方管理器仍可用于正常手动合成。
        assertEquals(excluded, manager.byKey(excludedId).orElseThrow());
    }

    @Test
    void directRecursiveTerminalPlanCountsAsASelectedPlanner() {
        assertTrue(CraftPlanningApplicationService.hasSelectedCraftingPlanner(false, true, false));
        assertFalse(CraftPlanningApplicationService.hasSelectedCraftingPlanner(false, false, false));
    }

    @Test
    void scopedAlchemyGraphIncludesWorldSpecificReusableAspectsWithoutChangingTheSharedIndex() {
        MinecraftServer server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        ServerPlayer player = mock(ServerPlayer.class);
        ServerLevel level = mock(ServerLevel.class);
        when(player.serverLevel()).thenReturn(level);
        Recipe<?> recipe = mock(Recipe.class);
        ResourceLocation recipeId = new ResourceLocation("embers", "alchemy/adhesive");
        IngredientSpec input = new IngredientSpec(Ingredient.of(Items.CLAY_BALL), 1);
        IngredientSpec catalyst = new IngredientSpec(
                Ingredient.of(Items.GOLD_INGOT), 1, DemandRole.CATALYST);
        ImmutableRecipeGraph.MaterialRef output = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("minecraft", "slime_ball"), "");
        ImmutableRecipeGraph.RecipeNode node = new ImmutableRecipeGraph.RecipeNode(
                recipeId, output, 1, List.of(new ImmutableRecipeGraph.IngredientRef(
                List.of(new ImmutableRecipeGraph.MaterialRef(
                        new ResourceLocation("minecraft", "clay_ball"), "")), 1)),
                ModIds.ID_EMBERS_ALCHEMY, new ResourceLocation("embers", "alchemy"));
        var gold = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("minecraft", "gold_ingot"), "");
        var iron = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("minecraft", "iron_ingot"), "");
        var clay = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("minecraft", "clay_ball"), "");
        var goldRecipe = new ImmutableRecipeGraph.RecipeNode(new ResourceLocation("test", "gold"), gold,
                1, List.of(new ImmutableRecipeGraph.IngredientRef(List.of(iron), 1)));
        ImmutableRecipeGraph shared = new ImmutableRecipeGraph(Map.of(
                output, List.of(node), gold, List.of(goldRecipe)));
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var recipes = mockStatic(CraftRecipeResolver.class);
             var bindings = mockStatic(CraftMachineBindingSupport.class);
             var policy = mockStatic(CraftExecutionPolicy.class);
             var materials = mockStatic(RecipeIngredients.class);
             var recursiveInputs = mockStatic(CraftIngredientPlanMath.class, CALLS_REAL_METHODS)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            recipes.when(() -> CraftRecipeResolver.resolve(level, recipeId)).thenReturn(recipe);
            bindings.when(() -> CraftMachineBindingSupport.isRecipeAvailableForPlanning(player, recipe))
                    .thenReturn(true);
            bindings.when(() -> CraftMachineBindingSupport.hasBindingForExecutionType(
                    player, recipe, ModType.byId(ModIds.ID_EMBERS_ALCHEMY))).thenReturn(true);
            policy.when(() -> CraftExecutionPolicy.requiresBoundMachine(
                    ModType.byId(ModIds.ID_EMBERS_ALCHEMY))).thenReturn(true);
            policy.when(() -> CraftExecutionPolicy.requiresBoundMachine(
                    recipe, ModType.byId(ModIds.ID_EMBERS_ALCHEMY))).thenReturn(true);
            recursiveInputs.when(() -> CraftIngredientPlanMath.extractSingleOperationRecursiveIngredientSpecs(recipe))
                    .thenReturn(List.of(input));
            materials.when(() -> RecipeIngredients.applyPlanningIngredientContext(
                    recipe, player, List.of(input), false)).thenReturn(List.of(input, catalyst));
            materials.when(() -> RecipeIngredients.applyPlanningIngredientContext(
                    recipe, player, List.of(input), true)).thenReturn(List.of(input));

            ImmutableRecipeGraph scoped = CraftPlanningApplicationService.scopedBindingAwareGraph(
                    player, shared, recipeId, false).graph();

            assertEquals(2, scoped.recipesById().get(recipeId).inputs().size());
            assertEquals(DemandRole.CATALYST,
                    scoped.recipesById().get(recipeId).inputs().get(1).role());
            assertTrue(scoped.recipesById().containsKey(goldRecipe.recipeId()),
                    "世界相关催化剂补入后，其生产配方不能已经被依赖裁剪删除");
            var planned = PureRecipePlanner.resolve(scoped, Map.of(clay, 20L, iron, 1L),
                    SelfAmplifyingRecipePolicy.scaleTargetInputs(scoped.recipesById().get(recipeId), 20), 10);
            assertTrue(planned.feasible());
            assertEquals(1L, planned.steps().stream().filter(step -> step.recipeId().equals(goldRecipe.recipeId()))
                    .findFirst().orElseThrow().batches(), "可复用象征只需生产一份");
            assertEquals(1, shared.recipesById().get(recipeId).inputs().size());
            assertEquals(1, CraftPlanningApplicationService.scopedBindingAwareGraph(player, shared, recipeId, true)
                    .graph().recipesById().get(recipeId).inputs().size());

            materials.when(() -> RecipeIngredients.applyPlanningIngredientContext(recipe, player, List.of(input), false))
                    .thenReturn(List.of(input, new IngredientSpec(Ingredient.of(Items.IRON_PICKAXE),
                            1, DemandRole.DURABILITY)));
            assertTrue(CraftPlanningApplicationService.scopedBindingAwareGraph(player, shared, recipeId, false)
                    .hasUnfrozenInputs(), "不能用缺少无法投影输入的旧节点发布假可行计划");
        }
    }

    @Test
    void claimedHandlerTypeOverridesLegacyRecipeClassification() {
        assertEquals(
                ModType.EXTERNAL_INTEGRATION,
                CraftPlanningApplicationService.modTypeForCachedExecution(
                        ModType.EXTERNAL_INTEGRATION,
                        ModType.byId("vanilla_furnace"))
        );
    }

    @Test
    void missingTypeRefreshReturnsANewImmutableAvailabilityMap() {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getInventory()).thenReturn(new Inventory(mock(Player.class)));
        StorageSession session = mock(StorageSession.class);
        when(session.countDerivedContainer(any(), any())).thenReturn(0L);
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        when(endpoint.session()).thenReturn(session);
        StorageBackendId backend = new StorageBackendId("test");
        when(endpoint.snapshot(eq(player), anySet())).thenReturn(
                StorageSnapshotResult.success(new StorageSnapshot(backend, List.of(
                        new StoredItem(StorageItemKey.fromItemStack(
                                backend, new ItemStack(Items.BRICK, 2)), 2L)))));

        Map<StackKey, Long> immutableAvailable = Map.copyOf(Map.of(
                new StackKey(Items.STICK, null), 4L));
        ModList modList = mock(ModList.class);
        when(modList.isLoaded("sophisticatedbackpacks")).thenReturn(false);
        try (MockedStatic<ModList> mods = mockStatic(ModList.class)) {
            mods.when(ModList::get).thenReturn(modList);
            Map<StackKey, Long> refreshed = CraftExecutionRequestService.refreshMissingAvailability(
                    player, endpoint, List.of(Items.BRICK.getDescriptionId()),
                    immutableAvailable);

            assertNotNull(refreshed);
            assertEquals(4L, refreshed.get(
                    new StackKey(Items.STICK, null)));
            assertEquals(2L, refreshed.get(
                    new StackKey(Items.BRICK, null)));
            assertThrows(UnsupportedOperationException.class,
                    () -> refreshed.put(new StackKey(Items.APPLE, null), 1L));
        }
    }

    @Test
    void missingTypeRefreshDoesNotCopyAvailabilityWhenStillMissing() {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getInventory()).thenReturn(new Inventory(mock(Player.class)));
        StorageSession session = mock(StorageSession.class);
        when(session.countDerivedContainer(any(), any())).thenReturn(0L);
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        when(endpoint.session()).thenReturn(session);
        StorageBackendId backend = new StorageBackendId("test");
        when(endpoint.snapshot(eq(player), anySet())).thenReturn(
                StorageSnapshotResult.success(new StorageSnapshot(backend, List.of())));

        Map<StackKey, Long> copyGuard = new AbstractMap<>() {
            @Override
            public Long get(Object key) {
                return new StackKey(Items.STICK, null).equals(key) ? 4L : null;
            }

            @Override
            public Set<Map.Entry<StackKey, Long>> entrySet() {
                throw new AssertionError("仍缺料时不应复制整张可用材料表");
            }
        };
        ModList modList = mock(ModList.class);
        when(modList.isLoaded("sophisticatedbackpacks")).thenReturn(false);
        try (MockedStatic<ModList> mods = mockStatic(ModList.class)) {
            mods.when(ModList::get).thenReturn(modList);
            assertNull(CraftExecutionRequestService.refreshMissingAvailability(
                    player, endpoint, List.of(Items.BRICK.getDescriptionId()),
                    copyGuard));
        }
    }


    @BeforeAll
    static void loadServerConfig() {
        CommentedConfig common = CommentedConfig.inMemory();
        RSIntegrationConfig.COMMON_SPEC.correct(common);
        RSIntegrationConfig.COMMON_SPEC.setConfig(common);
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        EreAlchemyRSModule.INSTANCE.registerModType();
        FMLJavaModLoadingContext context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (MockedStatic<FMLJavaModLoadingContext> loading =
                     mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            assertNotNull(RSIntegrationMod.LOGGER);
        }
    }

    @Test
    void preparationAllowsUnresolvedTerminalRootsButRejectsUnresolvedNodeInputs() {
        NodeId nodeId = new NodeId(0);
        OutputPortId outputId = new OutputPortId(nodeId, 0);
        MaterialKey planks = MaterialKey.of(new ItemStack(Items.OAK_PLANKS));
        CraftNode safeNode = new CraftNode(nodeId, new ResourceLocation("test", "planks"),
                ModType.GENERIC.id(), null, 1, List.of(), List.of(), false, null, null,
                List.of(), List.of(OutputDeclaration.item(outputId, planks, 4,
                        OutputKind.PRIMARY)));
        RootDemand missingTerminal = new RootDemand(Ingredient.of(Items.DIAMOND), 1, 1,
                new ItemStack(Items.DIAMOND), List.of());
        CraftPlanGraph safe = new CraftPlanGraph(1, List.of(safeNode), List.of(),
                List.of(missingTerminal), List.of(), List.of(nodeId));
        assertTrue(CraftPreparationPlans.isExecutable(safe));

        InputPortId inputId = new InputPortId(nodeId, 0);
        CraftNode blockedNode = new CraftNode(nodeId, new ResourceLocation("test", "planks"),
                ModType.GENERIC.id(), null, 1, List.of(), List.of(), false, null, null,
                List.of(new InputDemand(inputId, Ingredient.of(Items.STICK), 1,
                        DemandRole.CONSUMED, new ItemStack(Items.STICK))),
                List.of(OutputDeclaration.item(outputId, planks, 4, OutputKind.PRIMARY)));
        CraftPlanGraph blocked = new CraftPlanGraph(1, List.of(blockedNode), List.of(),
                List.of(new RootDemand(Ingredient.of(Items.OAK_PLANKS), 4, 0,
                        new ItemStack(Items.OAK_PLANKS), List.of(new RootAllocation(
                        new MaterialSource.ProducerOutput(outputId), planks, 4)))),
                List.of(new UnresolvedDemand(inputId, Ingredient.of(Items.STICK), 1,
                        new ItemStack(Items.STICK))), List.of(nodeId));
        assertFalse(CraftPreparationPlans.isExecutable(blocked));
    }

    @Test
    void preparationShipsOnlyProducedMaterialsAndExcludesTheTerminalRecipe() {
        var terminal = ResourceLocation.parse("test:only_prepare");
        var dependency = ResourceLocation.parse("test:plank_prefix");
        var wood = ImmutableRecipeGraphProjector.material(new ItemStack(Items.OAK_LOG), true);
        var plank = ImmutableRecipeGraphProjector.material(new ItemStack(Items.OAK_PLANKS), true);
        var nugget = ImmutableRecipeGraphProjector.material(new ItemStack(Items.IRON_NUGGET), true);
        var prefix = new ImmutableRecipeGraph.RecipeNode(dependency, plank, 4,
                List.of(new ImmutableRecipeGraph.IngredientRef(List.of(wood), 1)));
        var forbidden = new ImmutableRecipeGraph.RecipeNode(terminal, nugget, 1,
                List.of(new ImmutableRecipeGraph.IngredientRef(List.of(wood), 1)));
        var level = mock(Level.class);
        try (var projector = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS)) {
            projector.when(() -> ImmutableRecipeGraphProjector.capture(level))
                    .thenReturn(new ImmutableRecipeGraph(Map.of(plank, List.of(prefix), nugget, List.of(forbidden))));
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
        NodeId rawNodeId = new NodeId(0);
        NodeId safeNodeId = new NodeId(1);
        NodeId blockedNodeId = new NodeId(2);
        NodeId downstreamNodeId = new NodeId(3);
        OutputPortId rawOutputId = new OutputPortId(rawNodeId, 0);
        OutputPortId safeOutputId = new OutputPortId(safeNodeId, 0);
        OutputPortId blockedOutputId = new OutputPortId(blockedNodeId, 0);
        OutputPortId downstreamOutputId = new OutputPortId(downstreamNodeId, 0);
        MaterialKey planks = MaterialKey.of(new ItemStack(Items.OAK_PLANKS));
        MaterialKey sticks = MaterialKey.of(new ItemStack(Items.STICK));
        MaterialKey gold = MaterialKey.of(new ItemStack(Items.GOLD_INGOT));
        MaterialKey diamond = MaterialKey.of(new ItemStack(Items.DIAMOND));

        CraftNode rawNode = graphNode(rawNodeId, "raw", List.of(),
                OutputDeclaration.item(rawOutputId, planks, 2, OutputKind.PRIMARY));
        InputPortId safeInputId = new InputPortId(safeNodeId, 0);
        CraftNode safeNode = graphNode(safeNodeId, "safe",
                List.of(new InputDemand(safeInputId, Ingredient.of(Items.OAK_PLANKS), 2,
                        DemandRole.CONSUMED, new ItemStack(Items.OAK_PLANKS))),
                OutputDeclaration.item(safeOutputId, sticks, 4, OutputKind.PRIMARY));
        InputPortId blockedInputId = new InputPortId(blockedNodeId, 0);
        InputPortId blockedPreparedInputId = new InputPortId(blockedNodeId, 1);
        CraftNode blockedNode = graphNode(blockedNodeId, "blocked",
                List.of(
                        new InputDemand(blockedInputId, Ingredient.of(Items.IRON_INGOT), 1,
                                DemandRole.CONSUMED, new ItemStack(Items.IRON_INGOT)),
                        new InputDemand(blockedPreparedInputId, Ingredient.of(Items.STICK), 4,
                                DemandRole.CONSUMED, new ItemStack(Items.STICK))),
                OutputDeclaration.item(blockedOutputId, gold, 1, OutputKind.PRIMARY));
        InputPortId downstreamInputId = new InputPortId(downstreamNodeId, 0);
        CraftNode downstreamNode = graphNode(downstreamNodeId, "downstream",
                List.of(new InputDemand(downstreamInputId, Ingredient.of(Items.GOLD_INGOT), 1,
                        DemandRole.CONSUMED, new ItemStack(Items.GOLD_INGOT))),
                OutputDeclaration.item(downstreamOutputId, diamond, 1, OutputKind.PRIMARY));

        CraftPlanGraph graph = new CraftPlanGraph(1,
                List.of(rawNode, safeNode, blockedNode, downstreamNode),
                List.of(
                        new com.huanghuang.rsintegration.crafting.graph.MaterialAllocation(
                                new com.huanghuang.rsintegration.crafting.graph.AllocationId(0),
                                safeInputId, new MaterialSource.ProducerOutput(rawOutputId), planks, 2),
                        new com.huanghuang.rsintegration.crafting.graph.MaterialAllocation(
                                new com.huanghuang.rsintegration.crafting.graph.AllocationId(1),
                                blockedPreparedInputId,
                                new MaterialSource.ProducerOutput(safeOutputId), sticks, 4),
                        new com.huanghuang.rsintegration.crafting.graph.MaterialAllocation(
                                new com.huanghuang.rsintegration.crafting.graph.AllocationId(2),
                                downstreamInputId,
                                new MaterialSource.ProducerOutput(blockedOutputId), gold, 1)),
                List.of(new RootDemand(Ingredient.of(Items.DIAMOND), 1, 0,
                                new ItemStack(Items.DIAMOND), List.of(new RootAllocation(
                                new MaterialSource.ProducerOutput(downstreamOutputId), diamond, 1)))),
                List.of(new UnresolvedDemand(blockedInputId, Ingredient.of(Items.IRON_INGOT),
                        1, new ItemStack(Items.IRON_INGOT))),
                List.of(rawNodeId, safeNodeId, blockedNodeId, downstreamNodeId));
        CraftPlanValidator.validate(graph);

        CraftPlanGraph pruned = CraftPreparationPlans.pruneBlocked(graph);

        assertEquals(List.of(rawNodeId, safeNodeId), pruned.topologicalOrder());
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
        NodeId nodeId = new NodeId(0);
        InputPortId inputId = new InputPortId(nodeId, 0);
        OutputPortId outputId = new OutputPortId(nodeId, 0);
        MaterialKey planks = MaterialKey.of(new ItemStack(Items.OAK_PLANKS));
        CraftNode node = graphNode(nodeId, "blocked_only",
                List.of(new InputDemand(inputId, Ingredient.of(Items.STICK), 1,
                        DemandRole.CONSUMED, new ItemStack(Items.STICK))),
                OutputDeclaration.item(outputId, planks, 1, OutputKind.PRIMARY));
        CraftPlanGraph graph = new CraftPlanGraph(1, List.of(node), List.of(),
                List.of(new RootDemand(Ingredient.of(Items.OAK_PLANKS), 1, 0,
                        new ItemStack(Items.OAK_PLANKS), List.of(new RootAllocation(
                        new MaterialSource.ProducerOutput(outputId), planks, 1)))),
                List.of(new UnresolvedDemand(inputId, Ingredient.of(Items.STICK), 1,
                        new ItemStack(Items.STICK))), List.of(nodeId));

        assertNull(CraftPreparationPlans.pruneBlocked(graph));
    }

    private static CraftNode graphNode(NodeId id, String path, List<InputDemand> inputs,
                                       OutputDeclaration output) {
        return new CraftNode(id, new ResourceLocation("test", path), ModType.GENERIC.id(),
                null, 1, List.of(), List.of(), false, null, null, inputs, List.of(output));
    }

    @Test
    void materialLocksRoundTripWithDefensiveCounts() {
        ItemStack selected = new ItemStack(Items.OAK_PLANKS, 64);
        GenericCraftPacket packet = new GenericCraftPacket(
                new ResourceLocation("test", "planks"), true)
                .withMaterialLocks(Map.of("test:planks#abc", selected));
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        packet.encode(buffer);
        GenericCraftPacket decoded = GenericCraftPacket.decode(buffer);

        assertEquals(Items.OAK_PLANKS,
                decoded.materialLocks().get("test:planks#abc").getItem());
        assertEquals(1, decoded.materialLocks().get("test:planks#abc").getCount());
        selected.setCount(1);
        assertEquals(1, packet.materialLocks().get("test:planks#abc").getCount());
    }

    @Test
    void planningPreferencesRoundTripSeparatelyFromSessionOverrides() {
        ItemStack ingredientChoice = new ItemStack(Items.OAK_LOG);
        ingredientChoice.getOrCreateTag().putString("variant", "preferred");
        ResourceLocation excluded = new ResourceLocation("minecraft", "stick");
        var preferences = new PlanningPreferences(
                Map.of("minecraft:oak_planks",
                        RecipeChoice.NoRecipe.INSTANCE),
                Map.of("minecraft:oak_planks#slot", ingredientChoice),
                Set.of(excluded));
        GenericCraftPacket packet = new GenericCraftPacket(
                new ResourceLocation("test", "preferences"), true,
                Map.of("minecraft:oak_planks", "minecraft:oak_planks"),
                null, null, 1, false, null, null)
                .withPlanningPreferences(preferences);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        packet.encode(buffer);
        GenericCraftPacket decoded = GenericCraftPacket.decode(buffer);

        assertEquals(preferences.recipeChoices(), decoded.planningPreferences().recipeChoices());
        assertEquals(preferences.excludedRecipes(),
                decoded.planningPreferences().excludedRecipes());
        assertTrue(ItemStack.isSameItemSameTags(
                preferences.ingredientChoices().get("minecraft:oak_planks#slot"),
                decoded.planningPreferences().ingredientChoices()
                        .get("minecraft:oak_planks#slot")));
        assertEquals("minecraft:oak_planks",
                decoded.forcedRecipes().get("minecraft:oak_planks"));
    }

    @Test
    void materialLockCountIsBounded() {
        Map<String, ItemStack> locks = new HashMap<>();
        for (int i = 0; i <= 128; i++) {
            locks.put("test:r#" + i, new ItemStack(Items.OAK_PLANKS));
        }
        GenericCraftPacket packet = new GenericCraftPacket(
                new ResourceLocation("test", "planks"), true);
        assertThrows(IllegalArgumentException.class, () -> packet.withMaterialLocks(locks));
    }

    @Test
    void taglessRecipeDeclarationIgnoresJeiDisplayNbt() {
        ShapelessRecipe recipe = new ShapelessRecipe(new ResourceLocation("test", "display_nbt"), "",
                net.minecraft.world.item.crafting.CraftingBookCategory.MISC,
                new ItemStack(Items.BOOK),
                net.minecraft.core.NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.PAPER)));
        ItemStack clicked = new ItemStack(Items.BOOK);
        CompoundTag displayData = new CompoundTag();
        displayData.putString("jei_display", "client-only");
        clicked.setTag(displayData);

        ItemStack selected = CraftTerminalSteps.selectTerminalGraphOutput(
                recipe, recipe.getResultItem(net.minecraft.core.RegistryAccess.EMPTY), clicked);

        assertFalse(selected.hasTag());
        assertEquals(Items.BOOK, selected.getItem());
    }

    @Test
    void taggedRecipeDeclarationKeepsConcreteClickedVariant() {
        ItemStack declared = new ItemStack(Items.ENCHANTED_BOOK);
        CompoundTag levelOne = new CompoundTag();
        levelOne.putInt("level", 1);
        declared.setTag(levelOne);
        ShapelessRecipe recipe = new ShapelessRecipe(new ResourceLocation("test", "variant"), "",
                net.minecraft.world.item.crafting.CraftingBookCategory.MISC, declared,
                net.minecraft.core.NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.BOOK)));
        ItemStack clicked = new ItemStack(Items.ENCHANTED_BOOK);
        CompoundTag levelTwo = new CompoundTag();
        levelTwo.putInt("level", 2);
        clicked.setTag(levelTwo);

        ItemStack selected = CraftTerminalSteps.selectTerminalGraphOutput(
                recipe, recipe.getResultItem(net.minecraft.core.RegistryAccess.EMPTY), clicked);

        assertEquals(2, selected.getTag().getInt("level"));
    }

    @Test
    void runtimeDependentOutputDropsRecipeAndClickedNbt() {
        ItemStack declared = new ItemStack(Items.BOOK);
        CompoundTag recipeData = new CompoundTag();
        recipeData.putInt("Damage", 0);
        declared.setTag(recipeData);
        ShapelessRecipe recipe = new ShapelessRecipe(new ResourceLocation("test", "runtime_nbt"), "",
                net.minecraft.world.item.crafting.CraftingBookCategory.MISC, declared,
                net.minecraft.core.NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.PAPER)));
        ItemStack clicked = declared.copy();
        CompoundTag clickedData = clicked.getOrCreateTag();
        clickedData.putInt("display_only", 1);

        com.huanghuang.rsintegration.recipe.ModRecipeHandler handler =
                new com.huanghuang.rsintegration.recipe.ModRecipeHandler() {
                    @Override
                    public ModType modType() {
                        return ModType.GENERIC;
                    }

                    @Override
                    public boolean canHandle(net.minecraft.world.item.crafting.Recipe<?> ignored) {
                        return true;
                    }

                    @Override
                    public ItemStack getResultItem(
                            net.minecraft.world.item.crafting.Recipe<?> ignored,
                            net.minecraft.core.RegistryAccess access) {
                        return declared.copy();
                    }

                    @Override
                    public List<IngredientSpec> getIngredients(
                            net.minecraft.world.item.crafting.Recipe<?> ignored) {
                        return List.of();
                    }

                    @Override
                    public boolean hasRuntimeDependentPrimaryNbt(
                            net.minecraft.world.item.crafting.Recipe<?> ignored) {
                        return true;
                    }
                };

        ItemStack selected = CraftTerminalSteps.selectTerminalGraphOutput(
                recipe, declared, clicked, handler);

        assertEquals(Items.BOOK, selected.getItem());
        assertFalse(selected.hasTag());
    }

    @Test
    void infeasiblePurePlanningRetriesTypedPlannerForCraftableLowerLevel() {
        var smithingOutput = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("test", "smithing_output"), "");
        var missing = new ImmutableRecipeGraph.IngredientRef(
                List.of(smithingOutput), 1, ImmutableRecipeGraph.NbtMatchMode.ANY,
                com.huanghuang.rsintegration.crafting.consumption.DemandRole.CONSUMED);
        PureRecipePlanner.Result incomplete = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.INFEASIBLE, List.of(), List.of(missing),
                Map.of(), PureRecipePlanner.Status.UNRESOLVABLE, 3, 2, 0);

        assertFalse(CraftPlanDecisionRules.isBindingBlockedShortage(incomplete, Set.of()));
        assertTrue(CraftPlanDecisionRules.isBindingBlockedShortage(
                incomplete, Set.of(smithingOutput.itemId())));

        PureRecipePlanner.Result complete = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.FEASIBLE, List.of(), List.of(),
                Map.of(), PureRecipePlanner.Status.SUCCESS, 3, 0, 0);
        PureRecipePlanner.Result bounded = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.UNKNOWN, List.of(), List.of(missing),
                Map.of(), PureRecipePlanner.Status.SEARCH_LIMIT, 3, 0, 0);
        assertFalse(CraftPlanDecisionRules.isBindingBlockedShortage(complete, Set.of()));
        assertFalse(CraftPlanDecisionRules.isBindingBlockedShortage(bounded, Set.of()));
    }

    @Test
    void typedMachineRouteRequiresEveryMissingDemandToBeBlocked() {
        var blockedOutput = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("test", "bound_machine_output"), "");
        var rawMaterial = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("minecraft", "prismarine_shard"), "");
        var blockedDemand = new ImmutableRecipeGraph.IngredientRef(
                List.of(blockedOutput), 1, ImmutableRecipeGraph.NbtMatchMode.ANY,
                com.huanghuang.rsintegration.crafting.consumption.DemandRole.CONSUMED);
        var rawDemand = new ImmutableRecipeGraph.IngredientRef(
                List.of(rawMaterial), 7, ImmutableRecipeGraph.NbtMatchMode.ANY,
                com.huanghuang.rsintegration.crafting.consumption.DemandRole.CONSUMED);
        PureRecipePlanner.Result mixed = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.INFEASIBLE, List.of(),
                List.of(blockedDemand, rawDemand), Map.of(),
                PureRecipePlanner.Status.UNRESOLVABLE, 8, 2, 0);

        assertTrue(CraftPlanDecisionRules.missingTouchesBlockedOutput(
                mixed.missing(), Set.of(blockedOutput.itemId())));
        assertFalse(CraftPlanDecisionRules.allMissingRequireBlockedOutput(
                mixed.missing(), Set.of(blockedOutput.itemId())));
        assertFalse(CraftPlanDecisionRules.isBindingBlockedShortage(
                mixed, Set.of(blockedOutput.itemId())));

        var firstOutput = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("test", "first_machine_output"), "{tier:1}");
        var secondOutput = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("test", "second_machine_output"), "{tier:2}");
        var firstDemand = new ImmutableRecipeGraph.IngredientRef(
                List.of(firstOutput), 1, ImmutableRecipeGraph.NbtMatchMode.EXACT,
                com.huanghuang.rsintegration.crafting.consumption.DemandRole.CONSUMED);
        var secondDemand = new ImmutableRecipeGraph.IngredientRef(
                List.of(secondOutput), 1, ImmutableRecipeGraph.NbtMatchMode.EXACT,
                com.huanghuang.rsintegration.crafting.consumption.DemandRole.CONSUMED);
        PureRecipePlanner.Result blocked = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.INFEASIBLE, List.of(),
                List.of(firstDemand, secondDemand), Map.of(),
                PureRecipePlanner.Status.UNRESOLVABLE, 8, 2, 0);
        Set<ResourceLocation> blockedIds = Set.of(
                firstOutput.itemId(), secondOutput.itemId());

        assertTrue(CraftPlanDecisionRules.allMissingRequireBlockedOutput(blocked.missing(), blockedIds));
        assertTrue(CraftPlanDecisionRules.isBindingBlockedShortage(blocked, blockedIds));
    }

    @Test
    void feasiblePurePlanCanBeUsedWithoutMainThreadReplanning() {
        PureRecipePlanner.Result complete = new PureRecipePlanner.Result(true,
                List.of(), List.of(), Map.of());

        assertTrue(CraftPlanDecisionRules.canUsePrecomputedPlan(complete));
    }

    @Test
    void boundedPureSearchStillOpensKnownMissingMaterialTree() {
        var diamondPickaxe = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("minecraft", "diamond_pickaxe"), "");
        PureRecipePlanner.Result timedOut = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.UNKNOWN, List.of(), List.of(), Map.of(),
                PureRecipePlanner.Status.TIME_LIMIT, 10, 0, 0);
        PureDemandTreeInspector.Result missing = new PureDemandTreeInspector.Result(
                PureDemandTreeInspector.Status.MISSING_MATERIALS, 2,
                diamondPickaxe, false);

        assertTrue(CraftPlanDecisionRules.canOpenBoundedMissingPlan(timedOut, missing));
        assertFalse(CraftPlanDecisionRules.canOpenBoundedMissingPlan(timedOut,
                new PureDemandTreeInspector.Result(
                        PureDemandTreeInspector.Status.NODE_LIMIT, 2,
                        diamondPickaxe, false)));
    }

    @Test
    void timedOutPartialTraceOpensPreviewWhenDemandTreeWasComplete() {
        var missingMaterial = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("test", "missing_material"), "");
        var diagnostic = new ImmutableRecipeGraph.IngredientRef(
                List.of(missingMaterial), 3);
        var partialStep = new PureRecipePlanner.PlannedStep(
                new ResourceLocation("test", "partial_step"), 1);
        var completeTree = new PureDemandTreeInspector.Result(
                PureDemandTreeInspector.Status.COMPLETE, 4, null, false);
        PureRecipePlanner.Result timedOut = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.UNKNOWN, List.of(partialStep),
                List.of(diagnostic), Map.of(), PureRecipePlanner.Status.TIME_LIMIT,
                10, 2, 0);

        assertTrue(CraftPlanDecisionRules.canOpenBoundedMissingPlan(timedOut, completeTree));
    }

    @Test
    void timedOutPreviewRequiresBothPartialStepsAndMissingMaterials() {
        var missingMaterial = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("test", "missing_material"), "");
        var diagnostic = new ImmutableRecipeGraph.IngredientRef(
                List.of(missingMaterial), 3);
        var partialStep = new PureRecipePlanner.PlannedStep(
                new ResourceLocation("test", "partial_step"), 1);
        var completeTree = new PureDemandTreeInspector.Result(
                PureDemandTreeInspector.Status.COMPLETE, 4, null, false);
        PureRecipePlanner.Result noSteps = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.UNKNOWN, List.of(), List.of(diagnostic), Map.of(),
                PureRecipePlanner.Status.TIME_LIMIT, 10, 2, 0);
        PureRecipePlanner.Result noMissing = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.UNKNOWN, List.of(partialStep), List.of(), Map.of(),
                PureRecipePlanner.Status.TIME_LIMIT, 10, 2, 0);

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
        for (PureRecipePlanner.Status status : List.of(
                PureRecipePlanner.Status.TIME_LIMIT,
                PureRecipePlanner.Status.SEARCH_LIMIT,
                PureRecipePlanner.Status.STEP_LIMIT)) {
            PureRecipePlanner.Result result = new PureRecipePlanner.Result(
                    PureRecipePlanner.Feasibility.UNKNOWN, List.of(), List.of(), Map.of(),
                    status, 10, 0, 0);

            assertEquals("rsi.plan.failure.complexity_limit",
                    CraftPlanDecisionRules.purePlanningFailureKey(result, Map.of()));
        }
        var diagnostic = new ImmutableRecipeGraph.IngredientRef(List.of(
                new ImmutableRecipeGraph.MaterialRef(
                        new ResourceLocation("test", "diagnostic_only"), "")), 7);
        PureRecipePlanner.Result timedOut = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.UNKNOWN, List.of(), List.of(diagnostic), Map.of(),
                PureRecipePlanner.Status.TIME_LIMIT, 1, 0, 0);
        PureRecipePlanner.Result searchLimited = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.UNKNOWN, List.of(), List.of(diagnostic), Map.of(),
                PureRecipePlanner.Status.SEARCH_LIMIT, 10, 2, 0);
        assertEquals("rsi.plan.failure.planning_timeout",
                CraftPlanDecisionRules.boundedPreviewFailureKey(timedOut));
        assertEquals("rsi.plan.failure.complexity_limit",
                CraftPlanDecisionRules.boundedPreviewFailureKey(searchLimited));
    }

    @Test
    void detectsSelfAmplifyingCraftingRecipe() {
        ShapelessRecipe duplicate = new ShapelessRecipe(new ResourceLocation("test", "duplicate"), "",
                net.minecraft.world.item.crafting.CraftingBookCategory.MISC,
                new ItemStack(Items.PAPER, 2),
                net.minecraft.core.NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.PAPER), Ingredient.of(Items.STONE)));

        assertTrue(CraftExecutionPolicy.isSelfAmplifyingRecipe(
                duplicate, net.minecraft.core.RegistryAccess.EMPTY));
        assertFalse(CraftExecutionPolicy.canUseDirectCraftingReservation(
                duplicate, net.minecraft.core.RegistryAccess.EMPTY));
    }

    @Test
    void ordinaryCraftingRecipeIsNotSelfAmplifying() {
        ShapelessRecipe ordinary = new ShapelessRecipe(new ResourceLocation("test", "ordinary"), "",
                net.minecraft.world.item.crafting.CraftingBookCategory.MISC,
                new ItemStack(Items.PAPER),
                net.minecraft.core.NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.SUGAR_CANE)));

        assertFalse(CraftExecutionPolicy.isSelfAmplifyingRecipe(
                ordinary, net.minecraft.core.RegistryAccess.EMPTY));
        assertTrue(CraftExecutionPolicy.canUseDirectCraftingReservation(
                ordinary, net.minecraft.core.RegistryAccess.EMPTY));
    }

    @Test
    void runtimeVirtualRecipesDoNotUsePhysicalMachineSlotPlanning() {
        MarketRecipeWrapper market = new MarketRecipeWrapper(UUID.randomUUID(),
                new ItemStack(Items.DIAMOND), new ItemStack(Items.EMERALD));

        assertFalse(CraftExecutionPolicy.usesPhysicalMachineInputSlots(market));
    }

    @Test
    void virtualTerminalStillUsesTypedDependencyExecution() {
        ModType virtual = BatchDelegateRegistry.registerVirtual("test_recursive_virtual_terminal",
                new String[0], GenericBatchDelegate::new);
        ShapelessRecipe recipe = new ShapelessRecipe(
                new ResourceLocation("test", "virtual_terminal"), "",
                net.minecraft.world.item.crafting.CraftingBookCategory.MISC,
                new ItemStack(Items.DIAMOND),
                net.minecraft.core.NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.EMERALD)));

        assertTrue(CraftExecutionPolicy.requiresTypedTerminalExecution(recipe, virtual));
        assertFalse(CraftExecutionPolicy.requiresTypedTerminalExecution(recipe, ModType.GENERIC));
    }

    @Test
    void marketRepeatAvailabilityUsesArithmeticInsteadOfExpandedIngredients() {
        MarketRecipeWrapper market = new MarketRecipeWrapper(UUID.randomUUID(),
                new ItemStack(Items.TOTEM_OF_UNDYING), new ItemStack(Items.EMERALD, 32));
        Map<StackKey, Integer> available = Map.of(
                new StackKey(Items.EMERALD, null), 2048);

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
        UUID player = UUID.randomUUID();
        ResourceLocation recipe = new ResourceLocation("crafttweaker", "typed_recipe");
        Map<String, String> forced = Map.of("minecraft:iron", "minecraft:iron_ingot");
        ItemStack variant = new ItemStack(Items.ENCHANTED_BOOK);
        CompoundTag tag = new CompoundTag();
        tag.putInt("level", 2);
        variant.setTag(tag);

        assertFalse(CraftPlanCacheKeys.key(player, recipe, forced, 4, variant,
                        ModType.GENERIC).equals(
                CraftPlanCacheKeys.key(player, recipe, forced, 4, null,
                        ModType.GENERIC)));
        assertFalse(CraftPlanCacheKeys.key(player, recipe, forced, 4, variant,
                        ModType.GENERIC).equals(
                CraftPlanCacheKeys.key(player, recipe, forced, 4, variant,
                        ModType.FARMINGFORBLOCKHEADS_MARKET)));
    }

    @Test
    void asyncResultMustRemainBoundToItsOriginalRequest() {
        UUID playerId = UUID.randomUUID();
        ResourceLocation recipeId = new ResourceLocation("test", "recipe");
        ResourceLocation forcedItem = new ResourceLocation("minecraft", "diamond");
        ResourceLocation forcedRecipe = new ResourceLocation("test", "diamond_recipe");
        Map<ResourceLocation, ResourceLocation> overrides = Map.of(forcedItem, forcedRecipe);
        PlanningSnapshot snapshot = new PlanningSnapshot(playerId, 7, 3, recipeId,
                Map.of(), overrides, new ImmutableRecipeGraph(Map.of()),
                "network", "binding", false);

        assertTrue(CraftPlanDecisionRules.matchesAsyncRequest(
                snapshot, playerId, recipeId, 7, overrides));
        assertFalse(CraftPlanDecisionRules.matchesAsyncRequest(
                snapshot, playerId, recipeId, 8, overrides));
        assertFalse(CraftPlanDecisionRules.matchesAsyncRequest(
                snapshot, playerId, recipeId, 7, Map.of()));
    }

    @Test
    void synchronousTerminalStepUsesRequestedExecutionCount() {
        var step = CraftTerminalSteps.genericTerminalStep(
                new ResourceLocation("minecraft", "iron_ingot"), 6);

        assertEquals(6, step.executions());
    }

    @Test
    void pureCraftingOperationCountSaturates() {
        List<ResolutionStep> steps = List.of(
                genericStep("first", Integer.MAX_VALUE), genericStep("second", 1));

        assertEquals(Integer.MAX_VALUE, CraftTerminalSteps.totalExecutions(steps));
    }

    private static ResolutionStep genericStep(String path, int executions) {
        return new ResolutionStep(
                new ResourceLocation("test", path), ModType.GENERIC,
                new ResourceLocation("minecraft", "crafting"),
                List.of(), List.of(), false, executions);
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
        var material = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("test:input"), "");
        var missing = new ImmutableRecipeGraph.IngredientRef(List.of(material), 1);
        var inspection = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.NODE_LIMIT,
                512, material, false);
        for (long generation : List.of(0L, 9L)) {
            var snapshot = new PlanningSnapshot(UUID.randomUUID(), generation, 7L,
                    new ResourceLocation("test:target"), Map.of(), Map.of(),
                    new ImmutableRecipeGraph(Map.of()), "network", "binding", false);
            for (var feasibility : PureRecipePlanner.Feasibility.values()) {
                var result = new PureRecipePlanner.Result(feasibility, List.of(), List.of(missing), Map.of(),
                        feasibility == PureRecipePlanner.Feasibility.UNKNOWN ? PureRecipePlanner.Status.TIME_LIMIT
                                : feasibility == PureRecipePlanner.Feasibility.FEASIBLE ? PureRecipePlanner.Status.SUCCESS
                                : PureRecipePlanner.Status.UNRESOLVABLE, 4, 0, 0);
                var decision = CraftPlanDecisionRules.assessFrozenPlan(snapshot, true, inspection, result);
                assertEquals(switch (feasibility) {
                    case FEASIBLE -> FrozenPlanAssessment.FEASIBLE;
                    case UNKNOWN -> FrozenPlanAssessment.BUDGET_EXHAUSTED;
                    case INFEASIBLE -> FrozenPlanAssessment.PROVEN_INFEASIBLE;
                }, decision);
            }
        }
    }

    @Test
    void provenPearlShortageIsNotMaskedByAnUnrelatedAmethystRecipeGap() {
        var pearl = new ImmutableRecipeGraph.MaterialRef(ResourceLocation.parse("crabbersdelight:pearl"), "");
        var amethyst = new ImmutableRecipeGraph.MaterialRef(ResourceLocation.parse("minecraft:amethyst_shard"), "");
        var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 7L, ResourceLocation.parse("test:divine_pearl"),
                Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "network", "binding", false);
        var inspection = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY,
                7, amethyst, false);
        var missingPearl = new PureRecipePlanner.Result(false,
                List.of(), List.of(new ImmutableRecipeGraph.IngredientRef(List.of(pearl), 1)), Map.of());
        var missingAmethystAndPearl = new PureRecipePlanner.Result(false,
                List.of(), List.of(new ImmutableRecipeGraph.IngredientRef(List.of(pearl), 1),
                        new ImmutableRecipeGraph.IngredientRef(List.of(amethyst), 1)), Map.of());
        assertEquals(FrozenPlanAssessment.PROVEN_INFEASIBLE, CraftPlanDecisionRules.assessFrozenPlan(
                snapshot, true, inspection, missingPearl));
        assertEquals(FrozenPlanAssessment.PROVEN_INFEASIBLE, CraftPlanDecisionRules.assessFrozenPlan(
                snapshot, true, inspection, missingAmethystAndPearl));
    }

    @Test
    void quotedShortagesAndSearchLimitsPreserveTheirDiagnostics() {
        var target = new ResourceLocation("test:quoted_target");
        var iron = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("minecraft:iron_ingot"), "");
        var unrelated = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("test:unrelated_gap"), "");
        var missing = new ImmutableRecipeGraph.IngredientRef(List.of(iron), 6);
        var quote = DeepPlanningFixture.paidOffer(new ResourceLocation("test:source"), Items.IRON_INGOT, 4);
        var inspection = new PureDemandTreeInspector.Result(
                PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, 7, unrelated, true);
        for (long generation : List.of(0L, 9L)) {
            var snapshot = new PlanningSnapshot(UUID.randomUUID(), generation, 7L, target,
                    Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "network", "binding", false)
                    .withExtensionStock(quote, true);
            var infeasible = new PureRecipePlanner.Result(false, List.of(), List.of(missing), Map.of());
            var limited = new PureRecipePlanner.Result(PureRecipePlanner.Feasibility.UNKNOWN, List.of(), List.of(),
                    Map.of(), PureRecipePlanner.Status.SEARCH_LIMIT, 7, 0, 0);
            assertEquals(FrozenPlanAssessment.PROVEN_INFEASIBLE, CraftPlanDecisionRules.assessFrozenPlan(
                    snapshot, true, inspection, infeasible));
            assertEquals(FrozenPlanAssessment.BUDGET_EXHAUSTED, CraftPlanDecisionRules.assessFrozenPlan(
                    snapshot, true, inspection, limited));
        }
    }

    @Test
    void frozenLockAndWholeBatchSlotBothConstrainSearchAndRecordedAllocation() {
        var id = new ResourceLocation("test:locked_slot");
        var oak = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("minecraft:oak_planks"), "");
        var birch = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("minecraft:birch_planks"), "");
        var output = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("minecraft:stick"), "");
        var choices = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
        var lock = Map.of(MaterialLocks.key(id, choices), new ItemStack(Items.OAK_PLANKS));
        var demand = new ImmutableRecipeGraph.IngredientRef(List.of(oak, birch), 4)
                .withSlotBinding(MachineSlotBinding.WHOLE_BATCH);
        var root = new ImmutableRecipeGraph.RecipeNode(id, output, 1, List.of(demand));
        var shared = new ImmutableRecipeGraph(Map.of(output, List.of(root)));
        var server = mock(MinecraftServer.class);
        var level = mock(ServerLevel.class);
        var player = mock(ServerPlayer.class);
        var recipe = mock(Recipe.class);
        when(server.isSameThread()).thenReturn(true);
        when(player.serverLevel()).thenReturn(level);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var recipes = mockStatic(CraftRecipeResolver.class);
             var recursiveInputs = mockStatic(CraftIngredientPlanMath.class, CALLS_REAL_METHODS)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            recipes.when(() -> CraftRecipeResolver.resolve(level, id)).thenReturn(recipe);
            recursiveInputs.when(() -> CraftIngredientPlanMath.extractSingleOperationRecursiveIngredientSpecs(recipe))
                    .thenReturn(List.of(new IngredientSpec(choices, 4)));
            var frozen = LockedRecipeProjection.freeze(player, shared, id, false, lock);
            var locked = frozen.recipesById().get(id).inputs().get(0);
            assertEquals(MachineSlotBinding.WHOLE_BATCH, locked.slotBinding());
            assertEquals(List.of(oak), locked.alternatives());
            assertEquals(List.of(oak, birch), shared.recipesById().get(id).inputs().get(0).alternatives());
            assertFalse(PureRecipePlanner.resolve(frozen, Map.of(oak, 2L, birch, 4L),
                    List.of(locked), 10).feasible());
            var planned = PureRecipePlanner.resolve(frozen, Map.of(oak, 4L, birch, 4L), List.of(locked), 10);
            assertTrue(planned.feasible());
            assertEquals(Map.of(oak, 4L), planned.materialFlow().events().stream()
                    .filter(PureRecipePlanner.MaterialUse.class::isInstance)
                    .map(PureRecipePlanner.MaterialUse.class::cast)
                    .findFirst().orElseThrow().materials());
        }
    }

    @Test
    void supplementalCoordinatorFreezesLocksForcedRecipesAndProtectedStockBeforeQueuedPlanning() throws Exception {
        var producerId = ResourceLocation.parse("test:supplement_producer");
        var targetId = ResourceLocation.parse("test:supplement_consumer");
        var oak = new ItemStack(Items.OAK_PLANKS);
        var birch = new ItemStack(Items.BIRCH_PLANKS);
        var log = new ItemStack(Items.OAK_LOG);
        var choices = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
        var input = new ImmutableRecipeGraph.IngredientRef(List.of(
                ImmutableRecipeGraphProjector.material(log, true)), 1);
        var output = ImmutableRecipeGraphProjector.material(oak, true);
        var producer = new ImmutableRecipeGraph.RecipeNode(producerId, output, 4, List.of(input));
        var shared = new ImmutableRecipeGraph(Map.of(output, List.of(producer)));
        var player = mock(ServerPlayer.class);
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var playerId = UUID.randomUUID();
        var taskId = UUID.randomUUID();
        var revision = CraftPlanningRevision.current();
        var serverTasks = new LinkedBlockingQueue<Runnable>();
        when(player.getUUID()).thenReturn(playerId);
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(server.isSameThread()).thenReturn(true);
        doAnswer(call -> { serverTasks.add(call.getArgument(0)); return null; }).when(server).execute(any(Runnable.class));
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var projection = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS);
             var materials = mockStatic(MaterialSources.class);
             var recipes = mockStatic(CraftRecipeResolver.class);
             var bindings = mockStatic(PlanningStateValidator.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            bindings.when(() -> PlanningStateValidator.bindingFingerprint(player, Level.OVERWORLD, BlockPos.ZERO))
                    .thenReturn("test-binding");
            projection.when(() -> ImmutableRecipeGraphProjector.capture(level)).thenReturn(shared);
            materials.when(() -> MaterialSources.readAllAvailable(player, null, true))
                    .thenReturn(new MaterialSources.AvailabilityLoad(
                            Map.of(StackKey.of(birch, true), 4L, StackKey.of(log, true), 1L), true));
            for (var excluded : List.of(Set.<ResourceLocation>of(), Set.of(producerId))) {
                var key = StackKey.of(oak, true);
                var request = new SupplementalPlanningPort.Request(taskId, new NodeId(0), 1, revision,
                        targetId, null, Level.OVERWORLD.location(), BlockPos.ZERO,
                        Map.of(MaterialLocks.key(targetId, choices), key),
                        Map.of(output.resourceId(), producerId), excluded,
                        List.of(new SupplementalPlanningPort.MissingPort(
                                new IngredientSpec(choices, 4), MachineSlotBinding.WHOLE_BATCH)),
                        Map.of(), Map.of(key, 4L), Map.of(key, 4L), PlanningPreferences.empty().materialSources());
                var result = new AtomicReference<SupplementalPlanningPort.Result>();
                var cancel = SupplementalPlanningCoordinator.INSTANCE.request(player, request, result::set);
                try {
                    runPlanningUntil(player, serverTasks, () -> result.get() != null);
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
            CraftPlanningRuntime.removePlayer(playerId);
        }
    }

    @Test
    void projectedCatalystUsesPureRouteButDoesNotBypassLocksOrForcedRecipes() {
        var target = new ResourceLocation("test:target");
        var snapshot = new PlanningSnapshot(UUID.randomUUID(), 0L, 7L, target,
                Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "network", "binding", false);
        var inspection = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.COMPLETE, 1, null, true);
        var result = new PureRecipePlanner.Result(true, List.of(), List.of(), Map.of());
        assertEquals(FrozenPlanAssessment.FEASIBLE, CraftPlanDecisionRules.assessFrozenPlan(snapshot,
                true, inspection, result));
        assertEquals(FrozenPlanAssessment.FORCED_RECIPE_UNPROJECTED, CraftPlanDecisionRules.assessFrozenPlan(snapshot,
                false, inspection, result));
        var limited = new PureRecipePlanner.Result(PureRecipePlanner.Feasibility.UNKNOWN, List.of(), List.of(),
                Map.of(), PureRecipePlanner.Status.SEARCH_LIMIT, 7, 0, 0);
        assertEquals(FrozenPlanAssessment.BUDGET_EXHAUSTED, CraftPlanDecisionRules.assessFrozenPlan(snapshot,
                true, inspection, limited));
        var shortage = new PureRecipePlanner.Result(false, List.of(), List.of(), Map.of());
        assertEquals(FrozenPlanAssessment.PROVEN_INFEASIBLE, CraftPlanDecisionRules.assessFrozenPlan(snapshot,
                true, inspection, shortage));
        assertEquals(FrozenPlanAssessment.SEARCH_UNAVAILABLE, CraftPlanDecisionRules.assessFrozenPlan(snapshot,
                true, inspection, null));
    }

    @Test
    void virtualRecipePreviewRequiresItsCatalystButNoMachineBinding() throws Exception {
        var recipeId = new ResourceLocation("test", "virtual_soaking");
        ModType virtualType = BatchDelegateRegistry.registerVirtual("testutil_virtual_soaking",
                new String[0], HandlerVirtualExchangeBatchDelegate::new);
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(recipeId);
        RecipeManager manager = mock(RecipeManager.class);
        doReturn(Optional.of(recipe)).when(manager).byKey(recipeId);
        ModRecipeHandler handler = mock(ModRecipeHandler.class, CALLS_REAL_METHODS);
        when(handler.modType()).thenReturn(virtualType);
        when(handler.preferHandlerIngredients()).thenReturn(true);
        when(handler.getIngredients(recipe)).thenReturn(List.of(new IngredientSpec(Ingredient.of(Items.RAW_IRON), 1)));
        doReturn(false).when(handler).supportsBackgroundPlanning(recipe);

        ServerPlayer player = mock(ServerPlayer.class);
        UUID playerId = UUID.randomUUID();
        Inventory inventory = new Inventory(player);
        inventory.setItem(0, new ItemStack(Items.RAW_IRON));
        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        var serverField = ServerPlayer.class.getField("server");
        serverField.setAccessible(true);
        serverField.set(player, server);
        when(player.getUUID()).thenReturn(playerId);
        when(player.getGameProfile()).thenReturn(new GameProfile(playerId, "virtual_test"));
        when(player.getInventory()).thenReturn(inventory);
        when(player.getServer()).thenReturn(server);
        when(player.level()).thenReturn(level);
        when(player.serverLevel()).thenReturn(level);
        when(player.blockPosition()).thenReturn(BlockPos.ZERO);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.getServer()).thenReturn(server);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(server.isSameThread()).thenReturn(true);
        var serverTasks = new LinkedBlockingQueue<Runnable>();
        doAnswer(call -> {
            serverTasks.add(call.getArgument(0));
            return null;
        }).when(server).execute(any(Runnable.class));

        boolean previous = RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.get();
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var mods = mockStatic(ModList.class);
             var bindings = mockStatic(AltarBindingRegistry.class);
             var favorites = mockStatic(MachineFavoritesSavedData.class);
             var claims = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            mods.when(ModList::get).thenReturn(mock(ModList.class));
            favorites.when(() -> MachineFavoritesSavedData.get(server))
                    .thenReturn(mock(MachineFavoritesSavedData.class));
            claims.when(() -> ModRecipeHandlers.claimFor(recipe))
                    .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
            doReturn(new ItemStack(Items.IRON_INGOT)).when(handler).getResultItem(recipe, RegistryAccess.EMPTY);
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(false);
            RecipeIndex.warmUpBlocking(level);

            var readySink = mock(CraftPlanResultDispatcher.Sink.class);
            doReturn(true).when(handler).isAvailableForPlanning(recipe, player);
            long generation = CraftPlanningRuntime.planRequests().begin(playerId);
            CraftPlanningApplicationService.tryBuildPlan(player, recipeId, Map.of(), null, null, 1,
                    null, null, 1, generation, null, null,
                    true, false, readySink, null, Map.of(), null, PlanningPreferences.empty());
            verify(readySink, never()).error(any(PlanOutcome.class), any(IntegrationDiagnostic.class));
            var queue = CraftPlanningRuntime.typedPreviewRequests();
            for (int tick = 0; tick < 10 && queue.size() > 0; tick++) {
                queue.run(1, System.nanoTime(), -1L,
                        request -> request.playerId().equals(playerId) && request.generation() == generation);
            }
            assertEquals(0, queue.size());
            Runnable callback = serverTasks.poll(5, TimeUnit.SECONDS);
            assertNotNull(callback, "virtual preview should reach response finalization");
            callback.run();

            var response = ArgumentCaptor.forClass(PlanResponse.class);
            verify(readySink).success(response.capture(), any(PlanningSnapshot.class));
            assertEquals(PlanOutcome.READY, response.getValue().outcome());
            assertTrue(response.getValue().canConfirmExecution());

            var missingCatalystSink = mock(CraftPlanResultDispatcher.Sink.class);
            doReturn(false).when(handler).isAvailableForPlanning(recipe, player);
            CraftPlanningApplicationService.tryBuildPlan(player, recipeId, Map.of(), null, null, 1,
                    null, null, 2, CraftPlanningRuntime.planRequests().begin(playerId), null, null,
                    true, false, missingCatalystSink, null, Map.of(), null, PlanningPreferences.empty());
            verify(missingCatalystSink).error(PlanOutcome.RUNTIME_UNAVAILABLE,
                    IntegrationDiagnostic.error(IntegrationDiagnosticCode.PREREQUISITE_UNAVAILABLE));
        } finally {
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(previous);
            CraftPlanningRuntime.removePlayer(playerId);
            try (var mods = mockStatic(ModList.class)) {
                mods.when(ModList::get).thenReturn(mock(ModList.class));
                RecipeIndex.invalidate();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void previewsCraftingWithOneReusableCatalystAndNoNetwork(boolean externalSupply) throws Exception {
        var alchemical = fuelRecipe("alchemical_coal", Items.COAL, Items.CHARCOAL);
        var mobius = fuelRecipe("mobius_fuel", Items.CHARCOAL, Items.BLAZE_POWDER);
        var aeternalis = fuelRecipe("aeternalis_fuel", Items.BLAZE_POWDER, Items.BLAZE_ROD);
        List<ShapelessRecipe> recipes = List.of(alchemical, mobius, aeternalis);
        RecipeManager manager = mock(RecipeManager.class);
        doReturn(recipes).when(manager).getRecipes();
        for (var recipe : recipes) doReturn(Optional.of(recipe)).when(manager).byKey(recipe.getId());

        ServerPlayer player = mock(ServerPlayer.class);
        UUID playerId = UUID.randomUUID();
        Inventory inventory = new Inventory(player);
        inventory.setItem(0, new ItemStack(Items.COAL, 64));
        inventory.setItem(1, new ItemStack(Items.NETHER_STAR));
        if (externalSupply) inventory.setItem(2, new ItemStack(Items.BLAZE_POWDER));
        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        var serverField = ServerPlayer.class.getField("server");
        serverField.setAccessible(true);
        serverField.set(player, server);
        when(player.getUUID()).thenReturn(playerId);
        when(player.getGameProfile()).thenReturn(new GameProfile(playerId, "inventory_test"));
        when(player.getInventory()).thenReturn(inventory);
        when(player.getServer()).thenReturn(server);
        when(player.level()).thenReturn(level);
        when(player.serverLevel()).thenReturn(level);
        when(player.blockPosition()).thenReturn(BlockPos.ZERO);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.getServer()).thenReturn(server);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(server.isSameThread()).thenReturn(true);
        var serverTasks = new LinkedBlockingQueue<Runnable>();
        doAnswer(call -> {
            serverTasks.add(call.getArgument(0));
            return null;
        }).when(server).execute(any(Runnable.class));

        doAnswer(call -> {
            serverTasks.add(call.getArgument(0));
            return null;
        }).when(server).tell(any());
        var quoteLossGeneration = new AtomicLong(-1);
        boolean previous = RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.get();
        long generation = CraftPlanningRuntime.planRequests().begin(playerId);
        var sink = mock(CraftPlanResultDispatcher.Sink.class);
        var sourceId = ResourceLocation.parse("test:emc");
        var stock = new AtomicReference<>(externalSupply ? DeepPlanningFixture.paidOffer(sourceId, Items.BLAZE_POWDER, 3)
                : RegisteredMaterialSources.StockSnapshot.EMPTY);
        var selection = PlanningPreferences.empty().materialSources();
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var mods = mockStatic(ModList.class);
             var bindings = mockStatic(AltarBindingRegistry.class);
             var favorites = mockStatic(MachineFavoritesSavedData.class);
             var sources = mockStatic(RegisteredMaterialSources.class, CALLS_REAL_METHODS);
             var materials = mockStatic(MaterialSources.class, CALLS_REAL_METHODS);
             var ingredientSpecs = mockStatic(RecipeIngredients.class, CALLS_REAL_METHODS)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            mods.when(ModList::get).thenReturn(mock(ModList.class));
            sources.when(() -> RegisteredMaterialSources.hasEnabled(selection)).thenReturn(true);
            sources.when(() -> RegisteredMaterialSources.capture(eq(player), isNull(), eq(selection),
                    anySet(), any(RSICraftingMaterialSources.Phase.class), any(RSICraftingMaterialSources.Plan.class),
                    isNull())).thenAnswer(call -> {
                        Set<?> itemTypes = call.getArgument(3);
                        RSICraftingMaterialSources.Plan plan = call.getArgument(5);
                        if (!itemTypes.isEmpty() && plan.equals(new RSICraftingMaterialSources.Plan(
                                aeternalis.getId(), quoteLossGeneration.get()))) {
                            stock.set(RegisteredMaterialSources.StockSnapshot.EMPTY);
                        }
                        return stock.get();
                    });
            favorites.when(() -> MachineFavoritesSavedData.get(player.server))
                    .thenReturn(mock(MachineFavoritesSavedData.class));
            for (var recipe : recipes) {
                List<IngredientSpec> specs = recipe.getIngredients().stream()
                        .map(ingredient -> new IngredientSpec(ingredient, 1,
                                ingredient.test(new ItemStack(Items.NETHER_STAR))
                                        ? DemandRole.CATALYST : DemandRole.CONSUMED))
                        .toList();
                ingredientSpecs.when(() -> RecipeIngredients.extractCraftingIngredientSpecs(recipe)).thenReturn(specs);
                ingredientSpecs.when(() -> RecipeIngredients.extractIngredientSpecs(recipe)).thenReturn(specs);
            }
            RecipeIndex.warmUpBlocking(level);
            assertTrue(RecipeIndex.reusableCatalystRecipeIds(level).contains(aeternalis.getId()));

            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(true);
            assertEquals(IntegrationDiagnosticCode.NETWORK_UNAVAILABLE, CraftPlanStorageService
                    .resolvePlanContext(player, null, null, ModType.GENERIC, null).failure());
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(false);

            CraftPlanningApplicationService.tryBuildPlan(player, aeternalis.getId(), Map.of(),
                    null, null, 1, null, null, 1, generation, null, null, false, false,
                    sink, null, Map.of(), null, PlanningPreferences.empty());
            runPlanningUntil(player, serverTasks, () -> !mockingDetails(sink).getInvocations().isEmpty());
            var response = ArgumentCaptor.forClass(PlanResponse.class);
            var snapshot = ArgumentCaptor.forClass(PlanningSnapshot.class);
            verify(sink).success(response.capture(), snapshot.capture());
            verifyNoMoreInteractions(sink);
            PlanResponse plan = response.getValue();
            assertEquals(PlanOutcome.READY, plan.outcome());
            assertNull(plan.storageReference());
            assertEquals(1L, plan.materials().entrySet().stream()
                    .filter(entry -> entry.getKey().item() == Items.NETHER_STAR)
                    .mapToLong(entry -> entry.getValue().needed()).sum());
            CraftPlanningRuntime.planCache().retainForRequest(playerId, 1, snapshot.getValue());
            var repeated = mock(CraftPlanResultDispatcher.Sink.class);
            CraftPlanningApplicationService.tryBuildPlan(player, aeternalis.getId(), Map.of(),
                    null, null, 1, null, null, 2, CraftPlanningRuntime.planRequests().begin(playerId),
                    null, null, true, false, repeated, null, Map.of(), null, PlanningPreferences.empty());
            verify(repeated).success(same(plan), any(PlanningSnapshot.class));
            materials.verify(() -> MaterialSources.readAllAvailable(player, null, false),
                    times(externalSupply ? 1 : 2));
            sources.verify(() -> RegisteredMaterialSources.capture(player, null, selection, Set.of(),
                    RSICraftingMaterialSources.Phase.PLAN,
                    new RSICraftingMaterialSources.Plan(aeternalis.getId(), generation), null));
            assertEquals(externalSupply, snapshot.getValue().extensionPlanning());
            var confirmation = CraftPlanningApplicationService.findValidatedExecutionPlan(player,
                    aeternalis.getId(), Map.of(), 1, plan.targetResult(), ModType.GENERIC,
                    null, null, null, Map.of(), 1);
            assertFalse(confirmation.rejected());
            assertNotNull(confirmation.entry());
            assertNotNull(confirmation.entry().purePlan());
            CraftPlanGraph executionGraph = CraftTerminalSteps.composeEquivalentTerminalGraph(
                    confirmation.entry().resolvedGraph(), CraftTerminalSteps.genericTerminalStep(aeternalis.getId(), 1),
                    new ItemStack(Items.BLAZE_ROD), level);
            Map<ResourceLocation, Integer> executions = new HashMap<>();
            for (CraftNode node : executionGraph.nodes()) {
                executions.merge(node.recipeId(), node.executions(), Integer::sum);
                assertEquals(1, node.inputs().stream()
                        .filter(input -> input.role() == DemandRole.CATALYST)
                        .mapToLong(InputDemand::quantity).sum());
                if (!node.recipeId().equals(aeternalis.getId())) {
                    assertEquals(1, node.outputs().stream()
                            .filter(output -> output.kind() == OutputKind.CATALYST_RETURN
                                    && output.material().item() == Items.NETHER_STAR)
                            .mapToLong(OutputDeclaration::quantity).sum());
                }
            }
            if (externalSupply) {
                assertEquals(Map.of(aeternalis.getId(), 1), executions);
                var allocated = new HashMap<ResourceLocation, Long>();
                plan.graph().visitExtensionAllocations((source, stack, count) -> {
                    assertEquals(Items.BLAZE_POWDER, stack.getItem());
                    allocated.merge(source, count, Long::sum);
                });
                assertEquals(Map.of(sourceId, 3L), allocated);
                assertEquals(1, inventory.getItem(2).getCount());
            } else {
                assertEquals(Map.of(alchemical.getId(), 16, mobius.getId(), 4, aeternalis.getId(), 1), executions);
            }
            assertEquals(1, executionGraph.allocations().stream()
                    .filter(allocation -> allocation.material().item() == Items.NETHER_STAR
                            && allocation.source() instanceof MaterialSource.InitialPool)
                    .mapToLong(allocation -> allocation.quantity()).sum());
            if (!externalSupply) {
                checkPreviewWithNewQuotes(player, aeternalis.getId(), plan, sourceId, stock, serverTasks);
                inventory.setItem(0, ItemStack.EMPTY);
                inventory.setItem(2, new ItemStack(Items.BLAZE_POWDER, 8));
                MaterialSources.invalidateFor(player);
                stock.set(DeepPlanningFixture.paidOffer(sourceId, Items.BLAZE_POWDER, 32));
                long maximumGeneration = CraftPlanningRuntime.planRequests().begin(playerId);
                checkMaximumWithQuotes(player, aeternalis.getId(), sourceId, serverTasks, maximumGeneration);
                sources.verify(() -> RegisteredMaterialSources.capture(player, null, selection, Set.of(),
                        RSICraftingMaterialSources.Phase.PLAN,
                        new RSICraftingMaterialSources.Plan(aeternalis.getId(), maximumGeneration), null));
                var lossGeneration = CraftPlanningRuntime.planRequests().begin(playerId);
                quoteLossGeneration.set(lossGeneration);
                checkMaximumAfterQuoteLoss(player, aeternalis.getId(), serverTasks, lossGeneration);
            }
        } finally {
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(previous);
            CraftPlanningRuntime.removePlayer(playerId);
            try (var mods = mockStatic(ModList.class)) {
                mods.when(ModList::get).thenReturn(mock(ModList.class));
                RecipeIndex.invalidate();
            }
        }
    }

    @Test
    void quotedPreviewPublishesPureAllocationsAndRejectsRepricedConfirmation() throws Exception {
        var id = ResourceLocation.parse("test:quoted_preview");
        var source = ResourceLocation.parse("test:quoted_provider");
        var recipe = new ShapelessRecipe(id, "", CraftingBookCategory.MISC, new ItemStack(Items.DIAMOND),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.GOLD_INGOT)));
        var player = mock(ServerPlayer.class);
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var manager = mock(RecipeManager.class);
        var playerId = UUID.randomUUID();
        var serverTasks = new LinkedBlockingQueue<Runnable>();
        var quote = new AtomicReference<>(DeepPlanningFixture.sharedOffers(source, 10, 1,
                Items.IRON_INGOT, Items.GOLD_INGOT));
        var selection = PlanningPreferences.empty().materialSources();
        var response = new AtomicReference<PlanResponse>();
        var snapshot = new AtomicReference<PlanningSnapshot>();
        var sink = mock(CraftPlanResultDispatcher.Sink.class);
        doAnswer(call -> {
            response.set(call.getArgument(0));
            snapshot.set(call.getArgument(1));
            return null;
        }).when(sink).success(any(PlanResponse.class), any(PlanningSnapshot.class));
        doReturn(List.of(recipe)).when(manager).getRecipes();
        doReturn(Optional.of(recipe)).when(manager).byKey(id);
        var serverField = ServerPlayer.class.getField("server");
        serverField.setAccessible(true);
        serverField.set(player, server);
        when(player.getUUID()).thenReturn(playerId);
        when(player.getGameProfile()).thenReturn(new GameProfile(playerId, "quote_test"));
        when(player.getInventory()).thenReturn(new Inventory(player));
        when(player.getServer()).thenReturn(server);
        when(player.level()).thenReturn(level);
        when(player.serverLevel()).thenReturn(level);
        when(player.blockPosition()).thenReturn(BlockPos.ZERO);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.getServer()).thenReturn(server);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(server.isSameThread()).thenReturn(true);
        doAnswer(call -> { serverTasks.add(call.getArgument(0)); return null; }).when(server).execute(any(Runnable.class));
        doAnswer(call -> { serverTasks.add(call.getArgument(0)); return null; }).when(server).tell(any());
        boolean previous = RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.get();
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var mods = mockStatic(ModList.class);
             var bindings = mockStatic(AltarBindingRegistry.class);
             var favorites = mockStatic(MachineFavoritesSavedData.class);
             var sources = mockStatic(RegisteredMaterialSources.class, CALLS_REAL_METHODS)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            mods.when(ModList::get).thenReturn(mock(ModList.class));
            favorites.when(() -> MachineFavoritesSavedData.get(player.server))
                    .thenReturn(mock(MachineFavoritesSavedData.class));
            sources.when(() -> RegisteredMaterialSources.hasEnabled(selection)).thenReturn(true);
            sources.when(() -> RegisteredMaterialSources.capture(eq(player), isNull(), eq(selection),
                    anySet(), any(RSICraftingMaterialSources.Phase.class), any(RSICraftingMaterialSources.Plan.class),
                    isNull())).thenAnswer(call -> quote.get());
            RecipeIndex.warmUpBlocking(level);
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(false);
            long generation = CraftPlanningRuntime.planRequests().begin(playerId);
            CraftPlanningApplicationService.tryBuildPlan(player, id, Map.of(), null, null, 2, null, null,
                    1, generation, null, null, false, false, sink, null, Map.of(), null, PlanningPreferences.empty());
            runPlanningUntil(player, serverTasks, () -> response.get() != null);
            var plan = response.get();
            assertTrue(plan.canConfirmExecution());
            assertTrue(snapshot.get().extensionPlanning());
            assertEquals(Map.of(source, 4L), quotedQuantities(plan));
            CraftPlanningRuntime.planCache().retainForRequest(playerId, 1, snapshot.get());
            CraftPlanningRuntime.planCache().retainForRequest(playerId, 2, snapshot.get());
            var confirmed = CraftPlanningApplicationService.findValidatedExecutionPlan(player, id, Map.of(), 2,
                    plan.targetResult(), ModType.GENERIC, null, null, null, Map.of(), 1);
            assertFalse(confirmed.rejected());
            assertNotNull(confirmed.entry());
            assertNotNull(confirmed.entry().purePlan());
            quote.set(DeepPlanningFixture.sharedOffers(source, 10, 2, Items.IRON_INGOT, Items.GOLD_INGOT));
            var repriced = CraftPlanningApplicationService.findValidatedExecutionPlan(player, id, Map.of(), 2,
                    plan.targetResult(), ModType.GENERIC, null, null, null, Map.of(), 2);
            assertEquals(RegisteredMaterialSources.QUOTE_CHANGED, repriced.rejectionKey());

            // 回调已到服务端队列后取消或更换配方代际，旧报价均不能发布。
            for (boolean cancel : List.of(true, false)) {
                long nextGeneration = CraftPlanningRuntime.planRequests().begin(playerId);
                var discarded = mock(CraftPlanResultDispatcher.Sink.class);
                CraftPlanningApplicationService.tryBuildPlan(player, id, Map.of(), null, null, 3, null, null,
                        3, nextGeneration, null, null, false, false, discarded, null, Map.of(), null,
                        PlanningPreferences.empty());
                var callback = serverTasks.poll(5, TimeUnit.SECONDS);
                assertNotNull(callback);
                if (cancel) CraftPlanningRuntime.planRequests().cancel(playerId, nextGeneration);
                else CraftPlanningRevision.bump();
                callback.run();
                if (cancel) {
                    var notifyCancellation = serverTasks.poll(5, TimeUnit.SECONDS);
                    if (notifyCancellation != null) notifyCancellation.run();
                }
                verifyNoInteractions(discarded);
                assertEquals(0, CraftPlanningRuntime.typedPreviewRequests().size());
            }
        } finally {
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(previous);
            CraftPlanningRuntime.removePlayer(playerId);
            try (var mods = mockStatic(ModList.class)) {
                mods.when(ModList::get).thenReturn(mock(ModList.class));
                RecipeIndex.invalidate();
            }
        }
    }

    private static void checkMaximumAfterQuoteLoss(
            ServerPlayer player, ResourceLocation recipeId, LinkedBlockingQueue<Runnable> serverTasks,
            long generation) throws InterruptedException {
        var selection = PlanningPreferences.empty().materialSources();
        var maximum = new AtomicReference<PlanResponse>();
        try (var publisher = mockStatic(PlanResponsePublisher.class)) {
            publisher.when(() -> PlanResponsePublisher.send(eq(player), any(PlanResponse.class),
                    eq(7L), eq(generation), eq(selection))).thenAnswer(call -> {
                        maximum.set(call.getArgument(1));
                        return null;
                    });
            CraftMaxCraftableSearchService.start(player, new CraftMaxCraftableSearchService.Request(recipeId, Map.of(),
                    null, null, null, null, 7L, null, Map.of(), PlanningPreferences.empty(), false), generation);
            runPlanningUntil(player, serverTasks, () -> maximum.get() != null);
        }
        assertEquals(2, maximum.get().repeatCount(),
                "the old maximum is no longer feasible; published plan outcome: " + maximum.get().outcome());
        assertTrue(maximum.get().canConfirmExecution());
    }

    private static void checkPreviewWithNewQuotes(
            ServerPlayer player, ResourceLocation recipeId, PlanResponse previous, ResourceLocation sourceId,
            AtomicReference<RegisteredMaterialSources.StockSnapshot> stock,
            LinkedBlockingQueue<Runnable> serverTasks) throws InterruptedException {
        var unrelated = mock(CraftPlanResultDispatcher.Sink.class);
        stock.set(DeepPlanningFixture.paidOffer(sourceId, Items.GOLD_INGOT, 4));
        CraftPlanningApplicationService.tryBuildPlan(player, recipeId, Map.of(), null, null, 1, null, null, 3,
                CraftPlanningRuntime.planRequests().begin(player.getUUID()), null, null, false, false,
                unrelated, null, Map.of(), null, PlanningPreferences.empty());
        verify(unrelated).success(same(previous), any(PlanningSnapshot.class));

        stock.set(DeepPlanningFixture.paidOffer(sourceId, Items.BLAZE_POWDER, 4));
        var updated = new AtomicReference<PlanResponse>();
        var newPlan = mock(CraftPlanResultDispatcher.Sink.class);
        doAnswer(call -> { updated.set(call.getArgument(0)); return null; })
                .when(newPlan).success(any(PlanResponse.class), any(PlanningSnapshot.class));
        CraftPlanningApplicationService.tryBuildPlan(player, recipeId, Map.of(), null, null, 1, null, null, 4,
                CraftPlanningRuntime.planRequests().begin(player.getUUID()), null, null, false, false,
                newPlan, null, Map.of(), null, PlanningPreferences.empty());
        runPlanningUntil(player, serverTasks, () -> updated.get() != null);
        assertTrue(updated.get().canConfirmExecution());
        assertEquals(List.of(recipeId), updated.get().steps().stream().map(step -> step.recipeId()).toList());
        assertEquals(Map.of(sourceId, 4L), quotedQuantities(updated.get()));
    }

    private static void checkMaximumWithQuotes(
            ServerPlayer player, ResourceLocation recipeId, ResourceLocation sourceId,
            LinkedBlockingQueue<Runnable> serverTasks, long generation) throws InterruptedException {
        var selection = PlanningPreferences.empty().materialSources();
        var maximum = new AtomicReference<PlanResponse>();
        try (var publisher = mockStatic(PlanResponsePublisher.class)) {
            publisher.when(() -> PlanResponsePublisher.send(eq(player), any(PlanResponse.class),
                    eq(5L), eq(generation), eq(selection))).thenAnswer(call -> {
                        maximum.set(call.getArgument(1));
                        return null;
                    });
            CraftMaxCraftableSearchService.start(player, new CraftMaxCraftableSearchService.Request(recipeId, Map.of(),
                    null, null, null, null, 5L, null, Map.of(), PlanningPreferences.empty(), false), generation);
            runPlanningUntil(player, serverTasks, () -> maximum.get() != null);
        }
        assertTrue(maximum.get().canConfirmExecution());
        assertEquals(10, maximum.get().repeatCount());
        assertEquals(Map.of(sourceId, 32L), quotedQuantities(maximum.get()));

        var manual = new AtomicReference<PlanResponse>();
        var sink = mock(CraftPlanResultDispatcher.Sink.class);
        doAnswer(call -> { manual.set(call.getArgument(0)); return null; })
                .when(sink).success(any(PlanResponse.class), any(PlanningSnapshot.class));
        CraftPlanningApplicationService.tryBuildPlan(player, recipeId, Map.of(), null, null, 10, null, null, 6,
                CraftPlanningRuntime.planRequests().begin(player.getUUID()), null, null, false, false,
                sink, null, Map.of(), null, PlanningPreferences.empty());
        runPlanningUntil(player, serverTasks, () -> manual.get() != null);
        assertTrue(manual.get().canConfirmExecution());
        assertEquals(10, manual.get().repeatCount());
        assertEquals(quotedQuantities(maximum.get()), quotedQuantities(manual.get()));
    }

    private static Map<ResourceLocation, Long> quotedQuantities(PlanResponse plan) {
        Map<ResourceLocation, Long> allocated = new HashMap<>();
        plan.graph().visitExtensionAllocations((source, stack, count) -> allocated.merge(source, count, Long::sum));
        return allocated;
    }

    private static void runPlanningUntil(ServerPlayer player, LinkedBlockingQueue<Runnable> serverTasks,
                                         BooleanSupplier completed) throws InterruptedException {
        var queue = CraftPlanningRuntime.typedPreviewRequests();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!completed.getAsBoolean() && System.nanoTime() < deadline) {
            queue.run(1, System.nanoTime(), -1, request -> request.playerId().equals(player.getUUID()));
            var callback = serverTasks.poll(queue.size() > 0 ? 0 : 10, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        assertTrue(completed.getAsBoolean(), "planning should publish a completed response");
    }

    private static ShapelessRecipe fuelRecipe(String id, Item input, Item output) {
        Ingredient fuel = Ingredient.of(input);
        return new ShapelessRecipe(new ResourceLocation("projecte", id), "", CraftingBookCategory.MISC,
                new ItemStack(output), NonNullList.of(Ingredient.EMPTY,
                Ingredient.of(Items.NETHER_STAR), fuel, fuel, fuel, fuel)) {
            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingContainer container) {
                NonNullList<ItemStack> remaining = NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
                for (int slot = 0; slot < container.getContainerSize(); slot++) {
                    if (container.getItem(slot).is(Items.NETHER_STAR)) {
                        remaining.set(slot, container.getItem(slot).copyWithCount(1));
                    }
                }
                return remaining;
            }
        };
    }

    @Test
    void frozenPlanReportsBindingFailureOnlyWhenAllMissingDemandsRequireBlockedOutputs() {
        var blocked = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("test:blocked"), "");
        var raw = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("test:raw"), "");
        var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 7L, new ResourceLocation("test:target"),
                Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "network", "binding",
                Set.of(blocked.itemId()), false);
        var inspection = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.MISSING_MATERIALS,
                2, blocked, false);
        for (var demands : List.of(List.of(new ImmutableRecipeGraph.IngredientRef(List.of(blocked), 1)),
                List.of(new ImmutableRecipeGraph.IngredientRef(List.of(blocked, raw), 1)),
                List.of(new ImmutableRecipeGraph.IngredientRef(List.of(blocked), 1),
                        new ImmutableRecipeGraph.IngredientRef(List.of(raw), 1)))) {
            var result = new PureRecipePlanner.Result(false, List.of(), demands, Map.of());
            var decision = CraftPlanDecisionRules.assessFrozenPlan(snapshot, true, inspection, result);
            assertEquals(demands.size() == 1 && demands.get(0).alternatives().size() == 1
                    ? FrozenPlanAssessment.BINDING_BLOCKED_DEPENDENCY : FrozenPlanAssessment.PROVEN_INFEASIBLE, decision);
        }
    }

    @Test
    void absentBiomancyNeverLoadsItsOptionalRecipeResolver() {
        try (MockedStatic<ModList> modList = mockStatic(ModList.class)) {
            ModList loadedMods = mock(ModList.class);
            modList.when(ModList::get).thenReturn(loadedMods);
            when(loadedMods.isLoaded(ModIds.BIOMANCY)).thenReturn(false);

            var level = mock(ServerLevel.class);
            when(level.getRecipeManager()).thenReturn(mock(RecipeManager.class));
            assertNull(CraftRecipeResolver.resolve(level, new ResourceLocation("test", "display_recipe")));
        }
    }

    @Test
    void backgroundSmithingPlanRetainsGenericSmithingTerminalSemantics() {
        ResourceLocation recipeId = new ResourceLocation("test", "background_smithing");

        ResolutionStep step =
                CraftTerminalSteps.backgroundPhysicalTerminalStep(
                        recipeId, ModType.byId("smithing"), true, 4);

        assertEquals(ModType.GENERIC, step.modType());
        assertEquals(new ResourceLocation("minecraft", "smithing"), step.recipeTypeId());
        assertFalse(step.inferMode());
        assertEquals(4, step.executions());
    }

    @ParameterizedTest
    @EnumSource(TerminalMode.class)
    void pureMaterialPrefixPreservesSelectedTerminalQuantityAndSettlement(TerminalMode mode) {
        var id = ResourceLocation.parse("test:selected_terminal");
        var output = new ItemStack(Items.DIAMOND);
        var recipe = mock(Recipe.class);
        var handler = mock(ModRecipeHandler.class);
        when(handler.terminalMode(recipe)).thenReturn(mode);
        when(handler.hasStructuredOutputContract(recipe)).thenReturn(true);
        when(handler.getDeclaredOutputs(recipe, RegistryAccess.EMPTY)).thenReturn(List.of(
                RecipeOutputSpec.item(MaterialKey.of(output), 1, 0, 1, OutputKind.PRIMARY,
                        OutputProbability.probabilistic(0.25, 16, "test:terminal"), false, null)));
        var level = mock(ServerLevel.class);
        var manager = mock(RecipeManager.class);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        doReturn(Optional.of(recipe)).when(manager).byKey(id);
        var raw = ImmutableRecipeGraphProjector.material(new ItemStack(Items.IRON_INGOT), true);
        var middle = ImmutableRecipeGraphProjector.material(new ItemStack(Items.GOLD_INGOT), true);
        var supplied = ImmutableRecipeGraphProjector.material(new ItemStack(Items.EMERALD), true);
        var first = new ImmutableRecipeGraph.RecipeNode(ResourceLocation.parse("test:prefix_one"),
                middle, 1L, List.of(new ImmutableRecipeGraph.IngredientRef(List.of(raw), 1L)));
        var second = new ImmutableRecipeGraph.RecipeNode(ResourceLocation.parse("test:prefix_two"),
                supplied, 1L, List.of(new ImmutableRecipeGraph.IngredientRef(List.of(middle), 1L)));
        var graph = new ImmutableRecipeGraph(Map.of(middle, List.of(first), supplied, List.of(second)));
        var available = Map.of(StackKey.of(new ItemStack(Items.IRON_INGOT), true), 3L);
        var stock = ImmutableRecipeGraphProjector.projectAvailability(available);
        var result = PureRecipePlanner.resolve(graph, stock,
                List.of(new ImmutableRecipeGraph.IngredientRef(List.of(supplied), 3L)), 100);
        assertTrue(result.feasible());
        assertFalse(PureRecipePlanner.resolve(graph, stock, List.of(new ImmutableRecipeGraph.IngredientRef(
                List.of(ImmutableRecipeGraphProjector.material(output, true)), 1L)), 100).feasible());
        var prefix = PurePlanGraphAdapter.toInputGraph(result, available,
                List.of(new ScaledIngredientSpec(Ingredient.of(Items.EMERALD), 3L, InputConsumption.consumed())));

        try (var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
            handlers.when(() -> ModRecipeHandlers.claimFor(recipe))
                    .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
            var step = CraftTerminalSteps.selectedTerminalStep(id, ModType.GENERIC, false, 3, mode, output);
            var execution = CraftTerminalSteps.composeEquivalentTerminalGraph(prefix, step, output, level);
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

        SmithingTransformRecipe smithing = new SmithingTransformRecipe(
                new ResourceLocation("test", "smithing_gate"),
                Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                Ingredient.of(Items.DIAMOND_CHESTPLATE),
                Ingredient.of(Items.NETHERITE_INGOT),
                new ItemStack(Items.NETHERITE_CHESTPLATE));
        assertTrue(CraftExecutionPolicy.requiresBoundMachine(smithing, ModType.GENERIC));

        ShapelessRecipe customCrafting = new ShapelessRecipe(
                new ResourceLocation("slashblade", "custom_crafting_gate"), "",
                net.minecraft.world.item.crafting.CraftingBookCategory.MISC,
                new ItemStack(Items.DIAMOND),
                net.minecraft.core.NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.STICK)));
        assertFalse(CraftExecutionPolicy.requiresBoundMachine(customCrafting, ModType.CUSTOM_GUI));
    }

    @Test
    void pureCraftingStepRetainsSameOutputMachineRecipeAsAlternative() {
        ShapelessRecipe crafting = new ShapelessRecipe(
                new ResourceLocation("goety", "magic_emerald_craft"), "",
                net.minecraft.world.item.crafting.CraftingBookCategory.MISC,
                new ItemStack(Items.EMERALD),
                net.minecraft.core.NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.LAPIS_LAZULI)));
        ShapelessRecipe infuser = new ShapelessRecipe(
                new ResourceLocation("goety", "magic_emerald"), "",
                net.minecraft.world.item.crafting.CraftingBookCategory.MISC,
                new ItemStack(Items.EMERALD),
                net.minecraft.core.NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.REDSTONE)));
        ResourceLocation craftingType = new ResourceLocation("minecraft", "crafting");
        var step = new ResolutionStep(crafting.getId(), ModType.GENERIC,
                craftingType, List.of(), List.of(), false, 1, null, null);
        Map<net.minecraft.world.item.Item, List<RecipeCatalogEntry>> index = Map.of(
                Items.EMERALD, List.of(
                        new RecipeCatalogEntry(crafting, ModType.GENERIC, craftingType),
                        new RecipeCatalogEntry(infuser, ModType.CUSTOM_GUI, craftingType)));

        var enriched = CraftDisplayMaterials.attachIndexedAlternatives(
                List.of(step), index, net.minecraft.core.RegistryAccess.EMPTY);

        assertEquals(List.of(infuser.getId()), enriched.get(0).alternativeIds());
        assertEquals(List.of(ModType.CUSTOM_GUI.id()), enriched.get(0).alternativeModTypes());
    }

    @Test
    void terminalInputGraphCoversWholeBatchWithoutScalingCatalysts() {
        List<ScaledIngredientSpec> scaled = CraftIngredientPlanMath.scaleIngredientSpecs(List.of(
                new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1, DemandRole.CONSUMED),
                new IngredientSpec(Ingredient.of(Items.BUCKET), 1, DemandRole.CATALYST)), 6);

        assertEquals(6, scaled.get(0).count());
        assertEquals(DemandRole.CONSUMED, scaled.get(0).role());
        assertEquals(1, scaled.get(1).count());
        assertEquals(DemandRole.CATALYST, scaled.get(1).role());
    }

    @Test
    void selfAmplifyingTerminalScalesCostsButKeepsOneSeed() {
        ItemStack output = new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 2);
        List<ScaledIngredientSpec> scaled =
                CraftIngredientPlanMath.scaleTerminalIngredientSpecs(List.of(
                new IngredientSpec(Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 1),
                new IngredientSpec(Ingredient.of(Items.DIAMOND), 7),
                new IngredientSpec(Ingredient.of(Items.NETHERRACK), 1)), output, 6);

        assertEquals(1, scaled.get(0).count());
        assertEquals(42, scaled.get(1).count());
        assertEquals(6, scaled.get(2).count());
    }

    @Test
    void selfAmplifyingTerminalCannotBypassTheSeedChainPlanner() {
        ItemStack template = new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 2);
        List<ScaledIngredientSpec> templateSpecs =
                CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                List.of(
                        new IngredientSpec(
                                Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), 1),
                        new IngredientSpec(Ingredient.of(Items.DIAMOND), 7),
                        new IngredientSpec(Ingredient.of(Items.NETHERRACK), 1)),
                template, 1024);
        assertFalse(CraftIngredientPlanMath.useDirectTerminalPlan(
                new DirectMaterialAllocator.Result(true, List.of(), -1, 0),
                templateSpecs, template));

        ItemStack planks = new ItemStack(Items.OAK_PLANKS, 4);
        List<ScaledIngredientSpec> ordinarySpecs =
                CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                List.of(new IngredientSpec(Ingredient.of(Items.OAK_LOG), 1)), planks, 16);
        assertTrue(CraftIngredientPlanMath.useDirectTerminalPlan(
                new DirectMaterialAllocator.Result(true, List.of(), -1, 0),
                ordinarySpecs, planks));
    }

    @Test
    void directTerminalInputGraphPreservesPreviewAllocationsForExecution() {
        List<ScaledIngredientSpec> specs = List.of(
                ScaledIngredientSpec.of(
                        new IngredientSpec(Ingredient.of(Items.DIAMOND), 1),
                        2));
        DirectMaterialAllocator.Result allocation = DirectMaterialAllocator.allocateScaled(
                specs,
                Map.of(new StackKey(Items.DIAMOND, null), 2L));

        CraftPlanGraph graph = CraftIngredientPlanMath.directTerminalInputGraph(
                specs, allocation);

        assertEquals(1, graph.rootDemands().size());
        assertEquals(2L, graph.rootDemands().get(0).quantity());
        assertEquals(2L, graph.rootDemands().get(0).allocations().stream()
                .mapToLong(RootAllocation::quantity)
                .sum());
        assertTrue(graph.nodes().isEmpty());
        assertTrue(graph.unresolvedDemands().isEmpty());
        assertTrue(CraftTerminalSteps.canComposeEquivalentTerminalGraph(
                graph, List.of(), List.of()));
        assertFalse(CraftTerminalSteps.canComposeEquivalentTerminalGraph(
                graph, List.of(), List.of("minecraft:diamond")));
    }

    @Test
    void directTerminalInputGraphComposesOnlyThePreviewedTerminalNode() {
        ItemStack output = new ItemStack(Items.DIAMOND);
        List<ScaledIngredientSpec> specs = List.of(
                ScaledIngredientSpec.of(
                        new IngredientSpec(Ingredient.of(Items.COAL), 1),
                        1));
        DirectMaterialAllocator.Result allocation = DirectMaterialAllocator.allocateScaled(
                specs,
                Map.of(new StackKey(Items.COAL, null), 1L));
        CraftPlanGraph inputGraph = CraftIngredientPlanMath.directTerminalInputGraph(
                specs, allocation);
        ResolutionStep terminal = new ResolutionStep(
                new ResourceLocation("test", "direct_terminal"), ModType.GENERIC,
                new ResourceLocation("minecraft", "crafting"),
                List.of(), List.of(), false, 1);

        CraftPlanGraph complete = TerminalGraphComposer.compose(
                inputGraph,
                terminal,
                List.of(TerminalGraphComposer.TerminalOutput.item(
                        MaterialKey.of(output),
                        output.getCount(),
                        OutputKind.PRIMARY,
                        OutputProbability.guaranteed(),
                        false)));

        assertEquals(1, complete.nodes().size());
        assertEquals(terminal.recipeId(), complete.nodes().get(0).recipeId());
        assertEquals(List.of(terminal.recipeId()), complete.nodes().stream()
                .map(CraftNode::recipeId)
                .toList());
    }

    @Test
    void shapedDisplayKeepsCatalystRoleAlignedAcrossEmptySlots() {
        List<Ingredient> displayed = List.of(
                Ingredient.EMPTY, Ingredient.of(Items.DIAMOND), Ingredient.of(Items.IRON_INGOT));
        List<IngredientSpec> specs = List.of(
                IngredientSpec.EMPTY,
                new IngredientSpec(Ingredient.of(Items.DIAMOND), 1, DemandRole.CATALYST),
                new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1, DemandRole.CONSUMED));

        assertEquals(List.of(DemandRole.CONSUMED, DemandRole.CATALYST, DemandRole.CONSUMED),
                CraftIngredientPlanMath.alignInputRoles(displayed, specs));
    }

    @Test
    void bulkIngredientConsumptionScalesWithVariantsNotRepeatCount() {
        Map<net.minecraft.world.item.Item, Long> available = new HashMap<>();
        available.put(Items.DIAMOND, 1024L);

        Map<net.minecraft.world.item.Item, Long> consumed =
                CraftIngredientPlanMath.consumeIngredientCountInPlace(
                        Ingredient.of(Items.DIAMOND), 1024, available);

        assertEquals(Map.of(Items.DIAMOND, 1024L), consumed);
        assertEquals(0, available.get(Items.DIAMOND));
    }

    @Test
    void anyNbtShortageRemainsARealMaterialShortage() {
        var demand = new ImmutableRecipeGraph.IngredientRef(List.of(
                new ImmutableRecipeGraph.MaterialRef(
                        new ResourceLocation("minecraft", "diamond_sword"), "")),
                1, ImmutableRecipeGraph.NbtMatchMode.ANY);
        Map<StackKey, Integer> available = Map.of(
                new StackKey(Items.DIAMOND_SWORD, "{Damage:7}"), 1);

        assertFalse(CraftPlanDecisionRules.hasPureNbtMismatch(List.of(demand), available));
    }

    @Test
    void exactNbtShortageIsReportedOnlyWhenSameItemStockIsSufficient() {
        var demand = new ImmutableRecipeGraph.IngredientRef(List.of(
                new ImmutableRecipeGraph.MaterialRef(
                        new ResourceLocation("minecraft", "diamond_sword"), "{Damage:0}")),
                2, ImmutableRecipeGraph.NbtMatchMode.EXACT);

        assertTrue(CraftPlanDecisionRules.hasPureNbtMismatch(List.of(demand), Map.of(
                new StackKey(Items.DIAMOND_SWORD, "{Damage:7}"), 2)));
        assertFalse(CraftPlanDecisionRules.hasPureNbtMismatch(List.of(demand), Map.of(
                new StackKey(Items.DIAMOND_SWORD, "{Damage:7}"), 1)));
    }

    @Test
    void unboundMachineRecipesAreRemovedWithoutHidingUsableAlternatives() {
        var output = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("minecraft", "diamond"), "");
        var input = new ImmutableRecipeGraph.IngredientRef(List.of(
                new ImmutableRecipeGraph.MaterialRef(
                        new ResourceLocation("minecraft", "coal"), "")), 1);
        var unbound = new ImmutableRecipeGraph.RecipeNode(
                new ResourceLocation("test", "unbound"), output, 1, List.of(input),
                "test_machine", new ResourceLocation("test", "machine"));
        var crafting = new ImmutableRecipeGraph.RecipeNode(
                new ResourceLocation("test", "crafting"), output, 1, List.of(input));

        var withAlternative = CraftPlanningApplicationService.filterRecipeGraph(
                new ImmutableRecipeGraph(Map.of(output, List.of(unbound, crafting))),
                node -> !"test_machine".equals(node.modTypeId()));
        assertEquals(List.of(crafting), withAlternative.graph().recipesByOutput().get(output));
        assertTrue(withAlternative.blockedOutputIds().isEmpty());

        var onlyUnbound = CraftPlanningApplicationService.filterRecipeGraph(
                new ImmutableRecipeGraph(Map.of(output, List.of(unbound))), node -> false);
        assertFalse(onlyUnbound.graph().recipesByOutput().containsKey(output));
        assertEquals(java.util.Set.of(output.itemId()), onlyUnbound.blockedOutputIds());
        assertTrue(CraftPlanDecisionRules.missingTouchesBlockedOutput(
                List.of(new ImmutableRecipeGraph.IngredientRef(List.of(output), 1)),
                onlyUnbound.blockedOutputIds()));
    }

    @Test
    void runtimeUnavailableRecipesAreRemovedWithoutBeingReportedAsUnboundMachines() {
        var output = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("minecraft", "diamond"), "");
        var input = new ImmutableRecipeGraph.IngredientRef(List.of(
                new ImmutableRecipeGraph.MaterialRef(
                        new ResourceLocation("minecraft", "coal"), "")), 1);
        var unavailableVirtual = new ImmutableRecipeGraph.RecipeNode(
                new ResourceLocation("test", "virtual"), output, 1, List.of(input),
                "test_virtual", new ResourceLocation("test", "virtual"));

        var filtered = CraftPlanningApplicationService.filterRecipeGraph(
                new ImmutableRecipeGraph(Map.of(output, List.of(unavailableVirtual))),
                node -> false, node -> false);

        assertFalse(filtered.graph().recipesByOutput().containsKey(output));
        assertTrue(filtered.blockedOutputIds().isEmpty());
    }

    @Test
    void combinedRecipeFilterEvaluatesMachineStateOnlyAfterRuntimeState() {
        var output = new ImmutableRecipeGraph.MaterialRef(
                new ResourceLocation("minecraft", "diamond"), "");
        var input = new ImmutableRecipeGraph.IngredientRef(List.of(
                new ImmutableRecipeGraph.MaterialRef(
                        new ResourceLocation("minecraft", "coal"), "")), 1);
        var runtimeRejected = new ImmutableRecipeGraph.RecipeNode(
                new ResourceLocation("test", "runtime_rejected"), output, 1, List.of(input));
        var usable = new ImmutableRecipeGraph.RecipeNode(
                new ResourceLocation("test", "usable"), output, 1, List.of(input));
        AtomicInteger runtimeChecks = new AtomicInteger();
        AtomicInteger machineChecks = new AtomicInteger();

        var filtered = CraftPlanningApplicationService.filterRecipeGraph(
                new ImmutableRecipeGraph(Map.of(output, List.of(runtimeRejected, usable))),
                node -> {
                    runtimeChecks.incrementAndGet();
                    return node != runtimeRejected;
                }, node -> {
                    machineChecks.incrementAndGet();
                    return true;
                });

        assertEquals(2, runtimeChecks.get());
        assertEquals(1, machineChecks.get());
        assertEquals(List.of(usable), filtered.graph().recipesByOutput().get(output));
        assertTrue(filtered.blockedOutputIds().isEmpty());
    }

    @Test
    void boundedPlannerLogSummaryDoesNotSerializeNbtAlternatives() {
        var item = new ResourceLocation("minecraft", "iron_chestplate");
        List<ImmutableRecipeGraph.MaterialRef> alternatives = new java.util.ArrayList<>();
        for (int index = 0; index < 100; index++) {
            alternatives.add(new ImmutableRecipeGraph.MaterialRef(item,
                    "{display:{Name:\"variant-" + index + "\"}}"));
        }
        var demand = new ImmutableRecipeGraph.IngredientRef(alternatives, 7,
                ImmutableRecipeGraph.NbtMatchMode.ANY);

        String summary = CraftPlanDecisionRules.summarizePureDemands(List.of(demand));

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
        GenericCraftPacket original = new GenericCraftPacket(
                new ResourceLocation("test", "player_output"), false, Map.of(),
                null, null, 1, false, null, new ItemStack(Items.DIAMOND),
                42L, OutputDestination.PLAYER_INVENTORY);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        original.encode(buffer);
        GenericCraftPacket decoded = GenericCraftPacket.decode(buffer);

        assertEquals(OutputDestination.PLAYER_INVENTORY, decoded.outputDestination());
    }
    @Test
    void lockedPreviewConfirmationAndDirectExecutionUseTheSameVariant() throws Exception {
        var recipeId = ResourceLocation.parse("test:locked_crafting");
        var input = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
        var output = new ItemStack(Items.STICK);
        var recipe = new ShapelessRecipe(recipeId, "", CraftingBookCategory.MISC, output,
                NonNullList.of(Ingredient.EMPTY, input));
        var producer = new ShapelessRecipe(ResourceLocation.parse("test:locked_planks"), "",
                CraftingBookCategory.MISC, new ItemStack(Items.OAK_PLANKS),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.OAK_LOG)));
        var locks = Map.of(MaterialLocks.key(recipeId, input), new ItemStack(Items.OAK_PLANKS));
        var manager = mock(RecipeManager.class);
        doReturn(List.of(recipe, producer)).when(manager).getRecipes();
        doReturn(Optional.of(recipe)).when(manager).byKey(recipeId);
        doReturn(Optional.of(producer)).when(manager).byKey(producer.getId());
        var server = mock(MinecraftServer.class);
        var level = mock(ServerLevel.class);
        var player = mock(ServerPlayer.class);
        var playerId = UUID.randomUUID();
        var inventory = new Inventory(player);
        inventory.setItem(0, new ItemStack(Items.OAK_LOG));
        inventory.setItem(1, new ItemStack(Items.BIRCH_PLANKS, 8));
        var callbacks = new LinkedBlockingQueue<Runnable>();
        when(server.isSameThread()).thenReturn(true);
        when(level.getServer()).thenReturn(server);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(player.getUUID()).thenReturn(playerId);
        when(player.getGameProfile()).thenReturn(new GameProfile(playerId, "locked_crafting"));
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(player.getInventory()).thenReturn(inventory);
        when(player.blockPosition()).thenReturn(BlockPos.ZERO);
        var serverField = ServerPlayer.class.getField("server");
        serverField.setAccessible(true);
        serverField.set(player, server);
        doAnswer(call -> { callbacks.add(call.getArgument(0)); return null; }).when(server).execute(any(Runnable.class));
        doAnswer(call -> { callbacks.add(call.getArgument(0)); return null; }).when(server).tell(any());
        boolean previous = RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.get();
        var sink = mock(CraftPlanResultDispatcher.Sink.class);
        var preview = new AtomicReference<PlanResponse>();
        var snapshot = new AtomicReference<PlanningSnapshot>();
        var launched = new AtomicReference<CraftPlanGraph>();
        doAnswer(call -> {
            preview.set(call.getArgument(0));
            snapshot.set(call.getArgument(1));
            return null;
        }).when(sink).success(any(PlanResponse.class), any(PlanningSnapshot.class));
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var mods = mockStatic(ModList.class);
             var bindings = mockStatic(AltarBindingRegistry.class);
             var favorites = mockStatic(MachineFavoritesSavedData.class);
             var legacyRoute = mockStatic(CraftExecutionRequestService.class);
             var execution = mockStatic(CraftExecutionService.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            mods.when(ModList::get).thenReturn(mock(ModList.class));
            favorites.when(() -> MachineFavoritesSavedData.get(server)).thenReturn(mock(MachineFavoritesSavedData.class));
            execution.when(() -> CraftExecutionService.launchGraph(eq(player), isNull(), any(CraftPlanGraph.class),
                    eq(recipeId), isNull(), eq(output), eq(OutputDestination.PLAYER_INVENTORY), eq(MachineSelectionMode.AUTO),
                    isNull(), isNull(), eq(Map.of()), eq(locks), eq(0L), any())).thenAnswer(call -> {
                launched.set(call.getArgument(2));
                return null;
            });
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(false);
            RecipeIndex.warmUpBlocking(level);
            long requestId = 35L;
            CraftPlanningApplicationService.tryBuildPlan(player, recipeId, Map.of(), null, null, 1,
                    null, null, requestId, CraftPlanningRuntime.planRequests().begin(playerId),
                    null, null, false, false, sink, null, locks, null, PlanningPreferences.empty());
            runPlanningUntil(player, callbacks, () -> preview.get() != null);
            assertTrue(preview.get().canConfirmExecution());
            CraftPlanningRuntime.planCache().retainForRequest(playerId, requestId, snapshot.get());
            var confirmed = CraftPlanningApplicationService.findValidatedExecutionPlan(player, recipeId, Map.of(), 1,
                    preview.get().targetResult(), ModType.GENERIC, null, null, null, locks, requestId);
            assertFalse(confirmed.rejected());
            assertNotNull(confirmed.entry().purePlan());
            assertEquals(List.of(Items.OAK_LOG),
                    confirmed.entry().resolvedGraph().allocations().stream().map(a -> a.material().item()).toList());
            var frozen = confirmed.entry().snapshot().recipeGraph().recipesById().get(recipeId).inputs().get(0);
            assertEquals(List.of(ImmutableRecipeGraphProjector.material(new ItemStack(Items.OAK_PLANKS), true)),
                    frozen.alternatives());

            assertTrue(CraftPureExecutionPlanner.queue(player, recipe, recipeId, Map.of(), null, null, 1,
                    false, null, output, OutputDestination.PLAYER_INVENTORY, MachineSelectionMode.AUTO, null, null,
                    locks, PlanningPreferences.empty()));
            runPlanningUntil(player, callbacks, () -> launched.get() != null);
            assertEquals(List.of(Items.OAK_LOG, Items.OAK_PLANKS), launched.get().allocations().stream()
                    .map(a -> a.material().item()).toList());

            inventory.setItem(0, ItemStack.EMPTY);
            launched.set(null);
            assertTrue(CraftPureExecutionPlanner.queue(player, recipe, recipeId, Map.of(), null, null, 1,
                    false, null, output, OutputDestination.PLAYER_INVENTORY, MachineSelectionMode.AUTO, null, null,
                    locks, PlanningPreferences.empty()));
            var missing = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(missing);
            missing.run();
            assertNull(launched.get());
            // 无材料锁和存储网络时，普通工作台走纯图，优先消耗现有的白桦木板。
            inventory.setItem(0, new ItemStack(Items.OAK_LOG));
            execution.when(() -> CraftExecutionService.launchGraph(eq(player), isNull(), any(CraftPlanGraph.class),
                    eq(recipeId), isNull(), eq(output), eq(OutputDestination.PLAYER_INVENTORY), eq(MachineSelectionMode.AUTO),
                    isNull(), isNull(), eq(Map.of()), eq(Map.of()), eq(0L), any())).thenAnswer(call -> {
                launched.set(call.getArgument(2));
                return null;
            });
            assertTrue(CraftPureExecutionPlanner.queue(player, recipe, recipeId, Map.of(), null, null, 1,
                    false, null, output, OutputDestination.PLAYER_INVENTORY, MachineSelectionMode.AUTO, null, null,
                    Map.of(), PlanningPreferences.empty()));
            runPlanningUntil(player, callbacks, () -> launched.get() != null);
            assertEquals(List.of(Items.BIRCH_PLANKS), launched.get().allocations().stream()
                    .map(a -> a.material().item()).toList());
            legacyRoute.verifyNoInteractions();
        } finally {
            RSIntegrationConfig.REQUIRE_RS_NETWORK_FOR_RECIPE_TREE.set(previous);
            CraftPlanningRuntime.removePlayer(playerId);
            try (var mods = mockStatic(ModList.class)) {
                mods.when(ModList::get).thenReturn(mock(ModList.class));
                RecipeIndex.invalidate();
            }
        }
    }

}
