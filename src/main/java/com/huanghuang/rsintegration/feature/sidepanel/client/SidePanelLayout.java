package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.resources.ResourceLocation;

/** 侧边栏布局与贴图常量叶节点，供渲染器、输入命中与客户端状态共同引用。 */
public final class SidePanelLayout {
    /** Keep the shortcut inside its own slot, above the quantity in the bottom right. */
    static UiRect machineIcon(int slotX, int slotY) {
        return new UiRect(slotX + SLOT_SIZE - 8, slotY, 8, 8);
    }

    public static final int SLOT_SIZE        = 18;
    public static final int COLUMNS          = 9;
    public static final int GRID_W           = 193;
    public static final int TITLE_H          = 19;
    public static final int HEADER_H         = 57;
    static UiRect search(int x, int y) { return new UiRect(x + 7, y + TITLE_H, 179, 16); }
    static UiRect filter(int x, int y, int index) {
        return new UiRect(x + 7 + index * 60, y + 37, 58, 16);
    }
    public static final int BOTTOM_H         = 7;
    public static final int GRID_ITEM_X      = 8;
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
