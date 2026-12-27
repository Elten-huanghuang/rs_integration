package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelClickPacket;

import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraftforge.client.event.ScreenEvent;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import com.mojang.blaze3d.platform.InputConstants;

/** 侧栏搜索框状态、键盘处理与 JEI 过滤同步。 */
public final class SearchController {

    // ── 搜索状态 ──────────────────────────────────────────────
    public static final List<String> searchHistory = new ArrayList<>();    public static int historyIndex = -1;    public static EditBox searchWidget;    public static boolean searchChangedSinceBlur;    public static boolean searchFocused;
    private static InputConstants.Key toggleHeld;

    private SearchController() {}

    // ── 延迟创建输入框 ──────────────────────────────────────

    public static EditBox ensureWidget(Minecraft mc) {        if (searchWidget == null) {
            searchWidget = new EditBox(mc.font, 0, 0, 82, 9,
                    SharedText.SEARCH_HINT.text());
            searchWidget.setBordered(false);
            searchWidget.setMaxLength(64);
            searchWidget.setValue(SidePanelState.searchText);
            searchWidget.setResponder(t -> {
                SidePanelState.searchText = t;
                searchChangedSinceBlur = true;
                SidePanelState.scrollRow = 0;
            });
        }
        return searchWidget;
    }

    // ── 按键按下（界面打开时） ─────────────────────────────────

    @SuppressWarnings("resource")
    public static void onScreenKeyPressed(ScreenEvent.KeyPressed.Pre event) {        if (SidePanelState.panelVisible && !SidePanelState.panelHidden && searchFocused) {
            event.setCanceled(true);
            handleTextInput(event.getKeyCode(), event.getScanCode(), event.getModifiers());
            return;
        }
        var mapping = SidePanelState.KEY_TOGGLE_PANEL;
        InputConstants.Key key = InputConstants.getKey(event.getKeyCode(), event.getScanCode());
        if (mapping != null && mapping.isActiveAndMatches(key) && !hostIsTyping(event.getScreen())) {
            event.setCanceled(true);
            if (key.equals(toggleHeld)) return; // Forge 重复按键不是新的切换。
            toggleHeld = key;
            SidePanelState.panelVisible = !SidePanelState.panelVisible;
            SidePanelState.panelScreenBound = SidePanelState.panelVisible;
            if (SidePanelState.panelVisible) {
                if (!SidePanelState.panelHidden) {
                    SyncHandler.setViewActive(true);
                    SidePanelState.scrollRow = 0;
                }
            } else {
                SidePanelState.resetPointerState();
                onSearchBlur();
                SyncHandler.setViewActive(false);
            }
            return;
        }
        int code = event.getKeyCode();
        if (SidePanelState.panelVisible && !SidePanelState.panelHidden
                && (code == GLFW.GLFW_KEY_U || code == GLFW.GLFW_KEY_R)
                && SyncHandler.appliedGeneration() > 0 && SidePanelState.hoveredSlotIndex >= 0
                && SidePanelState.anyPanelContains(SidePanelState.lastMouseX, SidePanelState.lastMouseY)
                && !hostIsTyping(event.getScreen())) {
            SidePanelState.showJeiForHoveredItem(code == GLFW.GLFW_KEY_U);
            event.setCanceled(true);
        }
    }

    private static boolean hostIsTyping(Screen screen) {
        GuiEventListener focused = screen.getFocused();
        while (focused instanceof ContainerEventHandler container) focused = container.getFocused();
        return (focused instanceof EditBox box && box.isVisible() && box.isFocused()) || RecipeBrowserBridge.hasSearchFocus();
    }

    static void onScreenKeyReleased(ScreenEvent.KeyReleased.Pre event) {
        if (InputConstants.getKey(event.getKeyCode(), event.getScanCode()).equals(toggleHeld)) {
            toggleHeld = null;
            event.setCanceled(true);
        }
    }

    static void releaseInput() {
        SidePanelState.resetPointerState();
        toggleHeld = null;
        onSearchBlur();
    }

    // ── 字符输入（界面打开时） ──────────────────────────────────

    @SuppressWarnings("resource")
    public static void onScreenCharTyped(ScreenEvent.CharacterTyped.Pre event) {        if (!SidePanelState.panelVisible || SidePanelState.panelHidden || !searchFocused || searchWidget == null) return;
        event.setCanceled(true);
        if (searchWidget.charTyped(event.getCodePoint(), event.getModifiers())) pushJeiFilter();
    }

    // ── 文本输入处理 ───────────────────────────────────────

    private static void handleTextInput(int key, int scanCode, int modifiers) {
        if (searchWidget == null) return;
        if (key == GLFW.GLFW_KEY_ESCAPE) { onSearchBlur(); return; }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            long generation = SyncHandler.appliedGeneration();
            if ((SidePanelState.searchMode % 2) == 1 && generation > 0 && !SidePanelState.displayList().isEmpty()) {
                var first = SidePanelState.displayList().get(0);
                if (first.getCount() > 0) RSSidePanelClickPacket.sendClick(
                        RSSidePanelClickPacket.ACTION_EXTRACT_ONE, false, first.getId(), generation);
            }
            onSearchBlur();
            return;
        }
        if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
            if (searchHistory.isEmpty()) return;
            historyIndex = key == GLFW.GLFW_KEY_UP
                    ? Math.min(historyIndex + 1, searchHistory.size() - 1) : Math.max(-1, historyIndex - 1);
            searchWidget.setValue(historyIndex < 0 ? "" : searchHistory.get(searchHistory.size() - 1 - historyIndex));
            searchWidget.moveCursorToEnd();
            pushJeiFilter();
            return;
        }
        historyIndex = -1;
        if (searchWidget.keyPressed(key, scanCode, modifiers)) pushJeiFilter();
    }

    // ── 失焦与历史记录 ────────────────────────────────────────────

    public static void onSearchBlur() {        if (!searchFocused) return;
        if (searchWidget != null) {
            SidePanelState.searchText = searchWidget.getValue();
            searchWidget.setFocused(false);
        }
        if (searchChangedSinceBlur && !SidePanelState.searchText.isEmpty()) pushSearchHistory();
        searchChangedSinceBlur = false;
        historyIndex = -1;
        searchFocused = false;
    }

    public static void pushSearchHistory() {        String text = searchWidget != null ? searchWidget.getValue() : SidePanelState.searchText;
        if (text.isEmpty()) return;
        searchHistory.remove(text);
        searchHistory.add(text);
        if (searchHistory.size() > 50) searchHistory.remove(0);
        historyIndex = -1;
    }

    // ── JEI 过滤桥接 ─────────────────────────────────────────

    public static void pushJeiFilter() {        SidePanelJeiBridge.pushFilter(SidePanelState.searchMode, SidePanelState.searchText);
    }

    public static void pullJeiFilter() {        var result = SidePanelJeiBridge.pullFilter(SidePanelState.searchMode, SidePanelState.searchText, SidePanelState.lastJeiFilterText);
        if (!result.changed()) return;
        SidePanelState.lastJeiFilterText = result.newLastJeiFilterText;
        if (result.searchChanged) {
            SidePanelState.searchText = result.newSearchText;
            if (searchWidget != null) searchWidget.setValue(result.newSearchText);
            historyIndex = -1;

        }
    }
}
