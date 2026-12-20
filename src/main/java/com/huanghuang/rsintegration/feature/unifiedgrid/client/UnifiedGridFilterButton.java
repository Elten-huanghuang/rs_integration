package com.huanghuang.rsintegration.feature.unifiedgrid.client;

import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.refinedmods.refinedstorage.screen.widget.sidebutton.SideButton;
import com.huanghuang.rsintegration.client.widget.RsSideIcon;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/** 使用原版侧按钮布局，窗口缩放时随原版按钮重新排布。 */
public final class UnifiedGridFilterButton extends SideButton {
    private final GridScreen grid;

    public UnifiedGridFilterButton(GridScreen screen) { super(screen); grid = screen; }

    @Override public void onPress() {
        if (grid.getView() instanceof UnifiedGridView view) view.cycleFilter();
    }

    @Override protected void renderButtonIcon(GuiGraphics graphics, int x, int y) {
        if (!(grid.getView() instanceof UnifiedGridView view)) return;
        RsSideIcon icon = switch (view.filter()) {
            case UnifiedGridView.FILTER_ITEMS -> RsSideIcon.ITEMS;
            case UnifiedGridView.FILTER_FLUIDS_AND_MAGIC -> RsSideIcon.FLUID;
            default -> RsSideIcon.ALL;
        };
        icon.draw(graphics, x, y);
    }

    @Override protected String getSideButtonTooltip() {
        // SideButton 的 tooltip 接口只收 String，这里靠 zh_cn 语言表就地解析：客户端渲染
        // 路径会正常走 LanguageMap，不是服务端预渲染，中文能出来。
        return grid.getView() instanceof UnifiedGridView view
                ? view.filterLabel().getString() + "\n"
                + Component.translatable("rs_integration.unified_grid.container_hint").getString()
                : "";
    }
}
