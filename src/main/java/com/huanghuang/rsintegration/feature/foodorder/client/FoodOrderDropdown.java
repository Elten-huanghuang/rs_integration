package com.huanghuang.rsintegration.feature.foodorder.client;

import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import org.lwjgl.glfw.GLFW;

import java.util.function.Consumer;

/** 菜单选项在屏幕最后绘制，展开时优先处理输入，避免点击穿透到食物列表。 */
public final class FoodOrderDropdown extends Button {
    private static final FoodOrderViewMode[] MODES = FoodOrderViewMode.values();
    private final Font font;
    private final Consumer<FoodOrderViewMode> onChange;
    private FoodOrderViewMode mode;
    private boolean expanded;
    private int highlighted;

    FoodOrderDropdown(Font font, int x, int y, int width, int height,
                      FoodOrderViewMode mode, Consumer<FoodOrderViewMode> onChange) {
        super(x, y, width, height, mode.label(), button -> {}, DEFAULT_NARRATION);
        this.font = font;
        this.onChange = onChange;
        setMode(mode);
    }

    void setMode(FoodOrderViewMode mode) {
        this.mode = mode;
        setMessage(mode.label());
        if (!expanded) {
            highlighted = mode.ordinal();
        }
    }

    boolean isExpanded() {
        return expanded;
    }

    @Override
    public void onPress() {
        expanded = !expanded;
        highlighted = mode.ordinal();
    }

    @Override
    public void setFocused(boolean focused) {
        super.setFocused(focused);
        if (!focused) {
            expanded = false;
        }
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        boolean hot = expanded || WidgetHighlight.visible(this);
        PlanSurface.button(graphics, x, y, width, height, hot ? Color.SELECTED.value() : Color.SURFACE.value(),
                hot ? Color.ACCENT.value() : Color.BORDER.value());
        String label = font.plainSubstrByWidth(getMessage().getString(), Math.max(0, width - 22));
        graphics.drawString(font, label, x + 6, y + (height - 8) / 2, Color.TEXT.value(), false);
        (expanded ? PlanControlIcon.UP : PlanControlIcon.CHEVRON).paint(graphics, x + width - 9,
                y + height / 2, 10, hot ? Color.ACCENT.value() : Color.MUTED.value());
    }

    void renderPopup(GuiGraphics graphics, int mouseX, int mouseY) {
        if (!expanded) return;
        PlanGraphics.renderLayer(graphics, 400, () -> {
            int top = popupY();
            PlanSurface.card(graphics, getX() - 2, top - 2, width + 4, MODES.length * height + 4,
                    PlanUiDraw.withAlpha(Color.PANEL.value(), 255), Color.BORDER.value(), false);
            int hovered = optionAt(mouseX, mouseY);
            for (int index = 0; index < MODES.length; index++) {
                int y = top + index * height;
                boolean hot = index == (hovered < 0 ? highlighted : hovered);
                boolean selected = MODES[index] == mode;
                if (hot || selected) {
                    PlanSurface.button(graphics, getX(), y, width, height,
                            selected ? Color.SELECTED.value() : Color.HOVER.value(),
                            hot ? Color.ACCENT.value() : Color.BORDER.value());
                }
                String label = font.plainSubstrByWidth(MODES[index].label().getString(), Math.max(0, width - 22));
                graphics.drawString(font, label, getX() + 6, y + (height - 8) / 2, Color.TEXT.value(), false);
                if (selected) PlanControlIcon.CHECK.paint(graphics, getX() + width - 9, y + height / 2,
                        10, Color.ACCENT.value());
            }
        });
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!expanded) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        int option = optionAt(mouseX, mouseY);
        if (button == 0 && option >= 0) {
            select(option);
            return true;
        }
        boolean clickedButton = isMouseOver(mouseX, mouseY);
        expanded = false;
        if (!clickedButton) {
            setFocused(false);
        }
        return clickedButton;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!expanded) {
            return false;
        }
        highlighted = Math.floorMod(highlighted - (int) Math.signum(delta), MODES.length);
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!active || !visible) {
            return false;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER
                || keyCode == GLFW.GLFW_KEY_SPACE) {
            if (expanded) {
                select(highlighted);
            } else {
                onPress();
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_UP || keyCode == GLFW.GLFW_KEY_DOWN) {
            if (!expanded) {
                onPress();
            } else {
                highlighted = Math.floorMod(highlighted + (keyCode == GLFW.GLFW_KEY_DOWN ? 1 : -1),
                        MODES.length);
            }
            return true;
        }
        if (expanded && (keyCode == GLFW.GLFW_KEY_HOME || keyCode == GLFW.GLFW_KEY_END)) {
            highlighted = keyCode == GLFW.GLFW_KEY_HOME ? 0 : MODES.length - 1;
            return true;
        }
        if (expanded && (keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_TAB)) {
            expanded = false;
            return keyCode == GLFW.GLFW_KEY_ESCAPE;
        }
        return false;
    }

    private void select(int index) {
        expanded = false;
        FoodOrderViewMode previous = mode;
        setMode(MODES[index]);
        if (mode != previous) {
            onChange.accept(mode);
        }
    }

    private int popupY() {
        return getY() + height + 4;
    }

    private int optionAt(double mouseX, double mouseY) {
        if (mouseX < getX() || mouseX >= getX() + width || mouseY < popupY()
                || mouseY >= popupY() + MODES.length * height) {
            return -1;
        }
        return (int) ((mouseY - popupY()) / height);
    }
}
