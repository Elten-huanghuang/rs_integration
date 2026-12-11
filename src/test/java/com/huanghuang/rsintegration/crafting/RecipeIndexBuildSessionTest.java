package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.carrot123.until_eternity.recipe.EndCraftingIngredient;
import com.carrot123.until_eternity.recipe.EndCraftingRecipe;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.mods.farmersdelight.FarmersDelightRSModule;
import com.huanghuang.rsintegration.mods.farmersdelight.FarmersDelightRecipeHandler;
import com.huanghuang.rsintegration.mods.farmersdelight.MinersDelightCopperPotSupport;
import com.huanghuang.rsintegration.mods.farmingforblockheads.MarketRecipeHandler;
import com.huanghuang.rsintegration.mods.farmingforblockheads.MarketRecipeWrapper;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronAlchemistBatchDelegate;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRSModule;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidUtil;
import net.minecraftforge.common.util.LazyOptional;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.crafting.planning.AsyncPlanningCoordinator;
import com.huanghuang.rsintegration.crafting.planning.AsyncPurePlanningService;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PurePlanningCoverage;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.mods.untileternity.EndCraftingRecipeHandler;
import com.huanghuang.rsintegration.mods.untileternity.UntilEternityRSModule;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.server.ServerLifecycleHooks;
import vectorwing.farmersdelight.common.crafting.CookingPotRecipe;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecipeIndexBuildSessionTest extends BootstrapTest {
    @Test
    void publishedMarketOfferCanPayForAnIntermediateRecipe() throws Exception {
        withServer((level, manager) -> {
            var output = new ItemStack(Items.WHEAT_SEEDS, 4);
            var price = new ItemStack(Items.EMERALD, 3);
            var market = new MarketRecipeWrapper(UUID.randomUUID(), output, price);
            var handler = new MarketRecipeHandler();
            var registry = new VirtualRecipeCatalogs();
            registry.register("market", 0, capture -> VirtualRecipeCatalogs.entries(
                    () -> List.of(market).iterator(), recipe -> capture.addDeterministicEntry(
                            new RecipeCatalogEntry(recipe, ModType.FARMINGFORBLOCKHEADS_MARKET,
                                    ResourceLocation.parse("farmingforblockheads:market")), output)));
            var seeds = ImmutableRecipeGraphProjector.material(output, true);
            var payment = ImmutableRecipeGraphProjector.material(price, true);
            try (var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
                handlers.when(() -> ModRecipeHandlers.claimFor(market))
                        .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
                var session = newSession(level, registry);
                assertTrue(session.advance(Long.MAX_VALUE));
                var result = RecipeIndex.finalizeBuild(session.input());
                assertTrue(RecipeIndex.publishBuildResult(session, result));
                assertSame(market, registry.published(level, market.getId()));
                var node = result.graph().recipesById().get(market.getId());
                assertNotNull(node);
                var parentOutput = ImmutableRecipeGraphProjector.material(new ItemStack(Items.BREAD), true);
                var parent = new RecipeNode(ResourceLocation.parse("test:market_parent"), parentOutput,
                        1, List.of(new IngredientRef(List.of(seeds), 4)));
                var graph = new ImmutableRecipeGraph(Map.of(seeds, List.of(node), parentOutput, List.of(parent)));
                var roots = List.of(new IngredientRef(List.of(parentOutput), 1));
                assertFalse(PureRecipePlanner.resolve(graph, Map.of(payment, 2L), roots, 32).feasible());
                assertTrue(PureRecipePlanner.resolve(graph, Map.of(payment, 3L), roots, 32).feasible());
            }
        });
    }

    @Test
    void malformedRecipeCannotPreventPublishingTheFollowingRecipe() throws Exception {
        withServer((level, manager) -> {
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            Recipe<?> broken = recipe("bad_type");
            when(broken.getType()).thenThrow(new IllegalArgumentException("坏配方类型"));
            Recipe<?> valid = recipe("valid_after_bad");
            var handler = mock(ModRecipeHandler.class);
            when(handler.modType(valid)).thenReturn(ModType.GENERIC);
            when(handler.getResultItem(valid, RegistryAccess.EMPTY)).thenReturn(new ItemStack(Items.APPLE));
            when(handler.indexPrimaryOutput(valid)).thenReturn(true);
            doReturn(List.of(broken, valid)).when(manager).getRecipes();
            try (var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
                handlers.when(() -> ModRecipeHandlers.claimFor(valid))
                        .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
                var session = newSession(level, new VirtualRecipeCatalogs());
                assertTrue(session.advance(Long.MAX_VALUE));
                assertEquals(1, session.skippedInvalid);
                assertTrue(RecipeIndex.publishBuildResult(session, RecipeIndex.finalizeBuild(session.input())));
                assertTrue(RecipeIndex.get(level).getOrDefault(Items.APPLE, List.of()).stream()
                        .anyMatch(entry -> entry.recipe().getId().equals(valid.getId())));
            }
        });
    }

    @Test
    void publishedCatalogKeepsTheFirstSourceAndDiscardsFailedOrStaleGenerations() throws Exception {
        withServer((level, manager) -> {
            var nativeId = ironRecipe("native");
            var winner = ironRecipe("duplicate");
            var duplicate = ironRecipe("duplicate");
            var failed = ironRecipe("discarded");
            var survivor = ironRecipe("survivor");
            var registry = new VirtualRecipeCatalogs();
            registry.register("later", 30, capture -> budget -> {
                addVirtual(capture, duplicate);
                addVirtual(capture, survivor);
                return true;
            });
            registry.register("broken", 20, capture -> budget -> {
                addVirtual(capture, failed);
                throw new IllegalStateException("failed after producing an entry");
            });
            registry.register("unavailable", 25, capture -> {
                throw new LinkageError("failed while opening the source");
            });
            registry.register("first", 10, capture -> budget -> {
                addVirtual(capture, nativeId);
                addVirtual(capture, winner);
                return true;
            });
            var session = newSession(level, registry);
            session.phase = RecipeIndex.BuildPhase.SOURCES;
            session.seen.add(nativeId.getId());
            while (!session.advance(4, new AtomicLong()::getAndIncrement)) {
                assertNull(registry.published(level, winner.getId()));
            }
            var result = RecipeIndex.finalizeBuild(session.input());
            assertTrue(RecipeIndex.publishBuildResult(session, result));
            assertNull(registry.published(level, nativeId.getId()));
            assertSame(winner, registry.published(level, winner.getId()));
            assertSame(survivor, registry.published(level, survivor.getId()));
            assertNull(registry.published(level, failed.getId()));
            assertEquals(List.of(winner, survivor), result.index().get(Items.PAPER).stream()
                    .map(RecipeCatalogEntry::recipe).toList());
            registry.invalidate();
            assertNull(registry.published(level, survivor.getId()));
            assertFalse(RecipeIndex.publishBuildResult(session, result));

            var latest = newSession(level, registry);
            assertTrue(latest.advance(Long.MAX_VALUE));
            assertTrue(RecipeIndex.publishBuildResult(latest, RecipeIndex.finalizeBuild(latest.input())));
            assertSame(winner, registry.published(level, winner.getId()));
            CraftPlanningRevision.bump();
            assertNull(registry.published(level, winner.getId()));
        });
    }

    private static void addVirtual(VirtualRecipeCatalogs.Capture capture, Recipe<?> recipe) {
        capture.entries().computeIfAbsent(Items.PAPER, ignored -> new ArrayList<>()).add(
                new RecipeCatalogEntry(recipe, ModType.GENERIC, ResourceLocation.tryParse("test:virtual")));
    }

    @Test
    void ironSourceYieldsBeforeIndexingCompletedRecipesOneAtATime() throws Exception {
        boolean loaded = RSIntegrationConfig.COMMON_SPEC.isLoaded();
        if (!loaded) {
            CommentedConfig config = CommentedConfig.inMemory();
            RSIntegrationConfig.COMMON_SPEC.correct(config);
            RSIntegrationConfig.COMMON_SPEC.setConfig(config);
        }
        try {
            assertIronSourceYields();
        } finally {
            if (!loaded) RSIntegrationConfig.COMMON_SPEC.setConfig(null);
        }
    }

    private static void assertIronSourceYields() throws Exception {
        withServer((level, manager) -> {
            var registry = new VirtualRecipeCatalogs();
            IronSpellBooksRSModule.registerCatalog(registry);
            RecipeIndex.BuildSession session = newSession(level, registry);
            session.phase = RecipeIndex.BuildPhase.SOURCES;
            when(ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)).thenReturn(true);
            var first = ironRecipe("first");
            var second = ironRecipe("second");
            try (var catalogs = mockConstruction(IronSpellBooksRecipeCatalog.IncrementalCatalog.class, (mock, context) -> {
                when(mock.advance(any(BooleanSupplier.class))).thenReturn(false, true);
                when(mock.spellRecipes()).thenReturn(List.of(first));
                when(mock.alchemistRecipes()).thenReturn(List.of(second));
            })) {
                assertFalse(session.advance(1, new AtomicLong()::getAndIncrement));
                assertEquals(1, catalogs.constructed().size());
                assertFalse(session.advance(1, new AtomicLong()::getAndIncrement));
                assertTrue(session.seen.isEmpty());
                assertFalse(session.advance(1, new AtomicLong()::getAndIncrement));
                assertTrue(session.seen.isEmpty());
                int slices = 0;
                while (session.seen.isEmpty()) {
                    assertFalse(session.advance(1, new AtomicLong()::getAndIncrement));
                    assertTrue(++slices < 15);
                }
                assertEquals(Set.of(first.getId()), session.seen);
                while (!session.advance(1, new AtomicLong()::getAndIncrement)) assertTrue(++slices < 40);
                assertEquals(Set.of(first.getId(), second.getId()), session.seen);
                assertNull(registry.published(level, first.getId()));
                assertTrue(RecipeIndex.publishBuildResult(session, RecipeIndex.finalizeBuild(session.input())));
                assertSame(first, registry.published(level, first.getId()));
                assertSame(second, registry.published(level, second.getId()));
            }
        });
    }

    private static IronSpellBooksRecipe ironRecipe(String path) {
        var recipe = mock(IronSpellBooksRecipe.class);
        when(recipe.getId()).thenReturn(new ResourceLocation("test", path));
        when(recipe.machine()).thenReturn(IronSpellBooksRecipe.Machine.SCROLL_FORGE);
        when(recipe.getResultItem(any())).thenReturn(new ItemStack(Items.PAPER));
        when(recipe.getIngredients()).thenReturn(NonNullList.create());
        return recipe;
    }

    @Test
    void legendaryInkBottlingIsCoveredAndReplaysAsACauldronStep() throws Exception {
        withServer((level, manager) -> {
            IronSpellBooksRSModule.INSTANCE.registerModType();
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            ResourceLocation inkId = new ResourceLocation("irons_spellbooks:legendary_ink");
            var inkFluid = InkFluidTestFixtures.ink("legendary_ink", 250);
            var inkItem = ForgeRegistries.ITEMS.getValue(inkId);
            var bottle = InkFluidTestFixtures.bottleRecipe(new ResourceLocation("rs_integration",
                    "irons_spellbooks/alchemist/bottle/irons_spellbooks/alchemist_cauldron/empty_legendary_ink"),
                    inkFluid, new ItemStack(inkItem));
            var potion = InkFluidTestFixtures.bottleRecipe(new ResourceLocation("test:potion_bottling"),
                    new FluidStack(Fluids.WATER, 250), new ItemStack(Items.POTION));
            Ingredient inkInput = Ingredient.of(inkItem);
            var target = new ShapelessRecipe(new ResourceLocation("test:ink_consumer"), "",
                    CraftingBookCategory.MISC, new ItemStack(Items.NETHER_STAR),
                    NonNullList.of(Ingredient.EMPTY, inkInput));
            doReturn(List.of(target)).when(manager).getRecipes();
            var registry = new VirtualRecipeCatalogs();
            IronSpellBooksRSModule.registerCatalog(registry);
            RecipeIndex.BuildSession session = newSession(level, registry);
            try (var catalogs = mockConstruction(IronSpellBooksRecipeCatalog.IncrementalCatalog.class,
                    (catalog, context) -> {
                        when(catalog.advance(any(BooleanSupplier.class))).thenReturn(true);
                        when(catalog.spellRecipes()).thenReturn(List.of());
                        when(catalog.alchemistRecipes()).thenReturn(List.of(bottle, potion));
                    })) {
                assertTrue(session.advance(Long.MAX_VALUE));
            }
            var result = RecipeIndex.finalizeBuild(session.input());
            var graph = result.graph();
            var node = graph.recipesById().get(bottle.getId());
            assertNotNull(node);
            assertEquals(IronSpellBooksRSModule.ALCHEMIST_CAULDRON_TYPE, node.modTypeId());
            assertEquals(new ResourceLocation("irons_spellbooks:alchemist_cauldron"), node.recipeTypeId());
            assertNotNull(graph.recipesById().get(target.getId()));
            var potionNode = graph.recipesById().get(potion.getId());
            assertNotNull(potionNode);
            assertEquals(IronSpellBooksRSModule.ALCHEMIST_CAULDRON_TYPE, potionNode.modTypeId());
            assertFalse(result.incompatibleOutputs().contains(new ResourceLocation("minecraft:potion")));
            assertFalse(result.incompatibleOutputs().contains(inkId));

            var tokenItem = InkFluidTestFixtures.tokenItem();
            StackKey ink = StackKey.of(FluidTokenItem.token(tokenItem, inkFluid), true);
            StackKey wrongInk = StackKey.of(FluidTokenItem.token(tokenItem,
                    InkFluidTestFixtures.ink("epic_ink", 500)), true);
            StackKey glass = StackKey.of(new ItemStack(Items.GLASS_BOTTLE), true);
            Map<StackKey, Long> stock = Map.of(ink, 500L, glass, 2L);
            PlanningSnapshot snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 1L, target.getId(),
                    stock, Map.of(), graph, "storage", "machines", false);
            CompletableFuture<AsyncPurePlanningService.RoutedPlan> answer = new CompletableFuture<>();
            try (var coordinator = new AsyncPlanningCoordinator(1, 1)) {
                new AsyncPurePlanningService(coordinator).submitRouted(snapshot,
                        AsyncPurePlanningService.RouteInputs.fromItems(snapshot.availableItems(), 128,
                                Set.of(), Set.of(), result.incompatibleOutputs()),
                        2, Runnable::run, 30, 10_000, 1_000, 5_000,
                        answer::complete, answer::completeExceptionally);
                var routed = answer.get(10, TimeUnit.SECONDS);
                assertEquals(PurePlanningCoverage.Status.COMPLETE, routed.coverage().status());
                assertNotNull(routed.plan());
                assertTrue(routed.plan().feasible());
                var execution = PurePlanGraphAdapter.toInputGraph(routed.plan(), stock,
                        List.of(ScaledIngredientSpec.of(new IngredientSpec(inkInput, 1), 2)));
                CraftPlanValidator.validate(execution);
                assertEquals(1, execution.nodes().size());
                var step = execution.nodes().get(0);
                assertEquals(bottle.getId(), step.recipeId());
                assertEquals(2, step.executions());
                assertInstanceOf(IronAlchemistBatchDelegate.class,
                        com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.createDelegate(ModType.byId(step.modTypeId())));
                assertEquals(500L, step.inputs().get(0).quantity());
                assertTrue(FluidTokenItem.fluid(step.inputs().get(0).displayHint()).isFluidEqual(inkFluid));
                assertEquals(2L, step.inputs().get(1).quantity());
                assertTrue(step.inputs().get(1).displayHint().is(Items.GLASS_BOTTLE));
            }
            var roots = List.of(new IngredientRef(List.of(node.output()), 2));
            for (var insufficient : List.of(
                    Map.of(wrongInk, 500L, glass, 2L),
                    Map.of(ink, 499L, glass, 2L),
                    Map.of(ink, 500L, glass, 1L))) {
                assertFalse(PureRecipePlanner.resolve(graph,
                        ImmutableRecipeGraphProjector.projectAvailability(insufficient), roots, 30).feasible());
            }
        });
    }

    @ParameterizedTest
    @EnumSource(IronSpellBooksRecipe.Machine.class)
    void ironCatalogProjectsDeterministicRecipesForEachWorkstation(IronSpellBooksRecipe.Machine machine) throws Exception {
        withServer((level, manager) -> {
            IronSpellBooksRSModule.INSTANCE.registerModType();
            when(ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)).thenReturn(true);
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            var id = ResourceLocation.parse("test:iron_workstation");
            var recipe = mock(IronSpellBooksRecipe.class);
            when(recipe.getId()).thenReturn(id);
            when(recipe.machine()).thenReturn(machine);
            var paper = new ItemStack(Items.PAPER);
            var book = new ItemStack(Items.BOOK);
            when(recipe.inputs()).thenReturn(List.of(paper));
            when(recipe.inputIngredients()).thenReturn(List.of(Ingredient.of(Items.PAPER)));
            when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.PAPER)));
            when(recipe.getResultItem(any())).thenReturn(book);
            var registry = new VirtualRecipeCatalogs();
            IronSpellBooksRSModule.registerCatalog(registry);
            var session = newSession(level, registry);
            try (var catalogs = mockConstruction(IronSpellBooksRecipeCatalog.IncrementalCatalog.class,
                    (catalog, context) -> {
                        when(catalog.advance(any(BooleanSupplier.class))).thenReturn(true);
                        when(catalog.spellRecipes()).thenReturn(machine == IronSpellBooksRecipe.Machine.ALCHEMIST_CAULDRON
                                ? List.of() : List.of(recipe));
                        when(catalog.alchemistRecipes()).thenReturn(machine == IronSpellBooksRecipe.Machine.ALCHEMIST_CAULDRON
                                ? List.of(recipe) : List.of());
                    })) {
                assertTrue(session.advance(Long.MAX_VALUE));
            }
            var result = RecipeIndex.finalizeBuild(session.input());
            var type = switch (machine) {
                case SCROLL_FORGE -> IronSpellBooksRSModule.SCROLL_FORGE_TYPE;
                case ARCANE_ANVIL -> IronSpellBooksRSModule.ARCANE_ANVIL_TYPE;
                case ALCHEMIST_CAULDRON -> IronSpellBooksRSModule.ALCHEMIST_CAULDRON_TYPE;
            };
            var stock = Map.of(StackKey.of(paper, true), 1L);
            var plan = PureRecipePlanner.resolve(result.graph(), ImmutableRecipeGraphProjector.projectAvailability(stock),
                    List.of(new IngredientRef(List.of(ImmutableRecipeGraphProjector.material(book, true)), 1L)), 100);
            assertTrue(plan.feasible());
            var graph = PurePlanGraphAdapter.toInputGraph(plan, stock,
                    List.of(new ScaledIngredientSpec(Ingredient.of(Items.BOOK), 1L, InputConsumption.consumed())));
            CraftPlanValidator.validate(graph);
            assertEquals(type, graph.nodes().get(0).modTypeId());
            assertEquals(id, graph.nodes().get(0).recipeId());
        });
    }

    @Test
    void copperPotMirrorPlansTheConvertedOutputWithItsOwnContainerAndMachine() throws Exception {
        withServer((level, manager) -> {
            when(ModList.get().isLoaded(ModIds.MINERS_DELIGHT)).thenReturn(true);
            FarmersDelightRSModule.INSTANCE.registerModType();
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            var original = new ItemStack(Items.MUSHROOM_STEW);
            var converted = new ItemStack(Items.RABBIT_STEW, 2);
            var copperCup = new ItemStack(Items.GLASS_BOTTLE, 2);
            var recipe = spy(new CookingPotRecipe(ResourceLocation.parse("farmersdelight:test_copper_mirror"),
                    "", null, NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.CARROT)),
                    original, new ItemStack(Items.BOWL), 0F, 200));
            doReturn(null).when(recipe).getSerializer();
            doReturn(null).when(recipe).getType();
            doReturn(List.of(recipe)).when(manager).getRecipes();
            var handler = new FarmersDelightRecipeHandler();
            try (var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS);
                 var copper = mockStatic(MinersDelightCopperPotSupport.class, CALLS_REAL_METHODS)) {
                handlers.when(() -> ModRecipeHandlers.claimFor(recipe))
                        .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
                copper.when(() -> MinersDelightCopperPotSupport.convertResult(any(ItemStack.class)))
                        .thenReturn(converted);
                copper.when(() -> MinersDelightCopperPotSupport.requiredContainer(recipe, RegistryAccess.EMPTY))
                        .thenReturn(copperCup);
                var session = newSession(level, new VirtualRecipeCatalogs());
                assertTrue(session.advance(Long.MAX_VALUE));
                var result = RecipeIndex.finalizeBuild(session.input());
                var ref = ImmutableRecipeGraphProjector.material(converted, true);
                var roots = List.of(new IngredientRef(List.of(ref), 2L));
                var food = StackKey.of(new ItemStack(Items.CARROT), true);
                var cups = StackKey.of(copperCup, true);
                var bowls = StackKey.of(new ItemStack(Items.BOWL), true);
                assertFalse(PureRecipePlanner.resolve(result.graph(),
                        ImmutableRecipeGraphProjector.projectAvailability(Map.of(food, 1L, bowls, 2L)),
                        roots, 100).feasible());
                var stock = Map.of(food, 1L, cups, 2L);
                var plan = PureRecipePlanner.resolve(result.graph(),
                        ImmutableRecipeGraphProjector.projectAvailability(stock), roots, 100);
                assertTrue(plan.feasible());
                var graph = PurePlanGraphAdapter.toInputGraph(plan, stock,
                        List.of(new ScaledIngredientSpec(
                                Ingredient.of(converted.getItem()), 2L, InputConsumption.consumed())));
                CraftPlanValidator.validate(graph);
                assertEquals(ModIds.ID_MD_COPPER_POT, graph.nodes().get(0).modTypeId());
                assertTrue(graph.nodes().get(0).inputs().stream().anyMatch(input ->
                        input.displayHint().is(Items.GLASS_BOTTLE) && input.quantity() == 2L));
            }
        });
    }

    @ParameterizedTest
    @EnumSource(TerminalMode.class)
    void terminalCatalogEntryNeverProvidesGuaranteedRecursiveSupply(TerminalMode mode) throws Exception {
        withServer((level, manager) -> {
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            var recipe = mock(Recipe.class);
            var id = ResourceLocation.parse("test:selected_terminal");
            when(recipe.getId()).thenReturn(id);
            doReturn(List.of(recipe)).when(manager).getRecipes();
            var output = new ItemStack(Items.DIAMOND);
            var ref = ImmutableRecipeGraphProjector.material(output, true);
            var raw = ImmutableRecipeGraphProjector.material(new ItemStack(Items.IRON_INGOT), true);
            var handler = mock(ModRecipeHandler.class);
            when(handler.terminalMode(recipe)).thenReturn(mode);
            when(handler.modType(recipe)).thenReturn(ModType.GENERIC);
            when(handler.indexPrimaryOutput(recipe)).thenReturn(true);
            when(handler.projectImmutableRecipes(recipe)).thenReturn(List.of(
                    new RecipeNode(id, ref, 1L, List.of(new IngredientRef(List.of(raw), 1L)))));
            try (var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
                handlers.when(() -> ModRecipeHandlers.claimFor(recipe))
                        .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
                handlers.when(() -> ModRecipeHandlers.tryGetResultItem(recipe, RegistryAccess.EMPTY))
                        .thenReturn(output);
                var session = newSession(level, new VirtualRecipeCatalogs());
                assertTrue(session.advance(Long.MAX_VALUE));
                var result = RecipeIndex.finalizeBuild(session.input());
                assertSame(recipe, result.index().get(Items.DIAMOND).get(0).recipe());
                assertFalse(result.graph().recipesById().containsKey(id));
                assertFalse(PureRecipePlanner.resolve(result.graph(), Map.of(raw, 1L),
                        List.of(new IngredientRef(List.of(ref), 1L)), 100).feasible());
            }
        });
    }

    @Test
    void budgetBoundaryDoesNotWarnAndRealOverrunsAreReportedOnce() {
        var overruns = new RecipeIndex.CaptureOverruns();
        Logger logger = mock(Logger.class);
        for (int i = 0; i < 100; i++) overruns.record("vanilla brewing", 8_999_999L);
        overruns.report(logger);
        verifyNoInteractions(logger);

        overruns.record("fluid containers", 9_000_000L);
        overruns.record("vanilla brewing", 52_500_000L);
        overruns.record("test:recipe", 13_000_000L);
        verifyNoInteractions(logger);
        overruns.report(logger);
        overruns.report(logger);
        verify(logger).warn("[RecipeCatalog] {} capture units exceeded the {}ms tick budget by at least 1ms; "
                        + "slowest: {} ({}ms)", 3L, 8L, "vanilla brewing", 52L);
        verifyNoMoreInteractions(logger);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "alkahestry/crafting/netherrack",
            "alkahestry/charging/redstone",
            "alkahestry/drain/redstone"
    })
    void alkahestryRecipesNeverEnterRecursiveCatalogOrGraph(String path) throws Exception {
        withServer((level, manager) -> {
            ShapelessRecipe excluded = new ShapelessRecipe(
                    new ResourceLocation("reliquary", path), "", CraftingBookCategory.MISC,
                    new ItemStack(Items.NETHERRACK, 9),
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.REDSTONE)));
            // 普通配方与书本身的制作配方仍然保留。
            ShapelessRecipe ordinary = new ShapelessRecipe(
                    new ResourceLocation("reliquary", "alkahestry_tome"), "",
                    CraftingBookCategory.MISC, new ItemStack(Items.BOOK),
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.PAPER)));
            doReturn(List.of(excluded, ordinary)).when(manager).getRecipes();
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            try (var handlers = mockStatic(ModRecipeHandlers.class)) {
                handlers.when(() -> ModRecipeHandlers.claimFor(ordinary))
                        .thenReturn(new ModRecipeHandlers.Claim(null, List.of()));
                handlers.when(() -> ModRecipeHandlers.tryGetResultItem(ordinary, RegistryAccess.EMPTY))
                        .thenReturn(ordinary.getResultItem(RegistryAccess.EMPTY));
                assertFalse(RecipeIndex.isBackgroundProjectable(excluded));
                RecipeIndex.BuildSession session = newSession(level);
                session.advance(2L, new AtomicLong()::getAndIncrement);
                RecipeIndex.BuildResult result = RecipeIndex.finalizeBuild(new RecipeIndex.BuildInput(
                        session.index, session.projected, session.catalystRoutes,
                        session.catalystOutputs, session.catalystRecipes, session.scrolls,
                        session.producersByOutput));
                assertEquals(Set.of(Items.BOOK), result.index().keySet());
                assertEquals(Set.of(ordinary.getId()), result.graph().recipesById().keySet());
                assertTrue(result.catalystRecipes().isEmpty());
                handlers.verify(() -> ModRecipeHandlers.claimFor(excluded), never());
            }
        });
    }

    @Test
    void fluidSourceYieldsAndOnlyPublishesWithCurrentGeneration() throws Exception {
        withServer((level, manager) -> {
            var tokenItem = InkFluidTestFixtures.tokenItem();
            try (var tokens = mockStatic(FluidTokenItem.class, CALLS_REAL_METHODS);
                 var capabilities = mockStatic(FluidUtil.class, CALLS_REAL_METHODS)) {
                tokens.when(() -> FluidTokenItem.token(any(FluidStack.class))).thenAnswer(call ->
                        FluidTokenItem.token(tokenItem, call.getArgument(0)));
                capabilities.when(() -> FluidUtil.getFluidHandler(any(ItemStack.class))).thenReturn(LazyOptional.empty());
                var registry = new VirtualRecipeCatalogs();
                FluidContainerCatalog.registerCatalog(registry);
                RecipeIndex.BuildSession session = newSession(level, registry);
                session.phase = RecipeIndex.BuildPhase.SOURCES;
                assertFalse(session.advance(2, new AtomicLong()::getAndIncrement));
                assertEquals("fluid containers", session.catalogs.activeSource());
                int slices = 0;
                while (!session.advance(128, new AtomicLong()::getAndIncrement)) {
                    assertTrue(++slices < 10_000);
                }
                assertTrue(slices > 1);
                var result = RecipeIndex.finalizeBuild(session.input());
                var published = result.index().values().stream().flatMap(List::stream)
                        .map(RecipeCatalogEntry::recipe).filter(FluidContainerRecipe.class::isInstance)
                        .findFirst().orElseThrow();
                assertNull(registry.published(level, published.getId()));
                assertTrue(RecipeIndex.publishBuildResult(session, result));
                assertSame(published, registry.published(level, published.getId()));
                registry.invalidate();
                assertNull(registry.published(level, published.getId()));
                RecipeIndex.invalidate();
                assertFalse(RecipeIndex.publishBuildResult(session, result));
            }
        });
    }
    @BeforeAll
    static void loadModTypes() {
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        FMLJavaModLoadingContext context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (var loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            // 初始化与现有规划测试一致的模组类型，不启动 Forge 服务端。
            assertNotNull(RSIntegrationMod.LOGGER);
        }
    }

    @Test
    void blockingWarmUpRejectsOtherThreadsBeforeReadingWorld() {
        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            when(server.isSameThread()).thenReturn(false);
            assertThrows(PlanningThreadContext.MainThreadPlanningRequiredException.class,
                    () -> RecipeIndex.warmUpBlocking(level));
            verifyNoInteractions(level);
            assertThrows(PlanningThreadContext.MainThreadPlanningRequiredException.class,
                    () -> PlanningThreadContext.runInBackground(() -> {
                        RecipeIndex.warmUpBlocking(level);
                        return null;
                    }));
            verifyNoInteractions(level);
        }
    }

    @Test
    void warmUpOnlySchedulesOneSessionAndBlockingCompatibilityNeverWaits() throws Exception {
        withServer((level, manager) -> {
            Recipe<?> recipe = mock(Recipe.class);
            doReturn(List.of(recipe)).when(manager).getRecipes();
            RecipeIndex.warmUp(level);
            RecipeIndex.warmUp(level);
            assertFalse(RecipeIndex.isReady(level));
            assertFalse(RecipeIndex.generationBuildFailed());
            assertThrows(ImmutableRecipeGraphProjector.RecipeGraphUnavailableException.class,
                    () -> ImmutableRecipeGraphProjector.capture(level));
            assertThrows(ImmutableRecipeGraphProjector.RecipeGraphUnavailableException.class,
                    () -> RecipeIndex.get(level));
            RecipeIndex.warmUpBlocking(level);
            verify(manager, times(1)).getRecipes();
            verifyNoInteractions(recipe);
        });
    }

    @Test
    void captureStopsAtDeadlineBetweenRecipesAndResumes() throws Exception {
        withServer((level, manager) -> {
            Recipe<?> first = recipe("first");
            Recipe<?> second = recipe("second");
            Recipe<?> third = recipe("third");
            doReturn(List.of(first, second, third)).when(manager).getRecipes();
            try (var handlers = mockStatic(ModRecipeHandlers.class)) {
                handlers.when(() -> ModRecipeHandlers.claimFor(first))
                        .thenReturn(new ModRecipeHandlers.Claim(null, List.of()));
                handlers.when(() -> ModRecipeHandlers.claimFor(second))
                        .thenReturn(new ModRecipeHandlers.Claim(null, List.of()));
                handlers.when(() -> ModRecipeHandlers.claimFor(third))
                        .thenReturn(new ModRecipeHandlers.Claim(null, List.of()));
                RecipeIndex.BuildSession session = newSession(level);
                AtomicLong clock = new AtomicLong();
                assertFalse(session.advance(2L, clock::getAndIncrement));
                assertEquals(2, session.seen.size());
                verify(third, never()).getId();
                assertFalse(session.advance(1L, new AtomicLong()::getAndIncrement));
                assertEquals(3, session.seen.size());
                assertEquals(RecipeIndex.BuildPhase.RECIPES, session.phase);
            }
        });
    }

    @Test
    void finalizedOldRevisionManagerAndEpochNeverReplacePublishedGeneration() throws Exception {
        withServer((level, manager) -> {
            RecipeIndex.BuildSession oldRevision = newSession(level);
            RecipeIndex.BuildResult result = emptyResult();
            CraftPlanningRevision.bump();
            RecipeIndex.BuildSession current = newSession(level);
            assertTrue(RecipeIndex.publishBuildResult(current, result));
            assertFalse(RecipeIndex.publishBuildResult(oldRevision, result));
            assertTrue(RecipeIndex.isReady(level));

            RecipeManager replacement = mock(RecipeManager.class);
            doReturn(List.of()).when(replacement).getRecipes();
            when(level.getRecipeManager()).thenReturn(replacement);
            assertFalse(RecipeIndex.publishBuildResult(current, result));
            assertFalse(RecipeIndex.isReady(level));

            RecipeIndex.BuildSession oldEpoch = newSession(level);
            RecipeIndex.invalidate();
            assertFalse(RecipeIndex.publishBuildResult(oldEpoch, result));
            assertFalse(RecipeIndex.isReady(level));
            RecipeIndex.BuildSession newest = newSession(level);
            assertTrue(RecipeIndex.publishBuildResult(newest, result));
            assertFalse(RecipeIndex.publishBuildResult(oldEpoch, result));
            assertTrue(RecipeIndex.isReady(level));
        });
    }

    @Test
    @Timeout(10)
    void incompleteBackgroundFinalizeIsPolledWithoutWaiting() throws Exception {
        withServer((level, manager) -> {
            RecipeIndex.warmUp(level);
            Field active = RecipeIndex.class.getDeclaredField("activeBuild");
            active.setAccessible(true);
            RecipeIndex.BuildSession session = (RecipeIndex.BuildSession) active.get(null);
            session.finalized = new CompletableFuture<>();
            RecipeIndex.tickWarmUp(level);
            assertSame(session, active.get(null));
            assertFalse(RecipeIndex.isReady(level));
            session.finalized.complete(emptyResult());
            RecipeIndex.tickWarmUp(level);
            assertTrue(RecipeIndex.isReady(level));
            assertNull(active.get(null));
        });
    }

    @Test
    void backgroundFinalizeOnlyCopiesOpaqueRecipeReferencesAndFreezesContainers() throws Exception {
        Recipe<?> recipe = mock(Recipe.class);
        ResourceLocation id = new ResourceLocation("test", "result");
        var output = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("minecraft", "diamond"), "");
        var node = new ImmutableRecipeGraph.RecipeNode(id, output, 1, List.of());
        RecipeCatalogEntry entry = new RecipeCatalogEntry(recipe, ModType.GENERIC, id);
        Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected =
                new HashMap<>(Map.of(output, List.of(node)));
        RecipeIndex.BuildInput input = new RecipeIndex.BuildInput(
                new HashMap<>(Map.of(Items.DIAMOND, List.of(entry))), projected,
                Map.of(), Set.of(), Set.of(), Map.of(), Map.of(output.itemId(), Set.of(id)));
        RecipeIndex.BuildResult result = CompletableFuture.supplyAsync(() ->
                PlanningThreadContext.runInBackground(() -> RecipeIndex.finalizeBuild(input)))
                .get(5, TimeUnit.SECONDS);
        verifyNoInteractions(recipe);
        projected.clear();
        assertEquals(1, result.graph().recipesById().size());
        assertTrue(result.incompatibleOutputs().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> result.index().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.index().get(Items.DIAMOND).clear());
    }

    @Test
    void oneProjectedProducerDoesNotHideOtherRecipesOrUnprojectedSecondaryOutputs() {
        ResourceLocation pureId = new ResourceLocation("test:pure");
        ResourceLocation typedId = new ResourceLocation("test:typed");
        var output = new ImmutableRecipeGraph.MaterialRef(new ResourceLocation("minecraft:diamond"), "");
        ResourceLocation secondary = new ResourceLocation("minecraft:emerald");
        var node = new ImmutableRecipeGraph.RecipeNode(pureId, output, 1, List.of());
        var result = RecipeIndex.finalizeBuild(new RecipeIndex.BuildInput(
                Map.of(), Map.of(output, List.of(node)), Map.of(), Set.of(), Set.of(), Map.of(),
                Map.of(output.itemId(), Set.of(pureId, typedId), secondary, Set.of(pureId))));
        assertEquals(Set.of(output.itemId(), secondary), result.incompatibleOutputs());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @Timeout(30)
    void endCraftingPartialNbtIsCapturedBeforeLongChainRunsInBackground(boolean matchingStock) throws Exception {
        withServer((level, manager) -> {
            UntilEternityRSModule.INSTANCE.registerModType();
            CompoundTag required = new CompoundTag();
            required.putInt("level", 2);
            EndCraftingRecipe recipe = spy(new EndCraftingRecipe(new ResourceLocation("test", "end_crafting"),
                    1, 1, List.of(new EndCraftingIngredient(
                            Ingredient.of(Items.DIAMOND, Items.EMERALD), required)),
                    new ItemStack(Items.NETHER_STAR, 4)));
            // 测试 JVM 没有注册第三方 RecipeType；材料、结果与配方实现均使用真实对象。
            doReturn(RecipeType.CRAFTING).when(recipe).getType();
            doReturn(RecipeSerializer.SHAPED_RECIPE).when(recipe).getSerializer();
            doReturn(List.of(recipe)).when(manager).getRecipes();
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            EndCraftingRecipeHandler handler = new EndCraftingRecipeHandler();
            try (var handlers = mockStatic(ModRecipeHandlers.class)) {
                handlers.when(() -> ModRecipeHandlers.claimFor(recipe))
                        .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
                handlers.when(() -> ModRecipeHandlers.tryGetResultItem(recipe, RegistryAccess.EMPTY))
                        .thenAnswer(call -> handler.getResultItem(recipe, RegistryAccess.EMPTY));
                assertTrue(RecipeIndex.isBackgroundProjectable(recipe));
                RecipeIndex.BuildSession session = newSession(level);
                session.advance(1L, new AtomicLong()::getAndIncrement);
                assertEquals(1, session.projected.size());
                RecipeNode captured = session.projected.values().iterator().next().get(0);
                assertEquals(NbtMatchMode.PARTIAL, captured.inputs().get(0).nbtMatchMode());
                assertEquals(2, captured.inputs().get(0).alternatives().size());
                assertEquals(4, captured.outputCount());

                // 唯一特殊节点位于 1024 层依赖末端；目录探针用默认有限预算，完整搜索继续后台运行。
                int chainLength = 1024;
                int repeats = 1000;
                Map<MaterialRef, List<RecipeNode>> nodes = new HashMap<>(session.projected);
                MaterialRef previous = captured.output();
                ResourceLocation targetId = captured.recipeId();
                for (int index = 0; index < chainLength; index++) {
                    targetId = new ResourceLocation("test", "long_chain_" + index);
                    MaterialRef output = new MaterialRef(targetId, "");
                    nodes.put(output, List.of(new RecipeNode(targetId, output, 1,
                            List.of(new IngredientRef(List.of(previous), 1)))));
                    previous = output;
                }
                CompoundTag actual = required.copy();
                actual.putString("owner", "test");
                if (!matchingStock) actual.putInt("level", 1);
                Map<StackKey, Long> stock = Map.of(
                        new StackKey(Items.EMERALD, actual.toString()), (long) repeats / 4);
                PlanningSnapshot snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 1L, targetId,
                        stock, Map.of(), new ImmutableRecipeGraph(nodes), "storage", "machines", false);
                CompletableFuture<AsyncPurePlanningService.RoutedPlan> answer = new CompletableFuture<>();
                clearInvocations(recipe, level);
                try (var coordinator = new AsyncPlanningCoordinator(1, 1)) {
                    new AsyncPurePlanningService(coordinator).submitRouted(snapshot,
                            AsyncPurePlanningService.RouteInputs.fromItems(stock, 128, Set.of(), Set.of(), Set.of()),
                            repeats, Runnable::run, chainLength + 2, 100_000, 10_000, 10_000,
                            answer::complete, answer::completeExceptionally);
                    var routed = answer.get(15, TimeUnit.SECONDS);
                    assertNotNull(routed.plan(), "不能因多候选子集 NBT 材料让整条长链回退同步解析");
                    assertEquals(matchingStock, routed.plan().feasible());
                    if (matchingStock) {
                        assertEquals(chainLength, routed.plan().steps().size());
                        assertEquals(repeats / 4, routed.plan().steps().stream()
                                .filter(step -> step.recipeId().equals(captured.recipeId())).findFirst().orElseThrow().batches());
                    }
                }
                verifyNoInteractions(recipe, level);
            }
        });
    }

    private static Recipe<?> recipe(String name) {
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(new ResourceLocation("test", name));
        return recipe;
    }

    private static RecipeIndex.BuildSession newSession(ServerLevel level, VirtualRecipeCatalogs registry)
            throws Exception {
        Field epoch = RecipeIndex.class.getDeclaredField("buildEpoch");
        epoch.setAccessible(true);
        return new RecipeIndex.BuildSession(level, epoch.getLong(null), registry);
    }

    private static RecipeIndex.BuildSession newSession(ServerLevel level) throws Exception {
        Field epoch = RecipeIndex.class.getDeclaredField("buildEpoch");
        epoch.setAccessible(true);
        return new RecipeIndex.BuildSession(level, epoch.getLong(null));
    }

    private static RecipeIndex.BuildResult emptyResult() {
        return RecipeIndex.finalizeBuild(new RecipeIndex.BuildInput(
                Map.of(), Map.of(), Map.of(), Set.of(), Set.of(), Map.of(), Map.of()));
    }

    private static void withServer(ServerWork work) throws Exception {
        MinecraftServer server = mock(MinecraftServer.class);
        ServerLevel level = mock(ServerLevel.class);
        RecipeManager manager = mock(RecipeManager.class);
        when(server.isSameThread()).thenReturn(true);
        when(level.getServer()).thenReturn(server);
        when(level.getRecipeManager()).thenReturn(manager);
        doReturn(List.of()).when(manager).getRecipes();
        ModList mods = mock(ModList.class);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var modList = mockStatic(ModList.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            modList.when(ModList::get).thenReturn(mods);
            RecipeIndex.invalidate();
            try {
                work.run(level, manager);
            } finally {
                RecipeIndex.invalidate();
            }
        }
    }

    @FunctionalInterface
    private interface ServerWork {
        void run(ServerLevel level, RecipeManager manager) throws Exception;
    }
}
