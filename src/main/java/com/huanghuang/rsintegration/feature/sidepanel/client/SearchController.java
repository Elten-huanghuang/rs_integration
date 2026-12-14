package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelClickPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelRequestPacket;

import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.ScreenEvent;
import org.lwjgl.glfw.GLFW;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;

import java.util.ArrayList;
import java.util.List;

/** 侧栏搜索框状态、键盘处理与 JEI 过滤同步。 */
public final class SearchController {

    // ── 搜索状态 ──────────────────────────────────────────────
    public static final List<String> searchHistory = new ArrayList<>();    public static int historyIndex = -1;    public static EditBox searchWidget;    public static boolean searchChangedSinceBlur;    public static boolean searchFocused;
    private SearchController() {}

    // ── 延迟创建输入框 ──────────────────────────────────────

    public static EditBox ensureWidget(Minecraft mc) {        if (searchWidget == null) {
            searchWidget = new EditBox(mc.font, 0, 0, 82, 9,
                    SharedText.SEARCH_HINT.text());
            searchWidget.setBordered(false);
            searchWidget.setTextColor(0xFFFFFFFF);
            searchWidget.setTextColorUneditable(0xFF777777);
            searchWidget.setValue(SidePanelState.searchText);
            searchWidget.setResponder(t -> {
                SidePanelState.searchText = t;
                searchChangedSinceBlur = true;

            });
        }
        return searchWidget;
    }

    private static boolean isSidePanelHostScreen(Minecraft mc) {
        if (mc.screen == null) return false;
        // 侧栏是物品栏/机器界面的浮层，全局按键不作用于聊天、JEI、设置等非容器界面。
        return mc.screen instanceof AbstractContainerScreen<?>;
    }

    // ── 按键输入（无界面打开时） ────────────────────────────────

    @SuppressWarnings("resource")
    public static void onKeyInput(InputEvent.Key event) {        var mc = Minecraft.getInstance();
        if (mc.player == null) return;
        // 侧栏是 RS 网格浮层，在其它界面输入文字或修改按键时不应触发全局快捷键。
        if (!isSidePanelHostScreen(mc)) return;
        if (mc.screen.getFocused() instanceof EditBox) return;
        if (SidePanelState.KEY_TOGGLE_PANEL.isActiveAndMatches(
                com.mojang.blaze3d.platform.InputConstants.getKey(event.getKey(), event.getScanCode()))
                && event.getAction() == GLFW.GLFW_PRESS) {
            if (mc.screen == null) return; // 只在界面打开时切换
            SidePanelState.panelVisible = !SidePanelState.panelVisible;
            if (SidePanelState.panelVisible) {
                SidePanelState.panelScreenBound = true;
                if (!SidePanelState.panelHidden) {
                    RSSidePanelRequestPacket.sendRequestSync();
                    SidePanelState.scrollRow = 0;
                }
            } else {
                SidePanelState.resetPointerState();
                RSSidePanelRequestPacket.sendCloseRequest();
            }
            return;
        }
        if (!SidePanelState.panelVisible || SidePanelState.panelHidden) return;
        if (event.getAction() == GLFW.GLFW_PRESS) {
            int key = event.getKey();
            if ((key == GLFW.GLFW_KEY_U || key == GLFW.GLFW_KEY_R) && mc.screen == null) {
                SidePanelState.showJeiForHoveredItem(key == GLFW.GLFW_KEY_U);
                return;
            }
        }
        if (!searchFocused) return;
        if (Minecraft.getInstance().screen != null) return;
        handleTextInput(event.getKey(), event.getScanCode(), event.getAction(), false);
    }

    // ── 按键按下（界面打开时） ─────────────────────────────────

