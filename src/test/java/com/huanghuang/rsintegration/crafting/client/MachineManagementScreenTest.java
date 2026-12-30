package com.huanghuang.rsintegration.crafting.client;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.crafting.plan.client.PlanningTasksScreen;
import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;
import com.huanghuang.rsintegration.machine.client.MachineTabHandler;
import com.huanghuang.rsintegration.machine.client.MachineTabRenderer;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.Util;
import net.minecraft.client.GameNarrator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MachineManagementScreenTest extends BootstrapTest {
    @org.junit.jupiter.api.BeforeAll
    static void registerControlCenterNavigation() {
        MachineManagementScreen.registerNavigation();
        PlanningTasksScreen.registerNavigation();
    }
    @ParameterizedTest
    @CsvSource({
            "en_us, Overworld, Nether, The End",
            "zh_cn, 主世界, 下界, 末地"
    })
    void dimensionNamesUseTheLoadedLanguageOrShowTheId(String locale, String overworld, String nether, String end)
            throws IOException {
        Language language = loadLocale(locale);
        try (var translations = mockStatic(Language.class)) {
            translations.when(Language::getInstance).thenReturn(language);
            assertEquals(overworld, MachineManagementScreen.dimensionLabel(ResourceLocation.parse("minecraft:overworld")));
            assertEquals(nether, MachineManagementScreen.dimensionLabel(ResourceLocation.parse("minecraft:the_nether")));
            assertEquals(end, MachineManagementScreen.dimensionLabel(ResourceLocation.parse("minecraft:the_end")));
            assertEquals("test:untitled", MachineManagementScreen.dimensionLabel(ResourceLocation.parse("test:untitled")));
        }
    }

    @Test
    void searchAcceptsTheTranslatedDimensionAndItsId() throws Exception {
        BindingInfo machine = new BindingInfo("test:terminal", ResourceLocation.parse("minecraft:the_end"),
                new BlockPos(1, 64, 0), "test:machine", "Machine", null, null);
        var screen = new MachineManagementScreen(null, MachineManagementScreen.View.ALL_BOUND);
        try (var handler = mockStatic(MachineTabHandler.class)) {
            handler.when(MachineTabHandler::getAllBoundMachinesForManagement).thenReturn(List.of(machine));
            screen.init(client(), 555, 252);
        }
        EditBox search = screen.children().stream().filter(EditBox.class::isInstance)
                .map(EditBox.class::cast).findFirst().orElseThrow();
        Language language = loadLocale("zh_cn");
        try (var translations = mockStatic(Language.class)) {
            translations.when(Language::getInstance).thenReturn(language);
            for (String query : List.of("末地", "minecraft:the_end")) {
                search.setValue(query);
                assertEquals(List.of(machine), entries(screen));
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"zh_cn, 优先级", "en_us, Priority"})
    void boundCardsShowLivePriorityWithoutReopeningOrHovering(String locale, String label) throws IOException {
        var language = loadLocale(locale);
        var font = mock(Font.class);
        var layout = MachineCenterLayout.create(new UiRect(0, 0, 654, 414), 36, 32, 4);
        var machine = machine(51);
        var key = MachineFavoriteKey.from(machine);
        int original = MachinePreferenceClient.priority(machine);
        try (var translations = mockStatic(Language.class);
             var icons = mockStatic(MachineTabRenderer.class)) {
            translations.when(Language::getInstance).thenReturn(language);
            icons.when(() -> MachineTabRenderer.resolveIcon(machine)).thenReturn(ItemStack.EMPTY);
            var painter = new MachineCenterPainter(layout, font, false);
            for (int value : new int[]{0, 1, 99, -99, 0}) {
                MachinePreferenceClient.updatePriority(key, value);
                var graphics = mock(GuiGraphics.class);
                painter.draw(graphics, machine, 0, 0, -1, -1, false, 0);
                String expected = label + " " + (value > 0 ? "+" : "") + value;
                verify(graphics).drawString(eq(font), eq(expected), anyInt(), anyInt(), anyInt(), eq(false));
            }
            var favorites = new MachineCenterPainter(layout, font, true);
            var graphics = mock(GuiGraphics.class);
            favorites.draw(graphics, machine, 0, 0, -1, -1, false, 0);
            verify(graphics, never()).drawString(eq(font), eq(label + " 0"), anyInt(), anyInt(), anyInt(), eq(false));
        } finally {
            MachinePreferenceClient.updatePriority(key, original);
        }
    }

    @Test
    void terminalFavoritesOpensFavoritesAndEachViewRestoresItsOwnFilter() {
        assertEquals(MachineManagementScreen.Filter.FAVORITED,
                MachineManagementScreen.initialFilter(MachineManagementScreen.View.GUI_ONLY, null));
        assertEquals(MachineManagementScreen.Filter.ALL,
                MachineManagementScreen.initialFilter(MachineManagementScreen.View.ALL_BOUND, null));
        var saved = new MachineManagementScreen.ViewState(
                MachineManagementScreen.Filter.OPENABLE, "nether", 42);
        assertEquals(MachineManagementScreen.Filter.OPENABLE,
                MachineManagementScreen.initialFilter(MachineManagementScreen.View.ALL_BOUND, saved));
    }

    @Test
    void unbindUsesTheResizedCardActionArea() throws Exception {
        MachineManagementScreen screen = layout(960, 520, MachineManagementScreen.View.ALL_BOUND);
        BindingInfo machine = machine(1);
        entries(screen).add(machine);
        try (var handler = mockStatic(MachineTabHandler.class)) {
            int x = number(screen, "gridX") + number(screen, "tileWidth") - 8;
            int y = number(screen, "gridY") + 6;
            assertTrue(screen.mouseClicked(x, y, 0));
            handler.verify(() -> MachineTabHandler.onUnbind(machine));
        }
    }

    @Test
    void favoriteUsesTheResizedCardActionArea() throws Exception {
        MachineManagementScreen screen = layout(960, 520, MachineManagementScreen.View.GUI_ONLY);
        BindingInfo machine = machine(1);
        entries(screen).add(machine);
        try (var preferences = mockStatic(MachinePreferenceClient.class);
             var handler = mockStatic(MachineTabHandler.class)) {
            int x = number(screen, "gridX") + number(screen, "tileWidth") - 8;
            int y = number(screen, "gridY") + 6;
            assertTrue(screen.mouseClicked(x, y, 0));
            preferences.verify(() -> MachinePreferenceClient.requestFavoriteToggle(machine));
        }
    }

    @Test
    void rightDragSelectsBothResizedCardsWithoutUnbindingThem() throws Exception {
        MachineManagementScreen screen = layout(960, 520, MachineManagementScreen.View.ALL_BOUND);
        List<BindingInfo> machines = List.of(machine(1), machine(2));
        entries(screen).addAll(machines);
        int x = number(screen, "gridX"), y = number(screen, "gridY");
        int right = x + number(screen, "tileWidth") * 2 + 8 - 2;
        try (var preferences = mockStatic(MachinePreferenceClient.class);
             var handler = mockStatic(MachineTabHandler.class)) {
            assertTrue(screen.mouseClicked(x + 2, y + 2, 1));
            assertTrue(screen.mouseDragged(right, y + 60, 1, right - x, 58));
            assertTrue(screen.mouseReleased(right, y + 60, 1));
            preferences.verify(() -> MachinePreferenceClient.requestAutomationBlocked(machines, true));
        }
    }

    @Test
    void closingTheMachinePageReturnsToItsParent() throws Exception {
        Screen parent = mock(Screen.class);
        Minecraft minecraft = mock(Minecraft.class);
        MachineManagementScreen screen = new MachineManagementScreen(parent, MachineManagementScreen.View.ALL_BOUND);
        Field client = Screen.class.getDeclaredField("minecraft");
        client.setAccessible(true);
        client.set(screen, minecraft);
        screen.onClose();
        verify(minecraft).setScreen(parent);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bothPlanPagesOpenAllBoundMachinesAndReturnToTheSamePlanList(boolean hosted) {
        Minecraft minecraft = client();
        PlanScreenHost host = hosted ? mock(PlanScreenHost.class) : null;
        PlanningTasksScreen plans = hosted
                ? new PlanningTasksScreen(new StorageReference(new StorageBackendId("refinedstorage"), "test"),
                        request -> {}, host)
                : new PlanningTasksScreen(null);
        plans.init(minecraft, 555, 252);
        button(plans, "rsi.control_center.machines").onPress();

        ArgumentCaptor<Screen> opened = ArgumentCaptor.forClass(Screen.class);
        if (hosted) verify(host).rsi$setPlanPage(opened.capture());
        else verify(minecraft).setScreen(opened.capture());
        var machines = assertInstanceOf(MachineManagementScreen.class, opened.getValue());
        assertEquals("rsi.control_center.all_machines", key(machines.getTitle().getContents()));

        try (var handler = mockStatic(MachineTabHandler.class)) {
            machines.init(minecraft, 555, 252);
        }
        button(machines, "gui.back").onPress();
        if (hosted) {
            verify(host).rsi$setPlanPage(plans);
            verify(minecraft, never()).setScreen(nullable(Screen.class));
        } else {
            verify(minecraft).setScreen(plans);
        }
    }

    @Test
    void machinePageOpenedFromTheMonitorUsesItsNetworkPlansAndRunningTasks() {
        Minecraft minecraft = client();
        PlanScreenHost host = mock(PlanScreenHost.class);
        var machines = new MachineManagementScreen(null, MachineManagementScreen.View.ALL_BOUND, host);
        try (var handler = mockStatic(MachineTabHandler.class)) {
            machines.init(minecraft, 555, 252);
            Button plans = button(machines, "rsi.planning.tasks.open");
            assertFalse(plans.active);
            when(host.rsi$canOpenPlans()).thenReturn(true);
            machines.tick();
            assertTrue(plans.active);
            plans.onPress();
        }
        verify(host).rsi$openPlans();
        button(machines, "rsi.planning.tasks.executions").onPress();
        verify(host).rsi$setPlanPage(null);
        verify(minecraft, never()).setScreen(nullable(Screen.class));
    }

    @Test
    void hostedTabsRenderTheLiveMonitorCountAndAttentionState() throws ReflectiveOperationException {
        Minecraft minecraft = client();
        var font = mock(Font.class);
        when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> call.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> call.getArgument(0));
        var fontField = Minecraft.class.getDeclaredField("font");
        fontField.setAccessible(true);
        fontField.set(minecraft, font);

        var host = mock(PlanScreenHost.class);
        var network = new StorageReference(new StorageBackendId("refinedstorage"), "test");
        var plans = new PlanningTasksScreen(network, request -> {}, host);
        var machines = new MachineManagementScreen(plans, MachineManagementScreen.View.ALL_BOUND, host);

        try (var clients = mockStatic(Minecraft.class);
             var clock = mockStatic(Util.class);
             var handler = mockStatic(MachineTabHandler.class)) {
            clients.when(Minecraft::getInstance).thenReturn(minecraft);
            clock.when(Util::getMillis).thenReturn(1_000L);
            plans.init(minecraft, 555, 252);
            machines.init(minecraft, 555, 252);

            when(host.rsi$monitorTaskCount()).thenReturn(3);
            when(host.rsi$monitorNeedsAttention()).thenReturn(true);
            assertMonitorBadge(plans, font, "3", Color.ERROR.value());
            assertMonitorBadge(machines, font, "3", Color.ERROR.value());

            when(host.rsi$monitorTaskCount()).thenReturn(2);
            when(host.rsi$monitorNeedsAttention()).thenReturn(false);
            // 刷新间隔内沿用已读取的快照，跨过间隔后再展示新状态。
            assertMonitorBadge(machines, font, "3", Color.ERROR.value());
            assertMonitorBadge(plans, font, "3", Color.ERROR.value());
            clock.when(Util::getMillis).thenReturn(1_100L);
            assertMonitorBadge(machines, font, "2", Color.MUTED.value());
            assertMonitorBadge(plans, font, "2", Color.MUTED.value());
        }
    }

    private static void assertMonitorBadge(Screen page, Font font, String count, int color) {
        var graphics = mock(GuiGraphics.class);
        button(page, "rsi.planning.tasks.executions").render(graphics, -1, -1, 0);
        verify(graphics).drawString(eq(font), eq(count), anyInt(), anyInt(), eq(color), eq(false));
    }

    @Test
    void hostedRenameReturnsToTheHostedMachinePage() throws Exception {
        Minecraft minecraft = client();
        PlanScreenHost host = mock(PlanScreenHost.class);
        var machines = new MachineManagementScreen(null, MachineManagementScreen.View.ALL_BOUND, host);
        BindingInfo machine = machine(1).withBookIds(UUID.randomUUID(), MachineEndpointId.create());
        try (var handler = mockStatic(MachineTabHandler.class)) {
            handler.when(MachineTabHandler::getAllBoundMachinesForManagement).thenReturn(List.of(machine));
            machines.init(minecraft, 555, 252);
            int x = number(machines, "gridX") + number(machines, "tileWidth") - 15;
            int y = number(machines, "gridY") + 53;
            assertTrue(machines.mouseClicked(x, y, 0));
        }
        ArgumentCaptor<Screen> opened = ArgumentCaptor.forClass(Screen.class);
        verify(host).rsi$setPlanPage(opened.capture());
        assertInstanceOf(MachineRenameScreen.class, opened.getValue()).onClose();
        verify(host).rsi$setPlanPage(machines);
        verify(minecraft, never()).setScreen(nullable(Screen.class));
    }

    @ParameterizedTest
    @EnumSource(MachineManagementScreen.View.class)
    void pencilOpensRenameWithoutOpeningOrUnbindingMachine(MachineManagementScreen.View view)
            throws Exception {
        MachineManagementScreen screen = layout(960, 520, view);
        Minecraft minecraft = mock(Minecraft.class);
        Field client = Screen.class.getDeclaredField("minecraft");
        client.setAccessible(true);
        client.set(screen, minecraft);
        BindingInfo machine = machine(1).withBookIds(UUID.randomUUID(), MachineEndpointId.create());
        entries(screen).add(machine);

        try (var handler = mockStatic(MachineTabHandler.class)) {
            int x = number(screen, "gridX") + number(screen, "tileWidth") - 15;
            int y = number(screen, "gridY") + 53;
            assertTrue(screen.mouseClicked(x, y, 0));
            ArgumentCaptor<Screen> opened = ArgumentCaptor.forClass(Screen.class);
            verify(minecraft).setScreen(opened.capture());
            assertTrue(opened.getValue() instanceof MachineRenameScreen);
            client.set(opened.getValue(), minecraft);
            opened.getValue().onClose();
            verify(minecraft).setScreen(screen);
            handler.verifyNoInteractions();
        }
    }

    private static MachineManagementScreen layout(int width, int height, MachineManagementScreen.View view)
            throws Exception {
        MachineManagementScreen screen = new MachineManagementScreen(null, view);
        screen.width = width;
        screen.height = height;
        call(screen, "updateLayout");
        return screen;
    }

    private static Minecraft client() {
        Minecraft minecraft = mock(Minecraft.class);
        when(minecraft.getNarrator()).thenReturn(mock(GameNarrator.class));
        return minecraft;
    }

    private static Language loadLocale(String locale) throws IOException {
        Map<String, String> translations = new HashMap<>();
        try (var stream = Objects.requireNonNull(MachineManagementScreenTest.class.getResourceAsStream(
                "/assets/rs_integration/lang/" + locale + ".json"))) {
            Language.loadFromJson(stream, translations::put);
        }
        Language language = mock(Language.class);
        when(language.getOrDefault(anyString())).thenAnswer(call ->
                translations.getOrDefault(call.getArgument(0), call.getArgument(0)));
        when(language.getOrDefault(anyString(), anyString())).thenAnswer(call ->
                translations.getOrDefault(call.getArgument(0), call.getArgument(1)));
        return language;
    }

    private static Button button(Screen screen, String translationKey) {
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> translationKey.equals(key(button.getMessage().getContents())))
                .findFirst().orElseThrow();
    }

    private static String key(Object contents) {
        return contents instanceof TranslatableContents translatable ? translatable.getKey() : "";
    }

    private static int number(MachineManagementScreen screen, String name) throws Exception {
        Field field = MachineManagementScreen.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(screen);
    }

    private static int call(MachineManagementScreen screen, String name) throws Exception {
        Method method = MachineManagementScreen.class.getDeclaredMethod(name);
        method.setAccessible(true);
        Object result = method.invoke(screen);
        return result instanceof Integer number ? number : 0;
    }

    @SuppressWarnings("unchecked")
    private static List<BindingInfo> entries(MachineManagementScreen screen) throws Exception {
        Field field = MachineManagementScreen.class.getDeclaredField("filtered");
        field.setAccessible(true);
        return (List<BindingInfo>) field.get(screen);
    }

    private static BindingInfo machine(int x) {
        return new BindingInfo("test:terminal", new ResourceLocation("minecraft", "overworld"),
                new BlockPos(x, 64, 0), "test:machine", "Machine", null, null);
    }
}
