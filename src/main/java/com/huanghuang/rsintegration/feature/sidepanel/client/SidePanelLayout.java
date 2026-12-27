package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.resources.ResourceLocation;

/** 侧边栏布局与贴图常量叶节点，供渲染器、输入命中与客户端状态共同引用。 */
public final class SidePanelLayout {
    /** 快捷入口放在槽内，避开右下角的数量。 */
    static UiRect machineIcon(int slotX, int slotY) {
        return new UiRect(slotX + SLOT_SIZE - 8, slotY, 8, 8);
    }

    public static final int SLOT_SIZE        = 18;
    public static final int COLUMNS          = 9;
    public static final int GRID_W           = 193;
    public static final int TITLE_H          = 19;
    public static final int HEADER_H         = 57;
    public static final int BOTTOM_H         = 7;
    public static final int GRID_ITEM_X      = 8;
    static final int SCROLL_THUMB_H = 15;
    static final int HANDLE_W = 52, HANDLE_H = 18;
    static final Grid NORMAL = new Grid(COLUMNS), SMALL = new Grid(4);

    private static final Grid[] RESPONSIVE = {null, new Grid(1), new Grid(2), new Grid(3), SMALL,
            new Grid(5), new Grid(6), new Grid(7), new Grid(8), NORMAL};
    static Grid columns(int n) { return RESPONSIVE[n]; }

    static Grid grid(int size) { return size == 1 ? SMALL : NORMAL; }

    /** 让绘制、点击、滚动和悬浮提示使用同一列数与同一可用宽度。 */
    record Grid(int columns) {
        int width() { return GRID_W - (COLUMNS - columns) * SLOT_SIZE; }
        UiRect title(int x, int y) { return new UiRect(x + 5, y + 3, width() - 24, 13); }
        UiRect fold(int x, int y) { return new UiRect(x + width() - 16, y + 2, 14, 14); }
        UiRect search(int x, int y) { return new UiRect(x + 7, y + TITLE_H, width() - 14, 16); }
        UiRect filter(int x, int y, int index) {
            int span = width() - 13;
            return new UiRect(x + 7 + index * span / 3, y + 37,
                    (index + 1) * span / 3 - index * span / 3 - 2, 16);
        }
        UiRect scrollTrack(int x, int y, int rows) {
            return new UiRect(x + width() - 19, y + HEADER_H + 2, 12, rows * SLOT_SIZE - 4);
        }
        UiRect items(int x, int y, int rows) {
            return new UiRect(x + GRID_ITEM_X, y + HEADER_H, columns * SLOT_SIZE, rows * SLOT_SIZE);
        }
    }

    public static final int SCROLLBAR_X      = 174;
    public static final int SIDE_BTN_SIZE    = 18;
    public static final int SIDE_BTN_GAP     = 2;
    public static final int SIDE_BTN_PITCH   = SIDE_BTN_SIZE + SIDE_BTN_GAP;
    public static final int SIDE_BTN_FLOAT_X = -20;
    /** 五个侧按钮从面板顶部开始的完整高度，用于保证面板贴边时按钮仍可见。 */
    public static final int SIDE_BTN_COLUMN_H = 4 * SIDE_BTN_PITCH + SIDE_BTN_SIZE;
    /** 面板左侧需要留给悬浮按钮的宽度。 */
    public static final int SIDE_BTN_LEFT_MARGIN = -SIDE_BTN_FLOAT_X;

    public static final ResourceLocation RS_GRID_TEX =
            new ResourceLocation("refinedstorage", "textures/gui/grid.png");
    public static final ResourceLocation RS_ICONS_TEX =
            new ResourceLocation(RsiCore.MOD_ID, "textures/gui/icons.png");

    private SidePanelLayout() {}
}
