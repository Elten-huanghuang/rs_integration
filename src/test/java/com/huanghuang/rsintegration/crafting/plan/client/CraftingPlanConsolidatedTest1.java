package com.huanghuang.rsintegration.crafting.plan.client;
import com.huanghuang.rsintegration.crafting.ui.CraftingPlanPreferences;
import com.huanghuang.rsintegration.crafting.ui.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanUiButton;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressTracker;

import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.ParallelPlan;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Context;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Decoration;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Provider;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Source;
import com.huanghuang.rsintegration.client.recipe.screen.JeiCraftingPlanContext;
import com.huanghuang.rsintegration.client.recipe.JeiNetworkItemCache;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.plan.client.PlanPopovers.Kind;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.JeiSubtreeBuilder;
import com.huanghuang.rsintegration.mixin.minecraft.CraftFailureReportClickMixin;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.brigadier.CommandDispatcher;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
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

import static com.huanghuang.rsintegration.crafting.plan.client.PlanQuantityControls.BUTTON_DEBOUNCE_TICKS;
import static com.huanghuang.rsintegration.crafting.plan.client.PlanQuantityControls.INPUT_DEBOUNCE_TICKS;
import static com.huanghuang.rsintegration.crafting.plan.client.PlanQuantityControls.applyOffset;
import static com.huanghuang.rsintegration.crafting.plan.client.PlanQuantityControls.debounceTicks;
import static com.huanghuang.rsintegration.crafting.plan.client.PlanQuantityControls.shortenRefreshTick;
import static com.huanghuang.rsintegration.crafting.plan.client.PlanQuantityControls.shouldFlushRefresh;
import static com.huanghuang.rsintegration.crafting.plan.PreviewInventoryTestFixtures.initial;
import static com.huanghuang.rsintegration.crafting.plan.PreviewInventoryTestFixtures.plan;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingPlanConsolidatedTest1 {
    @Nested
    class CraftingPlanCancelButtonTest extends BootstrapTest {
        @TempDir Path directory;

        @Test
        void bottomRightCancelDiscardsThePreviewWhileClosingKeepsIt() throws ReflectiveOperationException {
            var material = new ItemStack(Items.IRON_INGOT);
            var plan = new PlanResponse(false, "", new ItemStack(Items.PISTON), List.of(),
                    Map.of(IngredientKey.of(material), new PlanResponse.Availability(10, 0)),
                    List.of("minecraft:iron_ingot"), "minecraft:piston");
            var parent = mock(Runnable.class);
            var game = mock(Minecraft.class);
            var font = mock(Font.class);
            when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> call.getArgument(0));
            when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> call.getArgument(0));
            var fontField = Minecraft.class.getDeclaredField("font");
            fontField.setAccessible(true);
            fontField.set(game, font);
            when(game.getNarrator()).thenReturn(mock(GameNarrator.class));
            when(game.getSoundManager()).thenReturn(mock(SoundManager.class));
            RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.COMMON_SPEC.setConfig(CommentedConfig.inMemory());
            try (var games = mockStatic(Minecraft.class);
                 var mods = mockStatic(ModList.class);
                 var paths = mockStatic(ClientPlanningPreferences.class);
                 var enrichment = mockStatic(JeiSubtreeBuilder.class)) {
                games.when(Minecraft::getInstance).thenReturn(game);
                mods.when(ModList::get).thenReturn(mock(ModList.class));
                paths.when(ClientPlanningPreferences::preferencesPath).thenReturn(directory.resolve("preferences.json"));
                PlanBackgroundClient.remember(41, plan);
                var closed = new CraftingPlanScreen(plan, 41, null, parent);
                closed.onClose();
                assertTrue(PlanBackgroundClient.contains(41));
                verify(parent).run();

                PlanBackgroundClient.remember(42, plan);
                var cancelled = new CraftingPlanScreen(plan, 42, null, parent);
                cancelled.init(game, 960, 540);
                var button = cancelled.children().stream().filter(PlanUiButton.class::isInstance)
                        .map(PlanUiButton.class::cast)
                        .filter(widget -> widget.getMessage().getContents() instanceof TranslatableContents text
                                && text.getKey().equals("rsi.plan.cancel"))
                        .findFirst().orElseThrow();
                assertNotNull(JeiCraftingPlanContext.INSTANCE.demand(material, JeiNetworkItemCache.INSTANCE));
                assertTrue(cancelled.mouseClicked(button.getX() + 1, button.getY() + 1, 0));
                cancelled.removed();
                verify(parent, times(2)).run();
                assertFalse(PlanBackgroundClient.contains(42));
                assertFalse(PlanningProgressTracker.acceptsResponse(42));
                assertNull(JeiCraftingPlanContext.INSTANCE.demand(material, JeiNetworkItemCache.INSTANCE));
                assertTrue(PlanBackgroundClient.contains(41));
            } finally {
                PlanBackgroundClient.clear();
                PlanningProgressTracker.clear();
                JeiCraftingPlanContext.INSTANCE.clear();
            }
        }
    }

    @Nested
    class CraftingPlanQuantityTest {
        @Test
        void stackButtonSetsOneToSixtyFourThenAddsSixtyFour() {
            assertEquals(64L, applyOffset(1, 64));
            assertEquals(128L, applyOffset(64, 64));
            assertEquals(192L, applyOffset(128, 64));
            assertEquals(67L, applyOffset(3, 64));
            assertEquals(Integer.MAX_VALUE + 64L, applyOffset(Integer.MAX_VALUE, 64));
        }

        @Test
        void otherButtonsKeepTheirExistingBehavior() {
            assertEquals(1L, applyOffset(128, 0));
            assertEquals(2L, applyOffset(1, 1));
            assertEquals(11L, applyOffset(1, 10));
            assertEquals(59L, applyOffset(64, -5));
        }

        @Test
        void focusedInputUsesLongerDebounceAndFlushesOnceTimerExpiresWithValidValue() {
            assertEquals(INPUT_DEBOUNCE_TICKS, debounceTicks(true));
            assertEquals(BUTTON_DEBOUNCE_TICKS, debounceTicks(false));

            // 聚焦编辑且已输入有效数字时，到期后必须放行刷新，不再因聚焦永久卡死。
            assertFalse(shouldFlushRefresh(22, 21, true, false));
            assertTrue(shouldFlushRefresh(22, 22, true, false));
            assertTrue(shouldFlushRefresh(22, 30, true, false));

            // 聚焦且输入未完成（空框或 0）时暂停自动发包；一旦失焦则恢复放行。
            assertFalse(shouldFlushRefresh(22, 22, true, true));
            assertTrue(shouldFlushRefresh(22, 22, false, true));
            assertFalse(shouldFlushRefresh(-1, 50, false, false));
        }

        @Test
        void unfocusShortensRemainingInputDebounceWithoutDelayingSoonerSchedule() {
            assertEquals(14, shortenRefreshTick(22, 10));
            assertEquals(12, shortenRefreshTick(12, 10));
            assertEquals(14, shortenRefreshTick(-1, 10));
        }
    }

    @Nested
    class PlanPopoverTest {
        private final PlanPopovers.Actions actions = mock(PlanPopovers.Actions.class);
        private final PlanPopovers popovers = new PlanPopovers(actions);
        private final Rect anchor = new Rect(710, 100, 200, 20);
        private final PlanWorkspaceLayout layout = PlanWorkspaceLayout.create(960, 540, true, 240);

        @Test
        void escapeClosesThePopoverAfterOpeningReleasesCompetingFocus() {
            var search = mock(EditBox.class);
            var treeSearch = mock(PlanTreeSearchPanel.class);
            var unfocusQuantity = mock(Runnable.class);

            popovers.toggle(Kind.SOURCES, search, treeSearch, unfocusQuantity);

            verify(search).setFocused(false);
            verify(treeSearch).close();
            verify(unfocusQuantity).run();
            assertTrue(popovers.keyPressed(GLFW.GLFW_KEY_ESCAPE));
            assertFalse(popovers.isOpen());
            assertFalse(popovers.keyPressed(GLFW.GLFW_KEY_ESCAPE));
        }

        @Test
        void clickingTheTriggerClosesWithoutReopeningAndOtherOutsideClicksFallThrough() {
            var view = view(List.of());
            popovers.toggle(Kind.QUANTITY, null, null, () -> {});
            assertTrue(popovers.click(view, null, anchor.right() - 1, anchor.y() + 1, 0));
            assertFalse(popovers.isOpen());

            popovers.toggle(Kind.QUANTITY, null, null, () -> {});
            assertFalse(popovers.click(view, null, 50, 50, 0));
            assertFalse(popovers.isOpen());
            verifyNoInteractions(actions);
        }

        @Test
        void scrolledMachineClickSelectsTheVisibleCandidateAndSwitchesFromAuto() {
            var selections = new ArrayList<Map.Entry<MachineSelectionMode, Integer>>();
            when(actions.selectMachine()).thenReturn((mode, index) -> selections.add(Map.entry(mode, index)));
            var view = view(Collections.nCopies(8, mock(MachineCandidateView.class)));
            popovers.toggle(Kind.MACHINES, null, null, () -> {});

            assertTrue(popovers.scroll(view, 710, 180, -2));
            assertTrue(popovers.click(view, mock(Font.class), 710, 180, 0));
            assertEquals(List.of(Map.entry(MachineSelectionMode.PREFERRED, 2)), selections);
            assertTrue(popovers.isOpen(Kind.MACHINES));
        }

        private PlanPopovers.View view(List<MachineCandidateView> candidates) {
            return new PlanPopovers.View(layout, anchor, MaterialSourceSelection.ALL, false, candidates,
                    MachineSelectionMode.AUTO, -1, false, false);
        }
    }

    @Nested
    class CycleTraceAndLangFormatTest extends BootstrapTest {

        @Test
        void purePlannerRecordsConcreteCycleChainAndRecipes() {
            MaterialRef ingot = new MaterialRef(new ResourceLocation("minecraft", "iron_ingot"), "");
            MaterialRef block = new MaterialRef(new ResourceLocation("minecraft", "iron_block"), "");

            RecipeNode blockToIngot = new RecipeNode(
                    new ResourceLocation("test", "block_to_ingot"),
                    ingot, 9, List.of(new IngredientRef(List.of(block), 1)));
            RecipeNode ingotToBlock = new RecipeNode(
                    new ResourceLocation("test", "ingot_to_block"),
                    block, 1, List.of(new IngredientRef(List.of(ingot), 9)));

            ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                    ingot, List.of(blockToIngot),
                    block, List.of(ingotToBlock)
            ));

            PureRecipePlanner.Result result = PureRecipePlanner.resolveConfigured(
                    graph, Map.of(), List.of(new IngredientRef(List.of(block), 1)),
                    64, 1000, 1000, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());

            assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, result.feasibility());
            assertEquals(PureRecipePlanner.FailureReason.CYCLE, result.failureReason());
            assertNotNull(result.cycleTrace(), "Cycle failure must include concrete CycleTrace");
            assertNotNull(result.cycleTrace().blockedMaterial());
            assertTrue(result.cycleTrace().materialChain().size() >= 2,
                    "Expected closed cycle chain, got: " + result.cycleTrace().materialChain());
            assertEquals(result.cycleTrace().materialChain().get(0),
                    result.cycleTrace().materialChain().get(result.cycleTrace().materialChain().size() - 1),
                    "Cycle chain should start and end on the same looping material");
            assertTrue(result.cycleTrace().materialChain().contains(block));
            assertTrue(result.cycleTrace().materialChain().contains(ingot));
            assertFalse(result.cycleTrace().involvedRecipes().isEmpty());
        }

        @Test
        void treeTooltipPercentSignsAndTranslationKeysStayConsistent() throws IOException {
            for (String locale : List.of("zh_cn", "en_us")) {
                try (var reader = Files.newBufferedReader(Path.of(
                        "src/main/resources/assets/rs_integration/lang", locale + ".json"))) {
                    JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                    String treeHelp = json.get("rsi.plan.tree_help").getAsString();
                    String formattedHelp = String.format(treeHelp);
                    assertTrue(formattedHelp.contains("65%"), locale + " tree_help should render 65%");
                    assertFalse(formattedHelp.contains("65%%"), locale + " tree_help should not leave double %%");

                    String treeLod = json.get("rsi.plan.tooltip.tree_lod").getAsString();
                    String formattedLod = String.format(treeLod);
                    assertTrue(formattedLod.contains("65%"), locale + " tree_lod should render 65%");
                    assertFalse(formattedLod.contains("65%%"), locale + " tree_lod should not leave double %%");
                }
            }
            try (var zhReader = Files.newBufferedReader(Path.of("src/main/resources/assets/rs_integration/lang/zh_cn.json"));
                 var enReader = Files.newBufferedReader(Path.of("src/main/resources/assets/rs_integration/lang/en_us.json"))) {
                Set<String> zhKeys = JsonParser.parseReader(zhReader).getAsJsonObject().keySet().stream()
                        .filter(k -> k.startsWith("rsi.plan.") || k.startsWith("rsi.theme."))
                        .collect(Collectors.toSet());
                Set<String> enKeys = JsonParser.parseReader(enReader).getAsJsonObject().keySet().stream()
                        .filter(k -> k.startsWith("rsi.plan.") || k.startsWith("rsi.theme."))
                        .collect(Collectors.toSet());
                assertEquals(zhKeys, enKeys, "zh_cn and en_us must keep identical rsi.plan.* / rsi.theme.* keys");
            }
        }
    }

    @Nested
    class ParallelPlanTest extends BootstrapTest {

        @Test
        void shareSummaryUsesStableTwoPlusOneOrder() {
            ParallelPlan plan = new ParallelPlan(List.of(
                    new ParallelPlan.WorkerShare(BlockPos.ZERO, "vanilla_furnace", 2, 2, 0),
                    new ParallelPlan.WorkerShare(new BlockPos(1, 0, 0), "vanilla_furnace", 1, 1, 0)
            ), 3, 3, 0, null);

            assertEquals("2+1", plan.shareSummary());
            assertEquals(2, plan.workerCount());
            assertEquals(3, plan.totalOperations());
        }

        @Test
        void fuelAndCatalystTotalsComeFromTheWorkerSnapshot() {
            ParallelPlan plan = new ParallelPlan(List.of(
                    new ParallelPlan.WorkerShare(BlockPos.ZERO, "vanilla_furnace", 2, 2, 0),
                    new ParallelPlan.WorkerShare(new BlockPos(1, 0, 0), "vanilla_furnace", 1, 1, 0)
            ), 3, 3, 0, null);
            PlanStep step = new PlanStep(
                    new ResourceLocation("minecraft", "iron_ingot"),
                    new ItemStack(Items.IRON_INGOT),
                    3,
                    List.of(new ItemStack(Items.COAL)),
                    List.of(),
                    null,
                    0,
                    false,
                    0,
                    0,
                    List.of(),
                    List.of(DemandRole.FUEL),
                    plan
            );

            assertEquals(3L, step.totalInputCount(0, 3));
        }

        @Test
        void catalystCountMultipliesByWorkerCountInsteadOfBatches() {
            ParallelPlan plan = new ParallelPlan(List.of(
                    new ParallelPlan.WorkerShare(BlockPos.ZERO, "vanilla_furnace", 2, 2, 0),
                    new ParallelPlan.WorkerShare(new BlockPos(1, 0, 0), "vanilla_furnace", 1, 1, 0)
            ), 3, 3, 1, null);
            PlanStep step = new PlanStep(
                    new ResourceLocation("minecraft", "iron_ingot"),
                    new ItemStack(Items.IRON_INGOT),
                    3,
                    List.of(new ItemStack(Items.COAL)),
                    List.of(),
                    null,
                    0,
                    false,
                    0,
                    0,
                    List.of(),
                    List.of(DemandRole.CATALYST),
                    plan
            );

            assertEquals(2L, step.totalInputCount(0, 3));
        }

        @Test
        void durabilityCountMultipliesByWorkerCount() {
            ParallelPlan plan = new ParallelPlan(List.of(
                    new ParallelPlan.WorkerShare(BlockPos.ZERO, "farmersdelight:cutting_board", 2, 0, 0, 1),
                    new ParallelPlan.WorkerShare(new BlockPos(1, 0, 0), "farmersdelight:cutting_board", 1, 0, 0, 1)
            ), 3, 0L, 0L, 2L, null);
            PlanStep step = new PlanStep(
                    new ResourceLocation("farmersdelight", "cutting_board"),
                    new ItemStack(Items.IRON_SWORD),
                    3,
                    List.of(new ItemStack(Items.IRON_SWORD)),
                    List.of(),
                    null,
                    0,
                    false,
                    0,
                    0,
                    List.of(),
                    List.of(DemandRole.DURABILITY),
                    plan
            );

            assertEquals(2L, step.totalInputCount(0, 3));
            assertEquals(2L, plan.reusableItems());
        }
    }

    @Nested
    class PendingMaterialChoiceTest extends BootstrapTest {
        @TempDir Path directory;

        @Test
        void failedPreviewRestoresOnlyItsLockAndDoesNotOverwriteStoredPreferences() {
            Path path = directory.resolve("preferences.json");
            CraftingPlanPreferences.saveIngredientChoice(path, "planks", new ItemStack(Items.OAK_PLANKS));
            Map<String, ItemStack> locks = new LinkedHashMap<>();
            locks.put("planks", new ItemStack(Items.OAK_PLANKS));
            locks.put("other", new ItemStack(Items.DIAMOND));
            PendingMaterialChoice change = new PendingMaterialChoice(locks, "planks", new ItemStack(Items.BIRCH_PLANKS, 64));
            assertEquals(Items.BIRCH_PLANKS, locks.get("planks").getItem());
            assertEquals(1, locks.get("planks").getCount());
            assertEquals(Items.OAK_PLANKS, CraftingPlanPreferences.load(path).ingredientChoices().get("planks").getItem());
            change.rollback(locks);
            assertEquals(Items.OAK_PLANKS, locks.get("planks").getItem());
            assertEquals(Items.DIAMOND, locks.get("other").getItem());
        }

        @Test
        void automaticSelectionOverridesStoredPreferenceDuringPreviewAndCommitsAfterSuccess() {
            Path path = directory.resolve("preferences.json");
            CraftingPlanPreferences.saveOutputDestination(path, OutputDestination.PLAYER_INVENTORY);
            CraftingPlanPreferences.saveIngredientChoice(path, "planks", new ItemStack(Items.OAK_PLANKS));
            Map<String, ItemStack> locks = new LinkedHashMap<>();
            PendingMaterialChoice change = new PendingMaterialChoice(locks, "planks", ItemStack.EMPTY);
            var preview = change.preview(CraftingPlanPreferences.load(path));
            assertFalse(preview.ingredientChoices().containsKey("planks"));
            assertEquals(OutputDestination.PLAYER_INVENTORY, preview.outputDestination());
            assertTrue(CraftingPlanPreferences.load(path).ingredientChoices().containsKey("planks"));
            change.commit(path);
            assertFalse(CraftingPlanPreferences.load(path).ingredientChoices().containsKey("planks"));
        }
    }

    @Nested
    class PlanBackgroundCommandTest extends BootstrapTest {
        @AfterEach
        void clear() {
            PlanBackgroundClient.clear();
        }

        @Test
        void readyLinkRunsClientDispatcherAndOpensTheExactCachedRequest() throws Exception {
            PlanBackgroundClient.remember(45, mock(PlanResponse.class));
            PlanResponse selected = mock(PlanResponse.class);
            PlanBackgroundClient.remember(46, selected);
            Style link = PlanBackgroundClient.readyMessage(Component.literal("破灭魔王剑"), 46)
                    .getSiblings().stream().map(Component::getStyle)
                    .filter(style -> style.getClickEvent() != null).findFirst().orElseThrow();
            CommandDispatcher<CommandSourceStack> dispatcher = dispatcher();
            CommandSourceStack source = mock(CommandSourceStack.class);
            Minecraft minecraft = mock(Minecraft.class);
            minecraft.player = mock(LocalPlayer.class);

            try (var preferences = mockStatic(ClientPlanningPreferences.class)) {
                preferences.when(ClientPlanningPreferences::preferencesPath)
                        .thenReturn(Path.of("build", "test-plan-command.json"));
                try (var game = mockStatic(Minecraft.class);
                     var commands = mockStatic(ClientCommandHandler.class);
                     var keys = mockStatic(Screen.class);
                     var screens = mockConstruction(CraftingPlanScreen.class, (screen, context) -> {
                         assertSame(selected, context.arguments().get(0));
                         assertEquals(46L, context.arguments().get(1));
                     })) {
                    game.when(Minecraft::getInstance).thenReturn(minecraft);
                    commands.when(() -> ClientCommandHandler.runCommand("rsi_plan open 46"))
                            .thenAnswer(call -> dispatcher.execute(call.getArgument(0, String.class), source) == 1);

                    CallbackInfoReturnable<Boolean> callback = click(link);
                    assertTrue(callback.isCancelled(), "本地命令不能继续走原版服务端发送路径");
                    assertEquals(Boolean.TRUE, callback.getReturnValue());
                    commands.verify(() -> ClientCommandHandler.runCommand("rsi_plan open 46"));
                    assertEquals(1, screens.constructed().size());
                    verify(minecraft).setScreen(screens.constructed().get(0));
                    verifyNoInteractions(source, minecraft.player);

                    keys.when(Screen::hasShiftDown).thenReturn(true);
                    assertFalse(click(link).isCancelled(), "保留原版 Shift 点击行为");
                    assertEquals(1, screens.constructed().size());
                }
            }
        }

        @Test
        void removedPlanReportsExpiryWithoutTryingToOpenAnotherPlan() throws Exception {
            PlanBackgroundClient.remember(45, mock(PlanResponse.class));
            PlanBackgroundClient.remember(46, mock(PlanResponse.class));
            PlanBackgroundClient.dismiss(46);
            CommandSourceStack source = mock(CommandSourceStack.class);

            assertEquals(0, dispatcher().execute("rsi_plan open 46", source));
            verify(source).sendFailure(Component.translatable("rsi.plan.background.expired"));
            assertTrue(PlanBackgroundClient.contains(45));
        }

        @Test
        void unhandledLocalCommandIsConsumedAndReportsExpiry() throws Exception {
            Minecraft minecraft = mock(Minecraft.class);
            minecraft.player = mock(LocalPlayer.class);
            Gui gui = mock(Gui.class);
            Field guiField = Minecraft.class.getDeclaredField("gui");
            guiField.setAccessible(true);
            guiField.set(minecraft, gui);
            ChatComponent chat = mock(ChatComponent.class);
            when(gui.getChat()).thenReturn(chat);
            try (var game = mockStatic(Minecraft.class);
                 var commands = mockStatic(ClientCommandHandler.class)) {
                game.when(Minecraft::getInstance).thenReturn(minecraft);
                assertTrue(PlanBackgroundClient.handleClick(runCommand("/rsi_plan open 46")));
                verify(chat).addMessage(CraftChatNotifier.format(
                        CraftChatNotifier.Level.WARN, "rsi.plan.background.expired"));
                verifyNoInteractions(minecraft.player);
            }
        }

        @Test
        void bridgeOnlyMatchesPlanRunCommandsWithAnExactCommandName() {
            assertEquals("rsi_plan open 46", PlanBackgroundClient.localCommand(runCommand("/rsi_plan open 46")));
            assertEquals("rsi_plan tasks", PlanBackgroundClient.localCommand(runCommand("/rsi_plan tasks")));
            assertEquals("rsi_plan", PlanBackgroundClient.localCommand(runCommand("/rsi_plan")));
            assertNull(PlanBackgroundClient.localCommand(null));
            assertNull(PlanBackgroundClient.localCommand(Style.EMPTY));
            assertNull(PlanBackgroundClient.localCommand(runCommand("/rsi_plan_other open 46")));
            assertNull(PlanBackgroundClient.localCommand(runCommand("/other_mod open 46")));
            assertNull(PlanBackgroundClient.localCommand(Style.EMPTY.withClickEvent(
                    new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/rsi_plan open 46"))));
        }

        private static CommandDispatcher<CommandSourceStack> dispatcher() {
            CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
            PlanBackgroundClient.registerClientCommand(new RegisterClientCommandsEvent(
                    dispatcher, mock(CommandBuildContext.class)));
            return dispatcher;
        }

        private static Style runCommand(String command) {
            return Style.EMPTY.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command));
        }

        private static CallbackInfoReturnable<Boolean> click(Style style) throws Exception {
            Method handler = CraftFailureReportClickMixin.class.getDeclaredMethod(
                    "rsIntegration$openLocalFailureReport", Style.class, CallbackInfoReturnable.class);
            handler.setAccessible(true);
            CallbackInfoReturnable<Boolean> callback = new CallbackInfoReturnable<>("handleComponentClicked", true);
            handler.invoke(new CraftFailureReportClickMixin() {}, style, callback);
            return callback;
        }
    }

    @Nested
    class PlanExtensionViewStateTest extends BootstrapTest {
        @Test
        void inventoryChangesKeepPlanIdButRejectOldAndOutOfOrderPublications() {
            ItemStack iron = new ItemStack(Items.IRON_INGOT);
            var plan = plan(List.of(initial(iron, 3)), List.of(), Map.of());
            var state = new PlanExtensionViewState();
            List<Context> contexts = new ArrayList<>();
            List<Consumer<Decoration>> publishers = new ArrayList<>();
            List<Runnable> queued = new ArrayList<>();
            Map<ResourceLocation, Provider> providers = Map.of(ResourceLocation.tryParse("test:display"),
                    (context, publish) -> {
                        contexts.add(context);
                        publishers.add(publish);
                    });
            var selection = new MaterialSourceSelection(true, false, false);

            state.update(plan, selection, false, queued::add, providers);
            assertEquals(Set.of(Source.INVENTORY), contexts.get(0).enabledSources());
            assertEquals(IntegrationResourceKey.item(iron), contexts.get(0).initialMaterials().get(0).key());
            publishers.get(0).accept(decoration("original"));
            queued.remove(0).run();
            assertEquals(List.of("original"), state.summaries());

            state.update(plan, selection, true, queued::add, providers);
            assertEquals(contexts.get(0).planId(), contexts.get(1).planId());
            assertEquals(1L, contexts.get(1).inventoryRevision());
            publishers.get(0).accept(decoration("old inventory"));
            publishers.get(1).accept(decoration("old publication"));
            publishers.get(1).accept(decoration("new publication"));
            queued.remove(2).run();
            queued.forEach(Runnable::run);
            queued.clear();
            assertEquals(List.of("new publication"), state.summaries());

            state.newPlan();
            state.update(plan, selection, false, queued::add, providers);
            assertNotEquals(contexts.get(0).planId(), contexts.get(2).planId());
            publishers.get(1).accept(decoration("previous plan"));
            queued.remove(0).run();
            assertTrue(state.summaries().isEmpty());
        }

        private static Decoration decoration(String text) {
            return new Decoration(List.of(text), Map.of());
        }
    }

}