    @SuppressWarnings("resource")
    public static void onScreenKeyPressed(ScreenEvent.KeyPressed.Pre event) {        if (!SidePanelState.panelVisible || SidePanelState.panelHidden) return;
        if (searchFocused) {
            event.setCanceled(true);
            handleTextInput(event.getKeyCode(), event.getScanCode(), GLFW.GLFW_PRESS, true);
            return;
        }
        if (SidePanelState.anyPanelContains(SidePanelState.lastMouseX, SidePanelState.lastMouseY)) {
            int key = event.getKeyCode();
            if (key == GLFW.GLFW_KEY_U || key == GLFW.GLFW_KEY_R) {
                SidePanelState.showJeiForHoveredItem(key == GLFW.GLFW_KEY_U);
                event.setCanceled(true);
                return;
            }
            boolean isModifier = event.getKeyCode() == GLFW.GLFW_KEY_LEFT_SHIFT
                    || event.getKeyCode() == GLFW.GLFW_KEY_RIGHT_SHIFT
                    || event.getKeyCode() == GLFW.GLFW_KEY_LEFT_CONTROL
                    || event.getKeyCode() == GLFW.GLFW_KEY_RIGHT_CONTROL
                    || event.getKeyCode() == GLFW.GLFW_KEY_LEFT_ALT
                    || event.getKeyCode() == GLFW.GLFW_KEY_RIGHT_ALT;
            if (isModifier) event.setCanceled(true);
        }
    }

    // ── 字符输入（界面打开时） ──────────────────────────────────

    @SuppressWarnings("resource")
    public static void onScreenCharTyped(ScreenEvent.CharacterTyped.Pre event) {        if (!SidePanelState.panelVisible || SidePanelState.panelHidden || !searchFocused) return;
        if (searchWidget == null) return;
        char cp = event.getCodePoint();
        if (cp >= 32 && cp != 127 && SidePanelState.searchText.length() < 64) {
            searchWidget.charTyped(cp, Screen.hasControlDown() ? GLFW.GLFW_MOD_CONTROL : 0);
            pushJeiFilter();
            event.setCanceled(true);
        }
    }

    // ── 文本输入处理 ───────────────────────────────────────

    public static void handleTextInput(int key, int scanCode, int action, boolean screenOpen) {        if (action != GLFW.GLFW_PRESS) return;
        if (searchWidget == null) return;

        if (key == GLFW.GLFW_KEY_ESCAPE) { onSearchBlur(); return; }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            if ((SidePanelState.searchMode % 2) == 1 && SidePanelState.dataModel.networkAvailable()) {
                if (!SidePanelState.displayList().isEmpty()) {
                    var first = SidePanelState.displayList().get(0);
                    RSSidePanelClickPacket.sendClick(first.getStack(),
                            RSSidePanelClickPacket.ACTION_EXTRACT_ONE, false, first.getId());
                }
            }
            onSearchBlur();
            return;
        }
        if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
            if (searchHistory.isEmpty()) return;
            searchWidget.setFocused(true);
            if (key == GLFW.GLFW_KEY_UP) {
                if (historyIndex < searchHistory.size() - 1) {
                    historyIndex++;
                    searchWidget.setValue(searchHistory.get(searchHistory.size() - 1 - historyIndex));
                    searchWidget.moveCursorToEnd();
                }
            } else {
                if (historyIndex > 0) {
                    historyIndex--;
                    searchWidget.setValue(searchHistory.get(searchHistory.size() - 1 - historyIndex));
                    searchWidget.moveCursorToEnd();
                } else {
                    historyIndex = -1;
                    searchWidget.setValue("");
                }
            }
            pushJeiFilter();
            return;
        }
        historyIndex = -1;
        if (searchWidget.keyPressed(key, scanCode,
                Screen.hasControlDown() ? GLFW.GLFW_MOD_CONTROL : 0)) {
            pushJeiFilter();
            return;
        }
        if (!screenOpen) {
            String ch = SidePanelInputHandler.glfwKeyToChar(key, scanCode);
            if (ch != null) {
                for (int i = 0; i < ch.length(); i++)
                    searchWidget.charTyped(ch.charAt(i),
                            Screen.hasControlDown() ? GLFW.GLFW_MOD_CONTROL : 0);
                pushJeiFilter();
            }
        }
    }

    // ── 失焦与历史记录 ────────────────────────────────────────────

    public static void onSearchBlur() {        if (searchWidget != null) SidePanelState.searchText = searchWidget.getValue();
        if (searchChangedSinceBlur && !SidePanelState.searchText.isEmpty()) pushSearchHistory();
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
