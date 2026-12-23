package com.huanghuang.rsintegration.client.recipe.screen;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.client.recipe.screen.RecipeTargetChoices.Choice;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.function.IntConsumer;

/** 弹窗与锚点共用逻辑坐标，并拦截弹窗外的点击。 */
final class RecipeTargetFilter extends Button {
    private static final int ROW = 20;
    private final Font font;
    private final List<Choice> choices;
    private final PlanControlIcon icon;
    private final IntConsumer onSelect;
    private final UiRect popup;
    private final int visibleRows;
    private int selected, cursor, offset;
    private final UiScroll scroll = new UiScroll();
    private int pointerX, pointerY;
    private boolean keyboard;

    RecipeTargetFilter(Font font, int x, int y, int screenHeight, List<Choice> choices, int selected,
                       PlanControlIcon icon, OnPress onPress, IntConsumer onSelect) {
        super(x, y, 76, 20, Component.literal(choices.get(selected).label()), onPress, DEFAULT_NARRATION);
        this.font = font;
        this.choices = choices;
        this.icon = icon;
        this.onSelect = onSelect;
        this.selected = selected;
        visibleRows = Math.min(choices.size(), Math.min(10, (screenHeight - y - 34) / ROW));
        popup = new UiRect(x + width - 128, y + 22, 128, visibleRows * ROW + 6);
        focusSelected();
    }

    void focusSelected() {
        scroll.endDrag();
        keyboard = false;
        cursor = selected;
        offset = Math.max(0, Math.min(cursor - visibleRows / 2, choices.size() - visibleRows));
    }

    void wheel(double amount) {
        keyboard = false;
        offset = Math.max(0, Math.min(choices.size() - visibleRows, offset - (int) Math.signum(amount)));
        cursor = Math.max(offset, Math.min(offset + visibleRows - 1, cursor));
    }

    private int at(double x, double y) {
        if (!popup.inset(3).contains(x, y)) return -1;
        return offset + ((int) y - popup.y() - 3) / ROW;
    }

    private void select(int index) {
        selected = index;
        setMessage(Component.literal(choices.get(index).label()));
        onSelect.accept(index);
    }

    boolean grabScrollbar(double x, double y) {
        int height = popup.h() - 6;
        scroll.setExtent(choices.size(), visibleRows);
        scroll.setOffset(offset);
        if (!scroll.beginDrag(new UiRect(popup.right() - 7, popup.y() + 3, 7, height),
                Math.max(9, visibleRows * height / choices.size()), x, y)) return false;
        syncScroll();
        return true;
    }

    boolean dragScrollbar(double y, int button) {
        if (button != 0 || !scroll.drag(y)) return false;
        syncScroll();
        return true;
    }

    private void syncScroll() {
        offset = scroll.offset();
        cursor = Math.max(offset, Math.min(cursor, offset + visibleRows - 1));
    }

    void releaseScrollbar() { scroll.endDrag(); }

    void click(double x, double y) {
        int index = at(x, y);
        if (index >= 0) select(index);
    }

    /** 返回 true 时关闭弹窗。 */
    boolean menuKey(int key) {
        switch (key) {
            case GLFW.GLFW_KEY_HOME -> cursor = 0;
            case GLFW.GLFW_KEY_END -> cursor = choices.size() - 1;
            case GLFW.GLFW_KEY_PAGE_DOWN -> cursor += visibleRows;
            case GLFW.GLFW_KEY_PAGE_UP -> cursor -= visibleRows;
            case GLFW.GLFW_KEY_DOWN -> cursor++;
            case GLFW.GLFW_KEY_UP -> cursor--;
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE -> {
                select(cursor);
                return true;
            }
            case GLFW.GLFW_KEY_ESCAPE, GLFW.GLFW_KEY_TAB -> { return true; }
            default -> { return false; }
        }
        keyboard = true;
        cursor = Math.min(choices.size() - 1, Math.max(cursor, 0));
        offset = Math.max(cursor - visibleRows + 1, Math.min(offset, cursor));
        return false;
    }

    @Override protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
        int x = getX(), y = getY(), mid = y + height / 2;
        boolean focus = WidgetHighlight.visible(this);
        PlanSurface.button(g, x, y, width, height, (selected > 0 ? Color.SELECTED : Color.SURFACE).value(),
                (focus || selected > 0 ? Color.ACTIVE_BORDER : Color.BORDER).value());
        int tone = (selected > 0 ? Color.ACCENT : Color.MUTED).value();
        icon.paint(g, x + 9, mid, 9, tone);
        PlanControlIcon.CHEVRON.paint(g, x + width - 8, mid, 7, tone);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, getMessage().getString(), width - 31),
                x + 17, mid - 4, Color.TEXT.value(), false);
    }

    void renderMenu(GuiGraphics g, int mx, int my) {
        g.pose().pushPose();
        g.pose().translate(0, 0, UiDepth.ABOVE_ITEMS);
        int x = popup.x(), y = popup.y();
        PlanSurface.card(g, x, y, popup.w(), popup.h(), Color.PANEL.value(), Color.NODE_BORDER.value(), false);
        if (pointerX != mx || pointerY != my) {
            keyboard = false;
            pointerX = mx;
            pointerY = my;
        }
        int hover = keyboard || scroll.isDragging() ? -1 : at(mx, my);
        if (hover >= 0) cursor = hover;
        for (int i = 0; i < visibleRows; i++) {
            int index = i + offset, top = y + 3 + i * ROW;
            Choice choice = choices.get(index);
            if (index == cursor || index == selected) {
                PlanSurface.button(g, x + 3, top, popup.w() - 6, ROW,
                        (index == selected ? Color.SELECTED : Color.HOVER).value(), 0);
            }
            int left = x + 9;
            if (!choice.icon().isEmpty()) {
                g.renderItem(choice.icon(), left, top + 2);
                left += 20;
            }
            g.drawString(font, PlanWorkspaceChrome.fitText(font, choice.label(), popup.right() - 18 - left),
                    left, top + 6, (index == selected ? Color.ACCENT : Color.TEXT).value(), false);
            if (selected == index) PlanControlIcon.CHECK.paint(g, popup.right() - 11, top + 10, 8, Color.ACCENT.value());
        }
        if (choices.size() > visibleRows) {
            int h = popup.h() - 6;
            int thumb = Math.max(9, visibleRows * h / choices.size());
            int start = y + 3 + offset * (h - thumb) / (choices.size() - visibleRows);
            if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
                UiDraw.scrollRail(g, popup.right() - 3, y + 3, 2, h, start, thumb,
                        Color.BORDER.value(), Color.ACCENT.value());
            } else g.fill(popup.right() - 3, start, popup.right() - 1, start + thumb, Color.ACCENT.value());
        }
        if (hover >= 0 && !choices.get(hover).icon().isEmpty()) {
            g.renderTooltip(font, choices.get(hover).icon(), mx, my);
        }
        g.pose().popPose();
    }
}
