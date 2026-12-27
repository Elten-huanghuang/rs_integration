package com.huanghuang.rsintegration.crafting;

import com.carrot123.until_eternity.recipe.EndCraftingIngredient;
import com.carrot123.until_eternity.recipe.EndCraftingRecipe;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex.*;
import com.huanghuang.rsintegration.crafting.consumption.*;
import com.huanghuang.rsintegration.crafting.fluid.*;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.*;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.*;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.mods.farmersdelight.*;
import com.huanghuang.rsintegration.mods.farmingforblockheads.*;
import com.huanghuang.rsintegration.mods.ironsspellbooks.*;
import com.huanghuang.rsintegration.mods.untileternity.*;
import com.huanghuang.rsintegration.recipe.*;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.*;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import vectorwing.farmersdelight.common.crafting.CookingPotRecipe;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.*;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecipeIndexBuildSessionTest extends BootstrapTest {

    @BeforeAll static void loadModTypes() { RsiTestKit.initModConfigs(); }

    @Test void publishedMarketOfferCanPayForAnIntermediateRecipe() throws Exception {
        withServer((level, manager) -> {
            ItemStack output = new ItemStack(Items.WHEAT_SEEDS, 4), price = new ItemStack(Items.EMERALD, 3);
            var market = new MarketRecipeWrapper(UUID.randomUUID(), output, price);
            var registry = new VirtualRecipeCatalogs();
            registry.register("market", 0, capture -> VirtualRecipeCatalogs.entries(
                    () -> List.of(market).iterator(), r -> capture.addDeterministicEntry(
                            new RecipeCatalogEntry(r, ModType.FARMINGFORBLOCKHEADS_MARKET, id("farmingforblockheads:market")), output)));
            MaterialRef seeds = matOf(output), payment = matOf(price);
            try (var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
                claim(handlers, market, new MarketRecipeHandler());
                var result = publishSession(level, registry);
                assertSame(market, registry.published(level, market.getId()));
                var node = result.graph().recipesById().get(market.getId());
                assertNotNull(node);
                var parentOut = matOf(new ItemStack(Items.BREAD));
                var g = graph(node, new RecipeNode(id("market_parent"), parentOut, 1, List.of(ing(4, seeds))));
                var roots = List.of(ing(1, parentOut));
                assertFalse(PureRecipePlanner.resolve(g, Map.of(payment, 2L), roots, 32).feasible());
                assertTrue(PureRecipePlanner.resolve(g, Map.of(payment, 3L), roots, 32).feasible());
            }
        });
    }

    @Test void malformedRecipeCannotPreventPublishingTheFollowingRecipe() throws Exception {
        withServer((level, manager) -> {
            Recipe<?> broken = recipe("bad_type"), valid = recipe("valid_after_bad");
            when(broken.getType()).thenThrow(new IllegalArgumentException("坏配方类型"));
            var handler = mock(ModRecipeHandler.class);
            when(handler.modType(valid)).thenReturn(ModType.GENERIC);
            when(handler.getResultItem(valid, RegistryAccess.EMPTY)).thenReturn(new ItemStack(Items.APPLE));
            when(handler.indexPrimaryOutput(valid)).thenReturn(true);
            doReturn(List.of(broken, valid)).when(manager).getRecipes();
            try (var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
                claim(handlers, valid, handler);
                var session = newSession(level, new VirtualRecipeCatalogs());
                assertTrue(session.advance(Long.MAX_VALUE));
                assertEquals(1, session.skippedInvalid);
                assertTrue(RecipeIndex.publishBuildResult(session, RecipeIndex.finalizeBuild(session.input())));
                assertTrue(RecipeIndex.get(level).getOrDefault(Items.APPLE, List.of()).stream()
                        .anyMatch(e -> e.recipe().getId().equals(valid.getId())));
            }
        });
    }

    @Test void publishedCatalogKeepsTheFirstSourceAndDiscardsFailedOrStaleGenerations() throws Exception {
        withServer((level, manager) -> {
            IronSpellBooksRecipe nativeId = ironRecipe("native"), winner = ironRecipe("duplicate"),
                    duplicate = ironRecipe("duplicate"), failed = ironRecipe("discarded"), survivor = ironRecipe("survivor");
            var registry = new VirtualRecipeCatalogs();
            registry.register("later", 30, c -> b -> { addVirtual(c, duplicate); addVirtual(c, survivor); return true; });
            registry.register("broken", 20, c -> b -> { addVirtual(c, failed); throw new IllegalStateException("failed after producing an entry"); });
            registry.register("unavailable", 25, c -> { throw new LinkageError("failed while opening the source"); });
            registry.register("first", 10, c -> b -> { addVirtual(c, nativeId); addVirtual(c, winner); return true; });
            var session = newSession(level, registry);
            session.phase = BuildPhase.SOURCES;
            session.seen.add(nativeId.getId());
            while (!session.advance(4, tickClock())) assertNull(registry.published(level, winner.getId()));
            var result = RecipeIndex.finalizeBuild(session.input());
            assertTrue(RecipeIndex.publishBuildResult(session, result));
            assertNull(registry.published(level, nativeId.getId()));
            assertSame(winner, registry.published(level, winner.getId()));
            assertSame(survivor, registry.published(level, survivor.getId()));
            assertNull(registry.published(level, failed.getId()));
            assertEquals(List.of(winner, survivor), result.index().get(Items.PAPER).stream().map(RecipeCatalogEntry::recipe).toList());
            registry.invalidate();
            assertNull(registry.published(level, survivor.getId()));
            assertFalse(RecipeIndex.publishBuildResult(session, result));

            publishSession(level, registry);
            assertSame(winner, registry.published(level, winner.getId()));
            CraftPlanningRevision.bump();
            assertNull(registry.published(level, winner.getId()));
        });
    }

    @Test void ironSourceYieldsBeforeIndexingCompletedRecipesOneAtATime() throws Exception {
        withServer((level, manager) -> {
            var registry = new VirtualRecipeCatalogs();
            IronSpellBooksRSModule.registerCatalog(registry);
            var session = newSession(level, registry);
            session.phase = BuildPhase.SOURCES;
            when(ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)).thenReturn(true);
            IronSpellBooksRecipe first = ironRecipe("first"), second = ironRecipe("second");
            try (var catalogs = mockIronCatalog(List.of(first), List.of(second), false, true)) {
                assertFalse(session.advance(1, tickClock()));
                assertEquals(1, catalogs.constructed().size());
                assertFalse(session.advance(1, tickClock()));
                assertTrue(session.seen.isEmpty());
                assertFalse(session.advance(1, tickClock()));
                assertTrue(session.seen.isEmpty());
                int slices = 0;
                while (session.seen.isEmpty()) { assertFalse(session.advance(1, tickClock())); assertTrue(++slices < 15); }
                assertEquals(Set.of(first.getId()), session.seen);
                while (!session.advance(1, tickClock())) assertTrue(++slices < 40);
                assertEquals(Set.of(first.getId(), second.getId()), session.seen);
                assertNull(registry.published(level, first.getId()));
                assertTrue(RecipeIndex.publishBuildResult(session, RecipeIndex.finalizeBuild(session.input())));
                assertSame(first, registry.published(level, first.getId()));
                assertSame(second, registry.published(level, second.getId()));
            }
        });
    }

    @Test void legendaryInkBottlingIsCoveredAndReplaysAsACauldronStep() throws Exception {
        withServer((level, manager) -> {
            IronSpellBooksRSModule.INSTANCE.registerModType();
            var inkId = id("irons_spellbooks:legendary_ink");
            var inkFluid = InkFluidTestFixtures.ink("legendary_ink", 250);
            var inkItem = ForgeRegistries.ITEMS.getValue(inkId);
            var bottle = InkFluidTestFixtures.bottleRecipe(
                    id("rs_integration:irons_spellbooks/alchemist/bottle/irons_spellbooks/alchemist_cauldron/empty_legendary_ink"),
                    inkFluid, new ItemStack(inkItem));
            var potion = InkFluidTestFixtures.bottleRecipe(id("potion_bottling"),
                    new FluidStack(Fluids.WATER, 250), new ItemStack(Items.POTION));
            var inkInput = Ingredient.of(inkItem);
            var target = shapeless("ink_consumer", new ItemStack(Items.NETHER_STAR), inkInput);
            doReturn(List.of(target)).when(manager).getRecipes();
            var registry = new VirtualRecipeCatalogs();
            IronSpellBooksRSModule.registerCatalog(registry);
            BuildResult result;
            try (var ignored = mockIronCatalog(List.of(), List.of(bottle, potion), true)) {
                result = buildSession(level, registry);
            }
            var g = result.graph();
            var node = g.recipesById().get(bottle.getId());
            assertNotNull(node);
            assertEquals(IronSpellBooksRSModule.ALCHEMIST_CAULDRON_TYPE, node.modTypeId());
            assertEquals(id("irons_spellbooks:alchemist_cauldron"), node.recipeTypeId());
            assertNotNull(g.recipesById().get(target.getId()));
            var potionNode = g.recipesById().get(potion.getId());
            assertNotNull(potionNode);
            assertEquals(IronSpellBooksRSModule.ALCHEMIST_CAULDRON_TYPE, potionNode.modTypeId());
            assertFalse(result.incompatibleOutputs().contains(id("minecraft:potion")));
            assertFalse(result.incompatibleOutputs().contains(inkId));

            var tokenItem = InkFluidTestFixtures.tokenItem();
            StackKey ink = StackKey.of(FluidTokenItem.token(tokenItem, inkFluid), true),
                    wrongInk = StackKey.of(FluidTokenItem.token(tokenItem, InkFluidTestFixtures.ink("epic_ink", 500)), true),
                    glass = StackKey.of(new ItemStack(Items.GLASS_BOTTLE), true);
            var stock = Map.of(ink, 500L, glass, 2L);
            var routed = routePlan(snapshot(target.getId(), stock, g), stock, result.incompatibleOutputs(), 2, 30, 10_000, 1_000, 5_000);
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
            assertInstanceOf(IronAlchemistBatchDelegate.class, BatchDelegateRegistry.createDelegate(ModType.byId(step.modTypeId())));
            assertEquals(500L, step.inputs().get(0).quantity());
            assertTrue(FluidTokenItem.fluid(step.inputs().get(0).displayHint()).isFluidEqual(inkFluid));
            assertEquals(2L, step.inputs().get(1).quantity());
            assertTrue(step.inputs().get(1).displayHint().is(Items.GLASS_BOTTLE));

            var roots = List.of(ing(2, node.output()));
            for (var bad : List.of(Map.of(wrongInk, 500L, glass, 2L), Map.of(ink, 499L, glass, 2L), Map.of(ink, 500L, glass, 1L))) {
                assertFalse(PureRecipePlanner.resolve(g, ImmutableRecipeGraphProjector.projectAvailability(bad), roots, 30).feasible());
            }
        });
    }

    @ParameterizedTest @EnumSource(IronSpellBooksRecipe.Machine.class)
    void ironCatalogProjectsDeterministicRecipesForEachWorkstation(IronSpellBooksRecipe.Machine machine) throws Exception {
        withServer((level, manager) -> {
            IronSpellBooksRSModule.INSTANCE.registerModType();
            when(ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)).thenReturn(true);
            var recipeId = id("iron_workstation");
            var recipe = mock(IronSpellBooksRecipe.class);
            ItemStack paper = new ItemStack(Items.PAPER), book = new ItemStack(Items.BOOK);
            when(recipe.getId()).thenReturn(recipeId);
            when(recipe.machine()).thenReturn(machine);
            when(recipe.inputs()).thenReturn(List.of(paper));
            when(recipe.inputIngredients()).thenReturn(List.of(Ingredient.of(Items.PAPER)));
            when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.PAPER)));
            when(recipe.getResultItem(any())).thenReturn(book);
            var registry = new VirtualRecipeCatalogs();
            IronSpellBooksRSModule.registerCatalog(registry);
            boolean cauldron = machine == IronSpellBooksRecipe.Machine.ALCHEMIST_CAULDRON;
            BuildResult result;
            try (var ignored = mockIronCatalog(cauldron ? List.of() : List.of(recipe), cauldron ? List.of(recipe) : List.of(), true)) {
                result = buildSession(level, registry);
            }
            var type = switch (machine) {
                case SCROLL_FORGE -> IronSpellBooksRSModule.SCROLL_FORGE_TYPE;
                case ARCANE_ANVIL -> IronSpellBooksRSModule.ARCANE_ANVIL_TYPE;
                case ALCHEMIST_CAULDRON -> IronSpellBooksRSModule.ALCHEMIST_CAULDRON_TYPE;
            };
            var graph = planValidatedGraph(result.graph(), Map.of(StackKey.of(paper, true), 1L), book, 1L, Items.BOOK);
            assertEquals(type, graph.nodes().get(0).modTypeId());
            assertEquals(recipeId, graph.nodes().get(0).recipeId());
        });
    }

    @Test void copperPotMirrorPlansTheConvertedOutputWithItsOwnContainerAndMachine() throws Exception {
        withServer((level, manager) -> {
            when(ModList.get().isLoaded(ModIds.MINERS_DELIGHT)).thenReturn(true);
            FarmersDelightRSModule.INSTANCE.registerModType();
            ItemStack converted = new ItemStack(Items.RABBIT_STEW, 2), copperCup = new ItemStack(Items.GLASS_BOTTLE, 2);
            var recipe = spy(new CookingPotRecipe(id("farmersdelight:test_copper_mirror"), "", null,
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.CARROT)),
                    new ItemStack(Items.MUSHROOM_STEW), new ItemStack(Items.BOWL), 0F, 200));
            doReturn(null).when(recipe).getSerializer();
            doReturn(null).when(recipe).getType();
            doReturn(List.of(recipe)).when(manager).getRecipes();
            try (var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS);
                 var copper = mockStatic(MinersDelightCopperPotSupport.class, CALLS_REAL_METHODS)) {
                claim(handlers, recipe, new FarmersDelightRecipeHandler());
                copper.when(() -> MinersDelightCopperPotSupport.convertResult(any(ItemStack.class))).thenReturn(converted);
                copper.when(() -> MinersDelightCopperPotSupport.requiredContainer(recipe, RegistryAccess.EMPTY)).thenReturn(copperCup);
                var result = buildSession(level, new VirtualRecipeCatalogs());
                StackKey food = StackKey.of(new ItemStack(Items.CARROT), true),
                        cups = StackKey.of(copperCup, true), bowls = StackKey.of(new ItemStack(Items.BOWL), true);
                assertFalse(PureRecipePlanner.resolve(result.graph(),
                        ImmutableRecipeGraphProjector.projectAvailability(Map.of(food, 1L, bowls, 2L)),
                        List.of(ing(2L, matOf(converted))), 100).feasible());
                var graph = planValidatedGraph(result.graph(), Map.of(food, 1L, cups, 2L), converted, 2L, converted.getItem());
                assertEquals(ModIds.ID_MD_COPPER_POT, graph.nodes().get(0).modTypeId());
                assertTrue(graph.nodes().get(0).inputs().stream().anyMatch(i -> i.displayHint().is(Items.GLASS_BOTTLE) && i.quantity() == 2L));
            }
        });
    }

    @ParameterizedTest @EnumSource(TerminalMode.class)
    void terminalCatalogEntryNeverProvidesGuaranteedRecursiveSupply(TerminalMode mode) throws Exception {
        withServer((level, manager) -> {
            var recipe = recipe("selected_terminal");
            doReturn(List.of(recipe)).when(manager).getRecipes();
            var output = new ItemStack(Items.DIAMOND);
            MaterialRef ref = matOf(output), raw = matOf(new ItemStack(Items.IRON_INGOT));
            var handler = mock(ModRecipeHandler.class);
            when(handler.terminalMode(recipe)).thenReturn(mode);
            when(handler.modType(recipe)).thenReturn(ModType.GENERIC);
            when(handler.indexPrimaryOutput(recipe)).thenReturn(true);
            var rid = recipe.getId();
            when(handler.projectImmutableRecipes(recipe)).thenReturn(List.of(new RecipeNode(rid, ref, 1L, List.of(ing(1L, raw)))));
            try (var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
                claim(handlers, recipe, handler);
                handlers.when(() -> ModRecipeHandlers.tryGetResultItem(recipe, RegistryAccess.EMPTY)).thenReturn(output);
                var result = buildSession(level, new VirtualRecipeCatalogs());
                assertSame(recipe, result.index().get(Items.DIAMOND).get(0).recipe());
                assertFalse(result.graph().recipesById().containsKey(recipe.getId()));
                assertFalse(PureRecipePlanner.resolve(result.graph(), Map.of(raw, 1L), List.of(ing(1L, ref)), 100).feasible());
            }
        });
    }

    @Test void budgetBoundaryDoesNotWarnAndRealOverrunsAreReportedOnce() {
        var overruns = new CaptureOverruns();
        var logger = mock(Logger.class);
        for (int i = 0; i < 100; i++) overruns.record("vanilla brewing", 8_999_999L);
        overruns.report(logger);
        verifyNoInteractions(logger);

        overruns.record("fluid containers", 9_000_000L);
        overruns.record("vanilla brewing", 52_500_000L);
        overruns.record("test:recipe", 13_000_000L);
        verifyNoInteractions(logger);
        overruns.report(logger);
        overruns.report(logger);
        verify(logger).warn("[RecipeCatalog] {} capture units exceeded the {}ms tick budget by at least 1ms; slowest: {} ({}ms)",
                3L, 8L, "vanilla brewing", 52L);
        verifyNoMoreInteractions(logger);
    }

    @ParameterizedTest @ValueSource(strings = {"alkahestry/crafting/netherrack", "alkahestry/charging/redstone", "alkahestry/drain/redstone"})
    void alkahestryRecipesNeverEnterRecursiveCatalogOrGraph(String path) throws Exception {
        withServer((level, manager) -> {
            var excluded = shapeless("reliquary:" + path, new ItemStack(Items.NETHERRACK, 9), Ingredient.of(Items.REDSTONE));
            var ordinary = shapeless("reliquary:alkahestry_tome", new ItemStack(Items.BOOK), Ingredient.of(Items.PAPER));
            doReturn(List.of(excluded, ordinary)).when(manager).getRecipes();
            try (var handlers = mockStatic(ModRecipeHandlers.class)) {
                claim(handlers, ordinary, null);
                handlers.when(() -> ModRecipeHandlers.tryGetResultItem(ordinary, RegistryAccess.EMPTY))
                        .thenReturn(ordinary.getResultItem(RegistryAccess.EMPTY));
                assertFalse(RecipeIndex.isBackgroundProjectable(excluded));
                var session = newSession(level);
                session.advance(2L, tickClock());
                var result = RecipeIndex.finalizeBuild(new BuildInput(session.index, session.projected, session.catalystRoutes,
                        session.catalystOutputs, session.catalystRecipes, session.scrolls, session.producersByOutput));
                assertEquals(Set.of(Items.BOOK), result.index().keySet());
                assertEquals(Set.of(ordinary.getId()), result.graph().recipesById().keySet());
                assertTrue(result.catalystRecipes().isEmpty());
                handlers.verify(() -> ModRecipeHandlers.claimFor(excluded), never());
            }
        });
    }

    @Test void fluidSourceYieldsAndOnlyPublishesWithCurrentGeneration() throws Exception {
        withServer((level, manager) -> {
            var tokenItem = InkFluidTestFixtures.tokenItem();
            try (var tokens = mockStatic(FluidTokenItem.class, CALLS_REAL_METHODS);
                 var capabilities = mockStatic(FluidUtil.class, CALLS_REAL_METHODS)) {
                tokens.when(() -> FluidTokenItem.token(any(FluidStack.class))).thenAnswer(c -> FluidTokenItem.token(tokenItem, c.getArgument(0)));
                capabilities.when(() -> FluidUtil.getFluidHandler(any(ItemStack.class))).thenReturn(LazyOptional.empty());
                var registry = new VirtualRecipeCatalogs();
                FluidContainerCatalog.registerCatalog(registry);
                var session = newSession(level, registry);
                session.phase = BuildPhase.SOURCES;
                assertFalse(session.advance(2, tickClock()));
                assertEquals("fluid containers", session.catalogs.activeSource());
                int slices = 0;
                while (!session.advance(128, tickClock())) assertTrue(++slices < 10_000);
                assertTrue(slices > 1);
                var result = RecipeIndex.finalizeBuild(session.input());
                var published = result.index().values().stream().flatMap(List::stream)
                        .map(RecipeCatalogEntry::recipe).filter(FluidContainerRecipe.class::isInstance).findFirst().orElseThrow();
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

    @Test void blockingWarmUpRejectsOtherThreadsBeforeReadingWorld() {
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            when(server.isSameThread()).thenReturn(false);
            assertThrows(PlanningThreadContext.MainThreadPlanningRequiredException.class, () -> RecipeIndex.warmUpBlocking(level));
            verifyNoInteractions(level);
            assertThrows(PlanningThreadContext.MainThreadPlanningRequiredException.class,
                    () -> PlanningThreadContext.runInBackground(() -> { RecipeIndex.warmUpBlocking(level); return null; }));
            verifyNoInteractions(level);
        }
    }

    @Test void warmUpOnlySchedulesOneSessionAndBlockingCompatibilityNeverWaits() throws Exception {
        withServer((level, manager) -> {
            Recipe<?> recipe = mock(Recipe.class);
            doReturn(List.of(recipe)).when(manager).getRecipes();
            RecipeIndex.warmUp(level);
            RecipeIndex.warmUp(level);
            assertFalse(RecipeIndex.isReady(level));
            assertFalse(RecipeIndex.generationBuildFailed());
            assertThrows(ImmutableRecipeGraphProjector.RecipeGraphUnavailableException.class, () -> ImmutableRecipeGraphProjector.capture(level));
            assertThrows(ImmutableRecipeGraphProjector.RecipeGraphUnavailableException.class, () -> RecipeIndex.get(level));
            RecipeIndex.warmUpBlocking(level);
            verify(manager, times(1)).getRecipes();
            verifyNoInteractions(recipe);
        });
    }

    @Test void captureStopsAtDeadlineBetweenRecipesAndResumes() throws Exception {
        withServer((level, manager) -> {
            Recipe<?> first = recipe("first"), second = recipe("second"), third = recipe("third");
            doReturn(List.of(first, second, third)).when(manager).getRecipes();
            try (var handlers = mockStatic(ModRecipeHandlers.class)) {
                for (var r : List.of(first, second, third)) claim(handlers, r, null);
                var session = newSession(level);
                assertFalse(session.advance(2L, tickClock()));
                assertEquals(2, session.seen.size());
                verify(third, never()).getId();
                assertFalse(session.advance(1L, tickClock()));
                assertEquals(3, session.seen.size());
                assertEquals(BuildPhase.RECIPES, session.phase);
            }
        });
    }

    @Test void finalizedOldRevisionManagerAndEpochNeverReplacePublishedGeneration() throws Exception {
        withServer((level, manager) -> {
            var oldRevision = newSession(level);
            var result = emptyResult();
            CraftPlanningRevision.bump();
            var current = newSession(level);
            assertTrue(RecipeIndex.publishBuildResult(current, result));
            assertFalse(RecipeIndex.publishBuildResult(oldRevision, result));
            assertTrue(RecipeIndex.isReady(level));

            var replacement = mock(RecipeManager.class);
            doReturn(List.of()).when(replacement).getRecipes();
            when(level.getRecipeManager()).thenReturn(replacement);
            assertFalse(RecipeIndex.publishBuildResult(current, result));
            assertFalse(RecipeIndex.isReady(level));

            var oldEpoch = newSession(level);
            RecipeIndex.invalidate();
            assertFalse(RecipeIndex.publishBuildResult(oldEpoch, result));
            assertFalse(RecipeIndex.isReady(level));
            assertTrue(RecipeIndex.publishBuildResult(newSession(level), result));
            assertFalse(RecipeIndex.publishBuildResult(oldEpoch, result));
            assertTrue(RecipeIndex.isReady(level));
        });
    }

    @Test @Timeout(10) void incompleteBackgroundFinalizeIsPolledWithoutWaiting() throws Exception {
        withServer((level, manager) -> {
            RecipeIndex.warmUp(level);
            var active = RsiTestKit.findField(RecipeIndex.class, "activeBuild");
            var session = (BuildSession) active.get(null);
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

    @Test void backgroundFinalizeOnlyCopiesOpaqueRecipeReferencesAndFreezesContainers() throws Exception {
        Recipe<?> recipe = mock(Recipe.class);
        var recipeId = id("result");
        var output = mcMat("diamond");
        var projected = new HashMap<>(Map.of(output, List.of(new RecipeNode(recipeId, output, 1, List.of()))));
        var input = new BuildInput(new HashMap<>(Map.of(Items.DIAMOND, List.of(new RecipeCatalogEntry(recipe, ModType.GENERIC, recipeId)))),
                projected, Map.of(), Set.of(), Set.of(), Map.of(), Map.of(output.itemId(), Set.of(recipeId)));
        var result = CompletableFuture.supplyAsync(() ->
                PlanningThreadContext.runInBackground(() -> RecipeIndex.finalizeBuild(input))).get(5, TimeUnit.SECONDS);
        verifyNoInteractions(recipe);
        projected.clear();
        assertEquals(1, result.graph().recipesById().size());
        assertTrue(result.incompatibleOutputs().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> result.index().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.index().get(Items.DIAMOND).clear());
    }

    @Test void oneProjectedProducerDoesNotHideOtherRecipesOrUnprojectedSecondaryOutputs() {
        ResourceLocation pureId = id("pure"), typedId = id("typed"), secondary = id("minecraft:emerald");
        var output = mcMat("diamond");
        var result = RecipeIndex.finalizeBuild(new BuildInput(Map.of(),
                Map.of(output, List.of(new RecipeNode(pureId, output, 1, List.of()))),
                Map.of(), Set.of(), Set.of(), Map.of(),
                Map.of(output.itemId(), Set.of(pureId, typedId), secondary, Set.of(pureId))));
        assertEquals(Set.of(output.itemId(), secondary), result.incompatibleOutputs());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false}) @Timeout(30)
    void endCraftingPartialNbtIsCapturedBeforeLongChainRunsInBackground(boolean matchingStock) throws Exception {
        withServer((level, manager) -> {
            UntilEternityRSModule.INSTANCE.registerModType();
            var required = new CompoundTag();
            required.putInt("level", 2);
            var recipe = spy(new EndCraftingRecipe(id("end_crafting"), 1, 1,
                    List.of(new EndCraftingIngredient(Ingredient.of(Items.DIAMOND, Items.EMERALD), required)),
                    new ItemStack(Items.NETHER_STAR, 4)));
            doReturn(RecipeType.CRAFTING).when(recipe).getType();
            doReturn(RecipeSerializer.SHAPED_RECIPE).when(recipe).getSerializer();
            doReturn(List.of(recipe)).when(manager).getRecipes();
            var handler = new EndCraftingRecipeHandler();
            try (var handlers = mockStatic(ModRecipeHandlers.class)) {
                claim(handlers, recipe, handler);
                handlers.when(() -> ModRecipeHandlers.tryGetResultItem(recipe, RegistryAccess.EMPTY))
                        .thenAnswer(c -> handler.getResultItem(recipe, RegistryAccess.EMPTY));
                assertTrue(RecipeIndex.isBackgroundProjectable(recipe));
                var session = newSession(level);
                session.advance(1L, tickClock());
                assertEquals(1, session.projected.size());
                var captured = session.projected.values().iterator().next().get(0);
                assertEquals(NbtMatchMode.PARTIAL, captured.inputs().get(0).nbtMatchMode());
                assertEquals(2, captured.inputs().get(0).alternatives().size());
                assertEquals(4, captured.outputCount());

                int chainLength = 1024, repeats = 1000;
                var nodes = new HashMap<>(session.projected);
                var previous = captured.output();
                var targetId = captured.recipeId();
                for (int i = 0; i < chainLength; i++) {
                    targetId = id("long_chain_" + i);
                    var output = new MaterialRef(targetId, "");
                    nodes.put(output, List.of(new RecipeNode(targetId, output, 1, List.of(ing(1, previous)))));
                    previous = output;
                }
                var actual = required.copy();
                actual.putString("owner", "test");
                if (!matchingStock) actual.putInt("level", 1);
                var stock = Map.of(new StackKey(Items.EMERALD, actual.toString()), (long) repeats / 4);
                clearInvocations(recipe, level);
                var routed = routePlan(snapshot(targetId, stock, new ImmutableRecipeGraph(nodes)),
                        stock, Set.of(), repeats, chainLength + 2, 100_000, 10_000, 10_000);
                assertNotNull(routed.plan(), "不能因多候选子集 NBT 材料让整条长链回退同步解析");
                assertEquals(matchingStock, routed.plan().feasible());
                if (matchingStock) {
                    assertEquals(chainLength, routed.plan().steps().size());
                    assertEquals(repeats / 4, routed.plan().steps().stream()
                            .filter(s -> s.recipeId().equals(captured.recipeId())).findFirst().orElseThrow().batches());
                }
                verifyNoInteractions(recipe, level);
            }
        });
    }

    // ── Local Builders & Fixtures ──

    private static MaterialRef matOf(ItemStack s) { return ImmutableRecipeGraphProjector.material(s, true); }
    private static LongSupplier tickClock() { return new AtomicLong()::getAndIncrement; }
    private static ShapelessRecipe shapeless(String rid, ItemStack out, Ingredient... ins) { return new ShapelessRecipe(id(rid), "", CraftingBookCategory.MISC, out, NonNullList.of(Ingredient.EMPTY, ins)); }
    private static BuildResult emptyResult() { return RecipeIndex.finalizeBuild(new BuildInput(Map.of(), Map.of(), Map.of(), Set.of(), Set.of(), Map.of(), Map.of())); }
    private static PlanningSnapshot snapshot(ResourceLocation targetId, Map<StackKey, Long> stock, ImmutableRecipeGraph g) { return new PlanningSnapshot(UUID.randomUUID(), 1L, 1L, targetId, stock, Map.of(), g, "storage", "machines", false); }
    private static void addVirtual(VirtualRecipeCatalogs.Capture c, Recipe<?> r) { c.entries().computeIfAbsent(Items.PAPER, i -> new ArrayList<>()).add(new RecipeCatalogEntry(r, ModType.GENERIC, id("virtual"))); }
    private static BuildSession newSession(ServerLevel level, VirtualRecipeCatalogs reg) throws Exception { return new BuildSession(level, RsiTestKit.findField(RecipeIndex.class, "buildEpoch").getLong(null), reg); }
    private static BuildSession newSession(ServerLevel level) throws Exception { return new BuildSession(level, RsiTestKit.findField(RecipeIndex.class, "buildEpoch").getLong(null)); }

    private static BuildResult buildSession(ServerLevel level, VirtualRecipeCatalogs registry) throws Exception {
        var session = newSession(level, registry);
        assertTrue(session.advance(Long.MAX_VALUE));
        return RecipeIndex.finalizeBuild(session.input());
    }

    private static BuildResult publishSession(ServerLevel level, VirtualRecipeCatalogs registry) throws Exception {
        var session = newSession(level, registry);
        assertTrue(session.advance(Long.MAX_VALUE));
        var result = RecipeIndex.finalizeBuild(session.input());
        assertTrue(RecipeIndex.publishBuildResult(session, result));
        return result;
    }

    private static CraftPlanGraph planValidatedGraph(ImmutableRecipeGraph g, Map<StackKey, Long> stock, ItemStack out, long qty, Item outItem) {
        var plan = PureRecipePlanner.resolve(g, ImmutableRecipeGraphProjector.projectAvailability(stock), List.of(ing(qty, matOf(out))), 100);
        assertTrue(plan.feasible());
        var graph = PurePlanGraphAdapter.toInputGraph(plan, stock, List.of(new ScaledIngredientSpec(Ingredient.of(outItem), qty, InputConsumption.consumed())));
        CraftPlanValidator.validate(graph);
        return graph;
    }

    private static void claim(MockedStatic<ModRecipeHandlers> handlers, Recipe<?> recipe, ModRecipeHandler handler) {
        handlers.when(() -> ModRecipeHandlers.claimFor(recipe))
                .thenReturn(new ModRecipeHandlers.Claim(handler, handler == null ? List.of() : List.of(handler)));
    }

    private static MockedConstruction<IronSpellBooksRecipeCatalog.IncrementalCatalog> mockIronCatalog(
            List<IronSpellBooksRecipe> spells, List<IronSpellBooksRecipe> alchemists, Boolean first, Boolean... rest) {
        return mockConstruction(IronSpellBooksRecipeCatalog.IncrementalCatalog.class, (c, ctx) -> {
            when(c.advance(any(BooleanSupplier.class))).thenReturn(first, rest);
            when(c.spellRecipes()).thenReturn(spells);
            when(c.alchemistRecipes()).thenReturn(alchemists);
        });
    }

    private static AsyncPurePlanningService.RoutedPlan routePlan(PlanningSnapshot snap, Map<StackKey, Long> stock,
            Set<ResourceLocation> incompat, int repeats, int depth, int steps, int search, int timeoutMs) throws Exception {
        var answer = new CompletableFuture<AsyncPurePlanningService.RoutedPlan>();
        try (var coord = new AsyncPlanningCoordinator(1, 1)) {
            new AsyncPurePlanningService(coord).submitRouted(snap,
                    AsyncPurePlanningService.RouteInputs.fromItems(stock, 128, Set.of(), Set.of(), incompat),
                    repeats, Runnable::run, depth, steps, search, timeoutMs, answer::complete, answer::completeExceptionally);
            return answer.get(15, TimeUnit.SECONDS);
        }
    }

    @Test void inputFreeCustomCraftingRecipeIsExcludedFromIndexAndRecursiveStickPlanning() throws Exception {
        withServer((level, manager) -> {
            var boatPlate = new CustomRecipe(id("recraft_boat_plate"), CraftingBookCategory.MISC) {
                @Override public boolean matches(CraftingContainer container, Level lvl) { return false; }
                @Override public ItemStack assemble(CraftingContainer container, RegistryAccess registries) { return ItemStack.EMPTY; }
                @Override public ItemStack getResultItem(RegistryAccess registries) { return new ItemStack(Items.STRIPPED_SPRUCE_LOG, 5); }
                @Override public boolean canCraftInDimensions(int width, int height) { return true; }
                @Override public RecipeSerializer<?> getSerializer() { return RecipeSerializer.SHAPELESS_RECIPE; }
            };
            var planks = shapeless("spruce_planks", new ItemStack(Items.SPRUCE_PLANKS, 4), Ingredient.of(Items.STRIPPED_SPRUCE_LOG));
            var sticks = shapeless("sticks", new ItemStack(Items.STICK, 4), Ingredient.of(Items.SPRUCE_PLANKS), Ingredient.of(Items.SPRUCE_PLANKS));
            doReturn(List.of(boatPlate, planks, sticks)).when(manager).getRecipes();

            BuildResult result = buildSession(level, new VirtualRecipeCatalogs());
            assertFalse(result.index().containsKey(Items.STRIPPED_SPRUCE_LOG));
            assertFalse(result.graph().recipesById().containsKey(boatPlate.getId()));
            assertTrue(result.graph().recipesById().containsKey(planks.getId()));
            assertTrue(result.graph().recipesById().containsKey(sticks.getId()));

            // 只有 2 个去皮云杉原木时，下单 1024 根木棍绝不能借助空原料特殊配方凑齐。
            var stock = Map.of(ImmutableRecipeGraphProjector.material(new ItemStack(Items.STRIPPED_SPRUCE_LOG), false), 2L);
            var demand = List.of(new IngredientRef(
                    List.of(ImmutableRecipeGraphProjector.material(new ItemStack(Items.STICK), false)), 1024L));
            assertFalse(PureRecipePlanner.resolve(result.graph(), stock, demand, 30).feasible());
        });
    }

    private static IronSpellBooksRecipe ironRecipe(String path) {
        var r = mock(IronSpellBooksRecipe.class);
        when(r.getId()).thenReturn(id(path));
        when(r.machine()).thenReturn(IronSpellBooksRecipe.Machine.SCROLL_FORGE);
        when(r.getResultItem(any())).thenReturn(new ItemStack(Items.PAPER));
        when(r.getIngredients()).thenReturn(NonNullList.create());
        return r;
    }

    private static Recipe<?> recipe(String name) {
        Recipe<?> r = mock(Recipe.class);
        when(r.getId()).thenReturn(id(name));
        return r;
    }

    private static void withServer(ServerWork work) throws Exception {
        var env = RsiTestKit.mockEnv();
        doReturn(List.of()).when(env.recipes()).getRecipes();
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var modList = mockStatic(ModList.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(env.server());
            modList.when(ModList::get).thenReturn(mock(ModList.class));
            RecipeIndex.invalidate();
            try { work.run(env.level(), env.recipes()); } finally { RecipeIndex.invalidate(); }
        }
    }

    @FunctionalInterface private interface ServerWork { void run(ServerLevel level, RecipeManager manager) throws Exception; }
}
