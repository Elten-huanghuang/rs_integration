package com.huanghuang.rsintegration.crafting.plan.client;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.*;
import com.huanghuang.rsintegration.client.recipe.JeiNetworkItemCache;
import com.huanghuang.rsintegration.client.recipe.screen.JeiCraftingPlanContext;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.ParallelPlan;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.PlanStep.TraceInput;
import com.huanghuang.rsintegration.crafting.plan.PlanStep.TraceSource;
import com.huanghuang.rsintegration.crafting.plan.client.PlanPopovers.Kind;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.*;
import com.huanghuang.rsintegration.crafting.tree.JeiSubtreeBuilder;
import com.huanghuang.rsintegration.crafting.ui.*;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.mixin.minecraft.CraftFailureReportClickMixin;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.client.GameNarrator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.huanghuang.rsintegration.crafting.plan.PreviewInventoryTestFixtures.initial;
import static com.huanghuang.rsintegration.crafting.plan.PreviewInventoryTestFixtures.plan;
import static com.huanghuang.rsintegration.crafting.plan.client.PlanQuantityControls.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CraftingPlanConsolidatedTest1 {
    @Nested class CraftingPlanCancelButtonTest extends BootstrapTest {
        @TempDir Path dir;

        @Test void bottomRightCancelDiscardsThePreviewWhileClosingKeepsIt() {
            var mat = new ItemStack(Items.IRON_INGOT);
            var pl = new PlanResponse(false, "", new ItemStack(Items.PISTON), List.of(),
                    Map.of(IngredientKey.of(mat), new PlanResponse.Availability(10, 0)), List.of("minecraft:iron_ingot"), "minecraft:piston");
            Runnable parent = mock(Runnable.class); Minecraft game = mock(Minecraft.class); Font font = mock(Font.class);
            when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(c -> c.getArgument(0));
            when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(c -> c.getArgument(0));
            RsiTestKit.setField(game, "font", font);
            when(game.getNarrator()).thenReturn(mock(GameNarrator.class)); when(game.getSoundManager()).thenReturn(mock(SoundManager.class));
            RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.COMMON_SPEC.setConfig(CommentedConfig.inMemory());
            try (var games = mockStatic(Minecraft.class); var mods = mockStatic(ModList.class);
                 var paths = mockStatic(ClientPlanningPreferences.class); var en = mockStatic(JeiSubtreeBuilder.class)) {
                games.when(Minecraft::getInstance).thenReturn(game); mods.when(ModList::get).thenReturn(mock(ModList.class));
                paths.when(ClientPlanningPreferences::preferencesPath).thenReturn(dir.resolve("preferences.json"));
                PlanBackgroundClient.remember(41, pl); new CraftingPlanScreen(pl, 41, null, parent).onClose();
                assertTrue(PlanBackgroundClient.contains(41)); verify(parent).run();
                PlanBackgroundClient.remember(42, pl); var cancelled = new CraftingPlanScreen(pl, 42, null, parent);
                cancelled.init(game, 960, 540);
                var btn = cancelled.children().stream().filter(PlanUiButton.class::isInstance).map(PlanUiButton.class::cast)
                        .filter(w -> w.getMessage().getContents() instanceof TranslatableContents t && t.getKey().equals("rsi.plan.cancel")).findFirst().orElseThrow();
                assertNotNull(JeiCraftingPlanContext.INSTANCE.demand(mat, JeiNetworkItemCache.INSTANCE));
                assertTrue(cancelled.mouseClicked(btn.getX() + 1, btn.getY() + 1, 0)); cancelled.removed();
                verify(parent, times(2)).run(); assertFalse(PlanBackgroundClient.contains(42));
                assertFalse(PlanningProgressTracker.acceptsResponse(42));
                assertNull(JeiCraftingPlanContext.INSTANCE.demand(mat, JeiNetworkItemCache.INSTANCE));
                assertTrue(PlanBackgroundClient.contains(41));
            } finally { PlanBackgroundClient.clear(); PlanningProgressTracker.clear(); JeiCraftingPlanContext.INSTANCE.clear(); }
        }
    }

    @Nested class CraftingPlanQuantityTest {
        @Test void stackButtonSetsOneToSixtyFourThenAddsSixtyFour() {
            assertEquals(64L, applyOffset(1, 64)); assertEquals(128L, applyOffset(64, 64)); assertEquals(192L, applyOffset(128, 64));
            assertEquals(67L, applyOffset(3, 64)); assertEquals(Integer.MAX_VALUE + 64L, applyOffset(Integer.MAX_VALUE, 64));
        }
        @Test void otherButtonsKeepTheirExistingBehavior() {
            assertEquals(1L, applyOffset(128, 0)); assertEquals(2L, applyOffset(1, 1)); assertEquals(11L, applyOffset(1, 10)); assertEquals(59L, applyOffset(64, -5));
        }
        @Test void focusedInputUsesLongerDebounceAndFlushesOnceTimerExpiresWithValidValue() {
            assertEquals(INPUT_DEBOUNCE_TICKS, debounceTicks(true)); assertEquals(BUTTON_DEBOUNCE_TICKS, debounceTicks(false));
            assertFalse(shouldFlushRefresh(22, 21, true, false)); assertTrue(shouldFlushRefresh(22, 22, true, false)); assertTrue(shouldFlushRefresh(22, 30, true, false));
            assertFalse(shouldFlushRefresh(22, 22, true, true)); assertTrue(shouldFlushRefresh(22, 22, false, true)); assertFalse(shouldFlushRefresh(-1, 50, false, false));
        }
        @Test void unfocusShortensRemainingInputDebounceWithoutDelayingSoonerSchedule() {
            assertEquals(14, shortenRefreshTick(22, 10)); assertEquals(12, shortenRefreshTick(12, 10)); assertEquals(14, shortenRefreshTick(-1, 10));
        }
    }

    @Nested class PlanPopoverTest {
        private final PlanPopovers.Actions actions = mock(PlanPopovers.Actions.class);
        private final PlanPopovers popovers = new PlanPopovers(actions);
        private final Rect anchor = new Rect(710, 100, 200, 20);
        private final PlanWorkspaceLayout layout = PlanWorkspaceLayout.create(960, 540, true, 240);
        private PlanPopovers.View view(List<MachineCandidateView> c) { return new PlanPopovers.View(layout, anchor, MaterialSourceSelection.ALL, false, c, MachineSelectionMode.AUTO, -1, false, false); }

        @Test void escapeClosesThePopoverAfterOpeningReleasesCompetingFocus() {
            var search = mock(EditBox.class); var ts = mock(PlanTreeSearchPanel.class); var unfocus = mock(Runnable.class);
            popovers.toggle(Kind.SOURCES, search, ts, unfocus);
            verify(search).setFocused(false); verify(ts).close(); verify(unfocus).run();
            assertTrue(popovers.keyPressed(GLFW.GLFW_KEY_ESCAPE)); assertFalse(popovers.isOpen()); assertFalse(popovers.keyPressed(GLFW.GLFW_KEY_ESCAPE));
        }
        @Test void clickingTheTriggerClosesWithoutReopeningAndOtherOutsideClicksFallThrough() {
            var v = view(List.of()); popovers.toggle(Kind.QUANTITY, null, null, () -> {});
            assertTrue(popovers.click(v, null, anchor.right() - 1, anchor.y() + 1, 0)); assertFalse(popovers.isOpen());
            popovers.toggle(Kind.QUANTITY, null, null, () -> {});
            assertFalse(popovers.click(v, null, 50, 50, 0)); assertFalse(popovers.isOpen()); verifyNoInteractions(actions);
        }
        @Test void scrolledMachineClickSelectsTheVisibleCandidateAndSwitchesFromAuto() {
            var sels = new ArrayList<Map.Entry<MachineSelectionMode, Integer>>();
            when(actions.selectMachine()).thenReturn((m, i) -> sels.add(Map.entry(m, i)));
            var v = view(Collections.nCopies(8, mock(MachineCandidateView.class))); popovers.toggle(Kind.MACHINES, null, null, () -> {});
            assertTrue(popovers.scroll(v, 710, 180, -2)); assertTrue(popovers.click(v, mock(Font.class), 710, 180, 0));
            assertEquals(List.of(Map.entry(MachineSelectionMode.PREFERRED, 2)), sels); assertTrue(popovers.isOpen(Kind.MACHINES));
        }
    }

    @Nested class CycleTraceAndLangFormatTest extends BootstrapTest {
        @Test void purePlannerRecordsConcreteCycleChainAndRecipes() {
            MaterialRef ing = RsiTestKit.mcMat("iron_ingot"), blk = RsiTestKit.mcMat("iron_block");
            var g = new ImmutableRecipeGraph(Map.of(ing, List.of(new RecipeNode(RsiTestKit.id("block_to_ingot"), ing, 9, List.of(RsiTestKit.ing(1, blk)))),
                    blk, List.of(new RecipeNode(RsiTestKit.id("ingot_to_block"), blk, 1, List.of(RsiTestKit.ing(9, ing))))));
            var r = PureRecipePlanner.resolveConfigured(g, Map.of(), List.of(RsiTestKit.ing(1, blk)), 64, 1000, 1000, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
            assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, r.feasibility()); assertEquals(PureRecipePlanner.FailureReason.CYCLE, r.failureReason());
            assertNotNull(r.cycleTrace()); assertNotNull(r.cycleTrace().blockedMaterial());
            var ch = r.cycleTrace().materialChain(); assertTrue(ch.size() >= 2); assertEquals(ch.get(0), ch.get(ch.size() - 1));
            assertTrue(ch.contains(blk) && ch.contains(ing)); assertFalse(r.cycleTrace().involvedRecipes().isEmpty());
        }

        @Test void treeTooltipPercentSignsAndTranslationKeysStayConsistent() throws IOException {
            Map<String, Set<String>> keys = new LinkedHashMap<>();
            for (String loc : List.of("zh_cn", "en_us")) {
                try (var rd = Files.newBufferedReader(Path.of("src/main/resources/assets/rs_integration/lang", loc + ".json"))) {
                    var json = JsonParser.parseReader(rd).getAsJsonObject();
                    for (String k : List.of("rsi.plan.tree_help", "rsi.plan.tooltip.tree_lod")) {
                        String f = String.format(json.get(k).getAsString());
                        assertTrue(f.contains("65%")); assertFalse(f.contains("65%%"));
                    }
                    keys.put(loc, json.keySet().stream().filter(k -> k.startsWith("rsi.plan.") || k.startsWith("rsi.theme.")).collect(Collectors.toSet()));
                }
            }
            assertEquals(keys.get("zh_cn"), keys.get("en_us"));
        }
    }

    @Nested class ParallelPlanTest extends BootstrapTest {
        private static ParallelPlan furnacePlan(long cat) {
            return new ParallelPlan(List.of(new ParallelPlan.WorkerShare(BlockPos.ZERO, "vanilla_furnace", 2, 2, 0),
                    new ParallelPlan.WorkerShare(new BlockPos(1, 0, 0), "vanilla_furnace", 1, 1, 0)), 3, 3, cat, null);
        }
        private static PlanStep step(String id, ItemStack out, ItemStack in, DemandRole role, ParallelPlan pp) {
            return new PlanStep(ResourceLocation.parse(id), out, 3, List.of(in), List.of(), null, 0, false, 0, 0, List.of(), List.of(role), pp);
        }

        @Test void shareSummaryUsesStableTwoPlusOneOrder() {
            var p = furnacePlan(0); assertEquals("2+1", p.shareSummary()); assertEquals(2, p.workerCount()); assertEquals(3, p.totalOperations());
        }
        @Test void fuelAndCatalystTotalsComeFromTheWorkerSnapshot() {
            assertEquals(3L, step("minecraft:iron_ingot", new ItemStack(Items.IRON_INGOT), new ItemStack(Items.COAL), DemandRole.FUEL, furnacePlan(0)).totalInputCount(0, 3));
        }
        @Test void catalystCountMultipliesByWorkerCountInsteadOfBatches() {
            assertEquals(2L, step("minecraft:iron_ingot", new ItemStack(Items.IRON_INGOT), new ItemStack(Items.COAL), DemandRole.CATALYST, furnacePlan(1)).totalInputCount(0, 3));
        }
        @Test void durabilityCountMultipliesByWorkerCount() {
            var pp = new ParallelPlan(List.of(new ParallelPlan.WorkerShare(BlockPos.ZERO, "farmersdelight:cutting_board", 2, 0, 0, 1),
                    new ParallelPlan.WorkerShare(new BlockPos(1, 0, 0), "farmersdelight:cutting_board", 1, 0, 0, 1)), 3, 0L, 0L, 2L, null);
            assertEquals(2L, step("farmersdelight:cutting_board", new ItemStack(Items.IRON_SWORD), new ItemStack(Items.IRON_SWORD), DemandRole.DURABILITY, pp).totalInputCount(0, 3));
            assertEquals(2L, pp.reusableItems());
        }
    }

    @Nested class PendingMaterialChoiceTest extends BootstrapTest {
        @TempDir Path dir;

        @Test void failedPreviewRestoresOnlyItsLockAndDoesNotOverwriteStoredPreferences() {
            Path p = dir.resolve("preferences.json"); CraftingPlanPreferences.saveIngredientChoice(p, "planks", new ItemStack(Items.OAK_PLANKS));
            Map<String, ItemStack> locks = new LinkedHashMap<>(Map.of("planks", new ItemStack(Items.OAK_PLANKS), "other", new ItemStack(Items.DIAMOND)));
            var ch = new PendingMaterialChoice(locks, "planks", new ItemStack(Items.BIRCH_PLANKS, 64));
            assertEquals(Items.BIRCH_PLANKS, locks.get("planks").getItem()); assertEquals(1, locks.get("planks").getCount());
            assertEquals(Items.OAK_PLANKS, CraftingPlanPreferences.load(p).ingredientChoices().get("planks").getItem());
            ch.rollback(locks); assertEquals(Items.OAK_PLANKS, locks.get("planks").getItem()); assertEquals(Items.DIAMOND, locks.get("other").getItem());
        }
        @Test void automaticSelectionOverridesStoredPreferenceDuringPreviewAndCommitsAfterSuccess() {
            Path p = dir.resolve("preferences.json");
            CraftingPlanPreferences.saveOutputDestination(p, OutputDestination.PLAYER_INVENTORY);
            CraftingPlanPreferences.saveIngredientChoice(p, "planks", new ItemStack(Items.OAK_PLANKS));
            var ch = new PendingMaterialChoice(new LinkedHashMap<>(), "planks", ItemStack.EMPTY);
            var prev = ch.preview(CraftingPlanPreferences.load(p));
            assertFalse(prev.ingredientChoices().containsKey("planks")); assertEquals(OutputDestination.PLAYER_INVENTORY, prev.outputDestination());
            assertTrue(CraftingPlanPreferences.load(p).ingredientChoices().containsKey("planks"));
            ch.commit(p); assertFalse(CraftingPlanPreferences.load(p).ingredientChoices().containsKey("planks"));
        }
    }

    @Nested class PlanBackgroundCommandTest extends BootstrapTest {
        @AfterEach void clear() { PlanBackgroundClient.clear(); }
        private static CommandDispatcher<CommandSourceStack> dispatcher() {
            var d = new CommandDispatcher<CommandSourceStack>(); PlanBackgroundClient.registerClientCommand(new RegisterClientCommandsEvent(d, mock(CommandBuildContext.class))); return d;
        }
        private static Style runCmd(String c) { return Style.EMPTY.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, c)); }
        private static CallbackInfoReturnable<Boolean> click(Style s) {
            var cb = new CallbackInfoReturnable<Boolean>("handleComponentClicked", true);
            RsiTestKit.call(new CraftFailureReportClickMixin() {}, "rsIntegration$openLocalFailureReport", s, cb); return cb;
        }

        @Test void readyLinkRunsClientDispatcherAndOpensTheExactCachedRequest() {
            PlanBackgroundClient.remember(45, mock(PlanResponse.class)); var sel = mock(PlanResponse.class); PlanBackgroundClient.remember(46, sel);
            Style link = PlanBackgroundClient.readyMessage(Component.literal("破灭魔王剑"), 46).getSiblings().stream().map(Component::getStyle).filter(s -> s.getClickEvent() != null).findFirst().orElseThrow();
            var d = dispatcher(); var src = mock(CommandSourceStack.class); var mc = mock(Minecraft.class); mc.player = mock(LocalPlayer.class);
            try (var pr = mockStatic(ClientPlanningPreferences.class); var g = mockStatic(Minecraft.class); var cmd = mockStatic(ClientCommandHandler.class); var keys = mockStatic(Screen.class);
                 var scrs = mockConstruction(CraftingPlanScreen.class, (sc, ctx) -> { assertSame(sel, ctx.arguments().get(0)); assertEquals(46L, ctx.arguments().get(1)); })) {
                pr.when(ClientPlanningPreferences::preferencesPath).thenReturn(Path.of("build", "test-plan-command.json"));
                g.when(Minecraft::getInstance).thenReturn(mc);
                cmd.when(() -> ClientCommandHandler.runCommand("rsi_plan open 46")).thenAnswer(c -> d.execute(c.getArgument(0, String.class), src) == 1);
                var cb = click(link); assertTrue(cb.isCancelled()); assertEquals(Boolean.TRUE, cb.getReturnValue());
                cmd.verify(() -> ClientCommandHandler.runCommand("rsi_plan open 46"));
                assertEquals(1, scrs.constructed().size()); verify(mc).setScreen(scrs.constructed().get(0)); verifyNoInteractions(src, mc.player);
                keys.when(Screen::hasShiftDown).thenReturn(true); assertFalse(click(link).isCancelled()); assertEquals(1, scrs.constructed().size());
            }
        }
        @Test void removedPlanReportsExpiryWithoutTryingToOpenAnotherPlan() throws Exception {
            PlanBackgroundClient.remember(45, mock(PlanResponse.class)); PlanBackgroundClient.remember(46, mock(PlanResponse.class)); PlanBackgroundClient.dismiss(46);
            var src = mock(CommandSourceStack.class); assertEquals(0, dispatcher().execute("rsi_plan open 46", src));
            verify(src).sendFailure(Component.translatable("rsi.plan.background.expired")); assertTrue(PlanBackgroundClient.contains(45));
        }
        @Test void unhandledLocalCommandIsConsumedAndReportsExpiry() {
            var mc = mock(Minecraft.class); mc.player = mock(LocalPlayer.class); Gui gui = mock(Gui.class); ChatComponent chat = mock(ChatComponent.class);
            RsiTestKit.setField(mc, "gui", gui); when(gui.getChat()).thenReturn(chat);
            try (var g = mockStatic(Minecraft.class); var cmd = mockStatic(ClientCommandHandler.class)) {
                g.when(Minecraft::getInstance).thenReturn(mc); assertTrue(PlanBackgroundClient.handleClick(runCmd("/rsi_plan open 46")));
                verify(chat).addMessage(CraftChatNotifier.format(CraftChatNotifier.Level.WARN, "rsi.plan.background.expired")); verifyNoInteractions(mc.player);
            }
        }
        @Test void bridgeOnlyMatchesPlanRunCommandsWithAnExactCommandName() {
            assertEquals("rsi_plan open 46", PlanBackgroundClient.localCommand(runCmd("/rsi_plan open 46")));
            assertEquals("rsi_plan tasks", PlanBackgroundClient.localCommand(runCmd("/rsi_plan tasks")));
            assertEquals("rsi_plan", PlanBackgroundClient.localCommand(runCmd("/rsi_plan")));
            assertNull(PlanBackgroundClient.localCommand(null)); assertNull(PlanBackgroundClient.localCommand(Style.EMPTY));
            assertNull(PlanBackgroundClient.localCommand(runCmd("/rsi_plan_other open 46"))); assertNull(PlanBackgroundClient.localCommand(runCmd("/other_mod open 46")));
            assertNull(PlanBackgroundClient.localCommand(Style.EMPTY.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/rsi_plan open 46"))));
        }
    }

    @Nested class PlanExtensionViewStateTest extends BootstrapTest {
        private static PlanResponse graphPlan(PlanGraphView graph, Map<IngredientKey, PlanResponse.Availability> materials) {
            return new PlanResponse(false, "target", new ItemStack(Items.DIAMOND), List.of(), materials, List.of(),
                    "test:route_gap", null, null, 0, 0, 0, List.of(), 1,
                    null, null, null, 0L, false, false, false, null, Set.of(), Map.of(), null, graph);
        }

        @Test void inventoryChangesKeepPlanIdButRejectOldAndOutOfOrderPublications() {
            ItemStack iron = new ItemStack(Items.IRON_INGOT); var pl = plan(List.of(initial(iron, 3)), List.of(), Map.of());
            var st = new PlanExtensionViewState(); var ctxs = new ArrayList<Context>(); var pubs = new ArrayList<Consumer<Decoration>>(); var q = new ArrayList<Runnable>();
            Map<ResourceLocation, Provider> provs = Map.of(ResourceLocation.tryParse("test:display"), (c, p) -> { ctxs.add(c); pubs.add(p); });
            var sel = new MaterialSourceSelection(true, false, false);
            st.update(pl, sel, false, q::add, provs);
            assertEquals(Set.of(Source.INVENTORY), ctxs.get(0).enabledSources()); assertEquals(IntegrationResourceKey.item(iron), ctxs.get(0).initialMaterials().get(0).key());
            pubs.get(0).accept(new Decoration(List.of("original"), Map.of())); q.remove(0).run(); assertEquals(List.of("original"), st.summaries());
            st.update(pl, sel, true, q::add, provs); assertEquals(ctxs.get(0).planId(), ctxs.get(1).planId()); assertEquals(1L, ctxs.get(1).inventoryRevision());
            pubs.get(0).accept(new Decoration(List.of("old inventory"), Map.of())); pubs.get(1).accept(new Decoration(List.of("old publication"), Map.of())); pubs.get(1).accept(new Decoration(List.of("new publication"), Map.of()));
            q.remove(2).run(); q.forEach(Runnable::run); q.clear(); assertEquals(List.of("new publication"), st.summaries());
            st.newPlan(); st.update(pl, sel, false, q::add, provs); assertNotEquals(ctxs.get(0).planId(), ctxs.get(2).planId());
            pubs.get(1).accept(new Decoration(List.of("previous plan"), Map.of())); q.remove(0).run(); assertTrue(st.summaries().isEmpty());
        }

        @Test void routeGapsUseGraphUnresolvedConsumablesAndRejectEmptyUnresolvedRoot() {
            ItemStack iron = new ItemStack(Items.IRON_INGOT);
            ItemStack catalyst = new ItemStack(Items.GOLD_INGOT);
            var st = new PlanExtensionViewState();
            var ctxs = new ArrayList<Context>();
            Map<ResourceLocation, Provider> provs = Map.of(ResourceLocation.parse("test:display"), (c, p) -> ctxs.add(c));
            var sel = new MaterialSourceSelection(true, false, false);

            // 模拟完整计划中实时库存变动，使已分配催化剂在 materials 中出现缺口，routeGaps 仍只保留图内未分配消耗品。
            var graph = new PlanGraphView(1, List.of(), List.of(), List.of(
                    new PlanGraphView.RootView(iron, 3, 3, List.of(), DemandRole.CONSUMED.ordinal()),
                    new PlanGraphView.RootView(catalyst, 1, 0,
                            List.of(new PlanGraphView.RootEdgeView(new PlanGraphView.SourceView(true, -1, -1), catalyst, 1)),
                            DemandRole.CATALYST.ordinal())),
                    List.of(), List.of());
            var materials = Map.of(
                    IngredientKey.of(iron), new PlanResponse.Availability(3, 0, 3),
                    IngredientKey.of(catalyst), new PlanResponse.Availability(1, 0, 1));
            st.update(graphPlan(graph, materials), sel, false, Runnable::run, provs);
            assertTrue(ctxs.get(0).complete());
            assertEquals(Map.of(IntegrationResourceKey.item(iron), 3L), ctxs.get(0).routeGaps());

            // 任意未分配根的展示物为空时，整体不提供路线缺口试算。
            var emptyRootGraph = new PlanGraphView(1, List.of(), List.of(), List.of(
                    new PlanGraphView.RootView(iron, 3, 3, List.of(), DemandRole.CONSUMED.ordinal()),
                    new PlanGraphView.RootView(ItemStack.EMPTY, 2, 2, List.of(), DemandRole.CONSUMED.ordinal())),
                    List.of(), List.of());
            st.update(graphPlan(emptyRootGraph, Map.of(IngredientKey.of(iron), new PlanResponse.Availability(3, 0, 3))),
                    sel, false, Runnable::run, provs);
            assertTrue(ctxs.get(1).complete());
            assertEquals(Map.of(), ctxs.get(1).routeGaps());
        }

        @Test void standaloneStepsExtractExtensionAllocationsAndMarkPendingIncomplete() {
            ItemStack iron = new ItemStack(Items.IRON_INGOT);
            ItemStack gold = new ItemStack(Items.GOLD_INGOT);
            ResourceLocation extSource = ResourceLocation.parse("test:ext_source");
            ResourceLocation stepRecipe = ResourceLocation.parse("test:craft");
            var materials = Map.of(
                    IngredientKey.of(iron), new PlanResponse.Availability(4, 4, 0),
                    IngredientKey.of(gold), new PlanResponse.Availability(2, 2, 0));
            var st = new PlanExtensionViewState();
            var ctxs = new ArrayList<Context>();
            Map<ResourceLocation, Provider> provs = Map.of(ResourceLocation.parse("test:display"), (c, p) -> ctxs.add(c));
            var sel = new MaterialSourceSelection(true, false, false);
            var expectedAllocations = List.of(new SourceAllocation(IntegrationResourceKey.item(iron), extSource, 4));

            // 含 PENDING 输入时仍可提取已确认的扩展分配，但整体标记为不完整。
            PlanStep pendingStep = new PlanStep(stepRecipe, new ItemStack(Items.DIAMOND), 1, List.of(iron, gold))
                    .withTraceInputs(List.of(
                            new TraceInput(iron, 4, DemandRole.CONSUMED, -1, TraceSource.EXTENSION, extSource),
                            new TraceInput(gold, 2, DemandRole.CONSUMED, -1, TraceSource.PENDING, null)));
            var pendingPlan = new PlanResponse(true, "target", new ItemStack(Items.DIAMOND), List.of(pendingStep),
                    materials, List.of(), "test:standalone", List.of(), 1, PlanOutcome.READY, List.of());
            st.update(pendingPlan, sel, false, Runnable::run, provs);
            assertFalse(ctxs.get(0).complete());
            assertEquals(expectedAllocations, ctxs.get(0).sourceAllocations());

            // 所有步骤输入来源均已确认且 outcome 完整时，标记为完整并提取扩展分配。
            PlanStep resolvedStep = new PlanStep(stepRecipe, new ItemStack(Items.DIAMOND), 1, List.of(iron, gold))
                    .withTraceInputs(List.of(
                            new TraceInput(iron, 4, DemandRole.CONSUMED, -1, TraceSource.EXTENSION, extSource),
                            new TraceInput(gold, 2, DemandRole.CONSUMED, -1, TraceSource.STOCK, null)));
            var resolvedPlan = new PlanResponse(true, "target", new ItemStack(Items.DIAMOND), List.of(resolvedStep),
                    materials, List.of(), "test:standalone", List.of(), 1, PlanOutcome.READY, List.of());
            st.update(resolvedPlan, sel, false, Runnable::run, provs);
            assertTrue(ctxs.get(1).complete());
            assertEquals(expectedAllocations, ctxs.get(1).sourceAllocations());
        }
    }
}
