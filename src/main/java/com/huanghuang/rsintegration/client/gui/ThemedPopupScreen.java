package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.nio.file.Path;
import java.util.List;

/** 独立配置弹窗共用的窗框、主题作用域及浮层生命周期。 */
@OnlyIn(Dist.CLIENT)
public abstract class ThemedPopupScreen extends Screen {
    protected static final int HEADER_H = 30;
    protected static final int FOOTER_H = 32;
    protected UiRect panel = UiRect.EMPTY;
    protected final CraftingThemeButton themeButton;
    private final UiBackgroundTarget target;
    private PlanGraphics popupGraphics;
    private final int preferredWidth;
    private final int preferredHeight;

    protected ThemedPopupScreen(Component title, UiBackgroundTarget target, int width, int height) {
        super(title);
        this.target = target;
        preferredWidth = width;
        preferredHeight = height;
        themeButton = new CraftingThemeButton(0, 0, target);
    }

    @Override
    protected final void init() {
        popupGraphics = null;
        panel = UiRect.centered(width, height, preferredWidth, preferredHeight);
        int closeX = panel.right() - 26;
        // 缩放只重新挂载按钮，保留轮盘、背景草稿和编辑器的输入状态。
        themeButton.setX(closeX - CraftingThemeButton.SIZE - 4);
        themeButton.setY(panel.y() + 6);
        themeButton.setWheelViewport(width, height);
        addRenderableWidget(themeButton);
        addRenderableWidget(new FlatButton(closeX, panel.y() + 6, 18, 18,
                Component.literal("×"), b -> closeWindow()));
        initPopup();
    }

    protected void closeWindow() { onClose(); }

    protected abstract void initPopup();

    @Override
    public void removed() {
        themeButton.closeOverlay();
        super.removed();
    }

    @Override
    public final void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        PlanUiConfig.withScopedColors(CraftingThemeButton.scopeFor(target), () -> {
            // 控件使用原版 GUI 坐标，同一弹窗共用一个绘制批次。
            if (popupGraphics == null || !popupGraphics.matches(graphics, 1, width, height)) {
                popupGraphics = new PlanGraphics(graphics, 1, width, height);
                if (target == UiBackgroundTarget.AUTO_EAT) popupGraphics.useSquareCorners();
            }
            popupGraphics.draw(graphics, g -> renderPanel(g, mouseX, mouseY, partialTick));
        });
    }

    private void renderPanel(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        ControlCenterChrome.renderFrame(graphics, width, height, panel.x(), panel.y(), panel.w(), panel.h(),
                HEADER_H, FOOTER_H, partialTick, target);
        boolean covered = themeButton.isWheelOpen();
        renderPopup(graphics, covered ? -10000 : mouseX, covered ? -10000 : mouseY, partialTick);
    }

    protected abstract void renderPopup(GuiGraphics graphics, int mouseX, int mouseY, float partialTick);

    protected final void renderHeader(GuiGraphics graphics, String label, String detail) {
        int x = panel.x() + 12;
        int y = PlanUiDraw.textCenterY(font, panel.y(), HEADER_H);
        int right = themeButton.getX() - 8;
        if (!detail.isEmpty()) {
            String fitted = PlanWorkspaceChrome.fitText(font, detail, Math.max(0, right - x - 46));
            right -= font.width(fitted);
            graphics.drawString(font, fitted, right, y, Color.MUTED.value(), false);
            right -= 6;
        }
        PlanSurface.strong(graphics, font, PlanWorkspaceChrome.fitText(font, label, right - x), x, y, Color.TEXT.value());
    }

    protected final void renderWidgets(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    /** 凹槽内边距也属于输入框；直接按文字坐标定位光标，避免二次命中检测。 */
    protected final boolean focusInput(PlanFlatEditBox field, double mouseX, double mouseY) {
        setFocused(field);
        field.onClick(mouseX, mouseY);
        return true;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return themeButton.wheelMouseDragged(x, y, button) || super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return themeButton.wheelMouseReleased(button) || super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        return themeButton.wheelScrolled(delta) || super.mouseScrolled(x, y, delta);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        return themeButton.wheelKeyPressed(key, scanCode, modifiers) || super.keyPressed(key, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int key, int scanCode, int modifiers) {
        return themeButton.isWheelOpen() || super.keyReleased(key, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        return themeButton.wheelCharTyped(character, modifiers) || super.charTyped(character, modifiers);
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (!themeButton.wheelFilesDrop(paths)) super.onFilesDrop(paths);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
