package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.huanghuang.rsintegration.network.machine.MachineFavoritesSyncPacket;
import com.huanghuang.rsintegration.network.machine.client.MachineFavoritesSyncClientPacketHandler;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class MachineClientConsolidatedTest {
    @Nested
    class MachineHubTest extends BootstrapTest {
        @AfterEach
        void resetHub() {
            MachineHub.hideImmediate();
            MachinePreferenceClient.clear();
            BindingCache.getInstance().clear();
        }

        @Test
        void letterEFiltersMachinesAndEscapeStillClosesTheHub() {
            MachineHub.show(List.of());
            MachineHubInputHandler.keyPressed(GLFW.GLFW_KEY_E);
            assertTrue(MachineHubInputHandler.charTyped('e', 0));
            assertEquals("e", MachineHub.getFilterText());
            assertTrue(MachineHubInputHandler.keyPressed(GLFW.GLFW_KEY_ESCAPE));
            assertFalse(MachineHub.isVisible());
        }

        @Test
        void localFavoritesSurviveClosingTheHubButNotLogout() {
            var binding = new BindingInfo("example:terminal", ResourceLocation.parse("minecraft:overworld"),
                    new BlockPos(7, 64, 9), "||block.example.gui", "Machine", null, null);
            MachineHub.toggleLocalFavorite(binding);
            MachineHub.hideImmediate();
            assertTrue(MachineHub.isLocalFavorite(binding));
            MachineHub.getInstance().onClientLogout(null);
            assertFalse(MachineHub.isLocalFavorite(binding));
        }

        @Test
        void gridWheelStaysInsidePanelAndFavoriteSyncPreservesVisibleRows() {
            var screen = mock(GridScreen.class, RETURNS_DEEP_STUBS);
            screen.width = 640;
            screen.height = 342;
            when(screen.getGuiLeft()).thenReturn(207);
            when(screen.getGuiTop()).thenReturn(30);
            when(screen.getXSize()).thenReturn(227);
            when(screen.getGrid().getGridType()).thenReturn(GridType.CRAFTING);
            var bindings = IntStream.range(0, 22).mapToObj(x -> new BindingInfo(
                    "example:terminal", ResourceLocation.parse("minecraft:overworld"), new BlockPos(x, 64, 1),
                    "||block.example.gui", "Machine", null, null)).toList();
            BindingCache.getInstance().updateBindings(bindings);
            try (var mods = mockStatic(ModList.class)) {
                var loaded = mock(ModList.class);
                mods.when(ModList::get).thenReturn(loaded);
                when(loaded.isLoaded("refinedstorage")).thenReturn(true);
                MachineHub.show(bindings);
                var area = MachineFavoritesClient.getJeiExtraAreas(screen).get(0);
                int x = area.getX() + 12, y = area.getY() + 90;
                assertFalse(wheel(screen, area.getX() - 1, y, -1));
                assertTrue(wheel(screen, x, y, -6));
                assertEquals(216, MachineHub.getScrollOffset());
                var keys = bindings.stream().map(MachineFavoriteKey::from).toList();
                sync(keys.subList(0, 17));
                assertEquals(216, MachineHub.getScrollOffset());
                assertEquals(17, MachineHub.count(4));
                assertTrue(wheel(screen, x, y, -100));
                assertEquals(540, MachineHub.getScrollOffset());
                assertTrue(wheel(screen, x, y, -1));
                assertEquals(540, MachineHub.getScrollOffset());
                assertFalse(wheel(screen, area.getX() + area.getWidth(), y, -1));

                assertTrue(MachineHub.clickFilter(area.getX() + area.getWidth() - 12, area.getY() + 50));
                assertEquals(0, MachineHub.getScrollOffset());
                assertTrue(wheel(screen, x, y, -100));
                assertEquals(360, MachineHub.getScrollOffset());
                sync(keys.subList(0, 16));
                assertEquals(324, MachineHub.getScrollOffset());
                sync(List.of());
                assertTrue(MachineHub.getMachines().isEmpty());
                assertEquals(0, MachineHub.getScrollOffset());
                assertTrue(wheel(screen, x, y, -1));
                int titleY = area.getY() + 6;
                assertTrue(MachineHub.tryStartDrag(x, titleY));
                try {
                    MachineHub.updateDrag(x - 420, titleY);
                    var moved = MachineFavoritesClient.getJeiExtraAreas(screen).get(0);
                    assertEquals(area.getX() - 420, moved.getX());
                    assertFalse(wheel(screen, x, y, -1));
                    assertTrue(wheel(screen, x - 420, y, -1));
                } finally {
                    MachineHub.updateDrag(x, titleY);
                    MachineHub.endDrag();
                }
                MachineHub.hideImmediate();
                assertFalse(wheel(screen, x, y, -1));
            }
        }

        @Test
        void hubScrollbarDragsOutsideThePanelAndReleaseStopsIt() {
            var bindings = IntStream.range(0, 40).mapToObj(x -> new BindingInfo(
                    "example:terminal", ResourceLocation.parse("minecraft:overworld"), new BlockPos(x, 64, 1),
                    "||block.example.gui", "Machine", null, null)).toList();
            try (var mods = mockStatic(ModList.class)) {
                var loaded = mock(ModList.class);
                mods.when(ModList::get).thenReturn(loaded);
                when(loaded.isLoaded("refinedstorage")).thenReturn(true);
                MachineHub.show(bindings);
                MachineHub.setHubBounds(MachineHub.layout(640, 342, 207, 30, 227));
                var track = MachineHub.scrollTrack();
                assertTrue(MachineHubInputHandler.mouseClicked(track.x() + 4, track.y() + 2, 0));
                assertTrue(MachineHubInputHandler.mouseDragged(0, 1000, 0));
                assertEquals(MachineHub.scroll().maxOffset(), MachineHub.getScrollOffset());
                assertFalse(MachineHubInputHandler.mouseReleased(0, 1000, 1));
                assertTrue(MachineHubInputHandler.mouseReleased(0, 1000, 0));
                assertFalse(MachineHubInputHandler.mouseDragged(0, 0, 0));
                assertTrue(MachineHubInputHandler.mouseScrolled(track.x(), track.y(), 1));
                assertTrue(MachineHub.getScrollOffset() < MachineHub.scroll().maxOffset());
            }
        }

        @Test
        void orderedPriorityUpdatesKeepOtherPreferencesAndFullSyncReplacesThemOnReconnect() {
            var first = new BindingInfo("example:terminal", ResourceLocation.parse("minecraft:overworld"),
                    new BlockPos(7, 64, 9), "||block.example.gui", "Machine", null, null);
            var second = new BindingInfo("example:terminal", ResourceLocation.parse("minecraft:overworld"),
                    new BlockPos(8, 64, 9), "||block.example.gui", "Other", null, null);
            var key = MachineFavoriteKey.from(first);
            var otherKey = MachineFavoriteKey.from(second);
            MachineFavoritesSyncClientPacketHandler.handle(new MachineFavoritesSyncPacket(
                    List.of(key), List.of(otherKey), Map.of(otherKey, 7)));
            MachineFavoritesSyncClientPacketHandler.handle(MachineFavoritesSyncPacket.priorityUpdate(key, 1));
            MachineFavoritesSyncClientPacketHandler.handle(MachineFavoritesSyncPacket.priorityUpdate(key, 2));
            assertEquals(2, MachinePreferenceClient.priority(first));
            assertEquals(7, MachinePreferenceClient.priority(second));
            assertEquals(List.of(key), MachinePreferenceClient.favorites());
            assertEquals(List.of(otherKey), MachinePreferenceClient.blockedSnapshot());
            MachineFavoritesSyncClientPacketHandler.handle(MachineFavoritesSyncPacket.priorityUpdate(key, 0));
            assertEquals(0, MachinePreferenceClient.priority(first));
            MachinePreferenceClient.clear();
            MachineFavoritesSyncClientPacketHandler.handle(new MachineFavoritesSyncPacket(
                    List.of(otherKey), List.of(), Map.of(key, -9)));
            assertEquals(-9, MachinePreferenceClient.priority(first));
            assertEquals(0, MachinePreferenceClient.priority(second));
            assertEquals(List.of(otherKey), MachinePreferenceClient.favorites());
            assertTrue(MachinePreferenceClient.blockedSnapshot().isEmpty());
        }

        private static boolean wheel(GridScreen screen, int x, int y, double delta) {
            var event = new ScreenEvent.MouseScrolled.Pre(screen, x, y, delta);
            MachineFavoritesClient.onMouseScrolled(event);
            return event.isCanceled();
        }

        private static void sync(List<MachineFavoriteKey> favorites) {
            MachineFavoritesSyncClientPacketHandler.handle(new MachineFavoritesSyncPacket(favorites, List.of()));
        }
    }

    @Nested
    class BindingSyncChunkAccumulatorTest {
        @AfterEach
        void clearAccumulator() {
            BindingSyncChunkAccumulator.clear();
        }

        @Test
        void appliesOnlyAfterAllUniqueChunksOfTheCurrentGenerationArrive() {
            BindingInfo first = info(1);
            BindingInfo second = info(2);

            assertNull(BindingSyncChunkAccumulator.accept(1L, 0, 2, List.of(first)));
            assertNull(BindingSyncChunkAccumulator.accept(1L, 0, 2, List.of(first)));
            assertNull(BindingSyncChunkAccumulator.accept(2L, 1, 2, List.of(second)));
            assertEquals(List.of(first, second), BindingSyncChunkAccumulator.accept(
                    2L, 0, 2, List.of(first)));
        }

        private static BindingInfo info(int x) {
            return new BindingInfo(
                    "example:terminal",
                    new ResourceLocation("minecraft", "overworld"),
                    new BlockPos(x, 64, 0),
                    "block.example.machine",
                    "Machine",
                    "example:machine",
                    null);
        }
    }

    @Nested
    class MachineActionTransportTest {
        @Test
        void selectsProtocolFromLoadedBackendAndBindingSource() {
            assertEquals(MachineActionTransport.Backend.BEYOND_DIMENSIONS,
                    MachineActionTransport.resolveBackend(
                            "beyonddimensions:net_terminal_item", true));
            assertEquals(MachineActionTransport.Backend.REFINED_STORAGE,
                    MachineActionTransport.resolveBackend(
                            "beyonddimensions:net_terminal_item", false));
            assertEquals(MachineActionTransport.Backend.REFINED_STORAGE,
                    MachineActionTransport.resolveBackend(
                            "refinedstorage:grid", true));
            assertEquals(MachineActionTransport.Backend.REFINED_STORAGE,
                    MachineActionTransport.resolveBackend(null, true));
        }
    }

    @Nested
    class MachineEntryVisibilityTest {
        private static final ResourceLocation OVERWORLD =
                new ResourceLocation("minecraft", "overworld");

        @AfterEach
        void clearCaches() {
            MachinePreferenceClient.clear();
            BindingCache.getInstance().clear();
        }

        @Test
        void blockedGuiMachineLeavesEntryPointsButStaysInManagementList() {
            BindingInfo info = info("||block.example.gui", null);
            BindingCache.getInstance().updateBindings(List.of(info));
            assertEquals(1, MachineTabHandler.getAllMachines().size());

            MachinePreferenceClient.update(List.of(), List.of(MachineFavoriteKey.from(info)));

            assertTrue(MachineTabHandler.getAllMachines().isEmpty());
            assertEquals(List.of(info),
                    MachineTabHandler.getAllBoundMachinesForManagement());
        }

        @Test
        void nonGuiMachineIsManagementOnly() {
            BindingInfo info = info("example||block.example.no_gui", null);
            BindingCache.getInstance().updateBindings(List.of(info));

            assertTrue(MachineTabHandler.getAllMachines().isEmpty());
            assertEquals(List.of(info),
                    MachineTabHandler.getAllBoundMachinesForManagement());
        }

        private static BindingInfo info(String blockKey, String blockRegKey) {
            return new BindingInfo(
                    "example:terminal", OVERWORLD, new BlockPos(1, 64, 1),
                    blockKey, "Machine", blockRegKey, null);
        }
    }

    @Nested
    class MachinePreferenceClientTest {
        private static final ResourceLocation OVERWORLD =
                new ResourceLocation("minecraft", "overworld");

        @AfterEach
        void clearPreferences() {
            MachinePreferenceClient.clear();
        }

        @Test
        void blockedMachineCanBeMatchedFromBindingEntryAndInfo() {
            BlockPos pos = new BlockPos(4, 64, -2);
            String blockKey = "example||block.example.machine";
            MachineFavoriteKey key = new MachineFavoriteKey(OVERWORLD, pos, blockKey);
            MachinePreferenceClient.update(List.of(), List.of(key));
            BindingInfo info = new BindingInfo(
                    "example:terminal", OVERWORLD, pos, blockKey,
                    "Machine", "example:machine", null);
            BindingStorage.BindingEntry entry = new BindingStorage.BindingEntry(
                    OVERWORLD, pos, blockKey, "example:machine", null);

            assertTrue(MachinePreferenceClient.isBlocked(info));
            assertTrue(MachinePreferenceClient.isBlocked(entry));
            assertTrue(MachinePreferenceClient.isBlocked(OVERWORLD, pos, blockKey));
            assertFalse(MachinePreferenceClient.isBlocked(
                    OVERWORLD, pos.offset(1, 0, 0), blockKey));
        }
    }

    @Nested
    class MachineHubPageIconCompatTest {
        @Test
        void allPageIconsMatch16x16PixelArtContract() {
            for (String[] art : List.of(
                    MachineHubPage.machineIconArt(),
                    MachineHubPage.backpackIconArt(),
                    MachineHubPage.monitorIconArt(),
                    MachineHubPage.autoEatIconArt())) {
                assertEquals(16, art.length);
                for (String row : art) {
                    assertEquals(16, row.length());
                    assertTrue(row.chars().allMatch(c -> c == '#' || c == '.'));
                }
            }
        }

        @Test
        void supportsLegacyBd08GetIconContract() throws Exception {
            ClassLoader loader = MachineHubPageIconCompatTest.class.getClassLoader();
            MachineHubPage.PageIconStrategy strategy = MachineHubPage.PageIconStrategy.resolve(
                    loader, FakeLegacyPage.class,
                    FakePixelIcon.class.getName(),
                    FakeOrePixelArt.class.getName(),
                    FakeOreIconKt.class.getName());
            assertFalse(strategy.isComposable());

            FakeLegacyPage page = (FakeLegacyPage) MachineHubPage.createPageProxy(
                    loader, FakeLegacyPage.class, strategy, "rsi.machine_hub.page", MachineHubPage.machineIconArt());
            FakePixelIcon icon = assertInstanceOf(FakePixelIcon.class, page.getIcon());
            assertArrayEquals(MachineHubPage.machineIconArt(), icon.rows);
        }

        @Test
        void supportsModernBd09ComposableIconContract() throws Exception {
            FakeOreIconKt.reset();
            ClassLoader loader = MachineHubPageIconCompatTest.class.getClassLoader();
            MachineHubPage.PageIconStrategy strategy = MachineHubPage.PageIconStrategy.resolve(
                    loader, FakeModernPage.class,
                    FakePixelIcon.class.getName(),
                    FakeOrePixelArt.class.getName(),
                    FakeOreIconKt.class.getName());
            assertTrue(strategy.isComposable());

            FakeModernPage page = (FakeModernPage) MachineHubPage.createPageProxy(
                    loader, FakeModernPage.class, strategy, "rsi.machine_hub.page", MachineHubPage.machineIconArt());
            Object composer = new Object();
            page.Icon(composer, 0);

            FakeOrePixelArt rendered = assertInstanceOf(FakeOrePixelArt.class, FakeOreIconKt.lastArt);
            assertArrayEquals(MachineHubPage.machineIconArt(), rendered.rows);
            assertNull(FakeOreIconKt.lastModifier);
            assertEquals(0L, FakeOreIconKt.lastColor);
            assertNull(FakeOreIconKt.lastShadowColor);
            assertSame(composer, FakeOreIconKt.lastComposer);
            assertEquals(0, FakeOreIconKt.lastChanged);
            assertEquals(0b1110, FakeOreIconKt.lastDefaultMask);
        }

        public interface FakeLegacyPage {
            FakePixelIcon getIcon();
        }

        public interface FakeModernPage {
            void Icon(Object composer, int changed);
        }

        public static final class FakePixelIcon {
            final String[] rows;

            public FakePixelIcon(String... rows) {
                this.rows = rows;
            }
        }

        public static final class FakeOrePixelArt {
            final String[] rows;

            public FakeOrePixelArt(String... rows) {
                this.rows = rows;
            }
        }

        public static final class FakeOreIconKt {
            static FakeOrePixelArt lastArt;
            static Object lastModifier;
            static long lastColor;
            static Object lastShadowColor;
            static Object lastComposer;
            static int lastChanged;
            static int lastDefaultMask;

            static void reset() {
                lastArt = null;
                lastModifier = null;
                lastColor = -1L;
                lastShadowColor = null;
                lastComposer = null;
                lastChanged = -1;
                lastDefaultMask = -1;
            }

            public static void OreIcon(String unrelated, Object modifier, long color, Object shadow,
                                       Object composer, int changed, int defaultMask) {
                throw new AssertionError("不应匹配 String 首参重载");
            }

            public static void OreIcon(FakeOrePixelArt art, Object modifier, long color, Object shadow,
                                       Object composer, int changed, int defaultMask) {
                lastArt = art;
                lastModifier = modifier;
                lastColor = color;
                lastShadowColor = shadow;
                lastComposer = composer;
                lastChanged = changed;
                lastDefaultMask = defaultMask;
            }
        }
    }

}
