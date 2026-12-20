package com.huanghuang.rsintegration.crafting.client;

import com.huanghuang.rsintegration.client.ui.CloseToGame;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.machine.client.MachineDisplayNameResolver;
import com.huanghuang.rsintegration.machine.client.MachineTabRenderer;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.MachineRenamePacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.gui.GuiGraphics;
import com.huanghuang.rsintegration.client.gui.ControlCenterScreen;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.function.Consumer;

/** 为单条机器绑定设置名称；留空恢复方块原名。 */
final class MachineRenameScreen extends ControlCenterScreen {
    private static final int HEADER_H = 34;
    private static final int FOOTER_H = 32;
    private static final int PANEL_H = 158;

    private final Consumer<Boolean> back;
    @FunctionalInterface
    interface Backdrop {
        void draw(GuiGraphics g, int width, int height, float partialTick);
    }
    private final Backdrop source;
    private final BindingInfo machine;
    private final String originalName;
    private String draft;
    private PlanFlatEditBox nameBox;
    private FlatButton resetButton;
    private int panelX;
    private int panelY;
    private int panelWidth;
    private int inputX, inputY, inputW;

    MachineRenameScreen(BindingInfo machine, Backdrop source, Consumer<Boolean> back) {
        super(Component.translatable("rsi.control_center.rename"));
        this.machine = machine;
        this.back = back;
        this.source = source;
        this.originalName = MachineDisplayNameResolver.defaultDisplayName(machine).getString();
        this.draft = machine.customName().isEmpty() ? this.originalName : machine.customName();
    }

    @Override
    protected Rect2i centerBounds() {
        return new Rect2i(panelX, panelY, panelWidth, PANEL_H);
    }

    @Override
    protected void initCenter() {
        clearWidgets();
        panelWidth = Math.max(240, Math.min(centerMoon() ? 272 : 360, canvasWidth() - 24));
        panelX = (canvasWidth() - panelWidth) / 2;
        panelY = (canvasHeight() - PANEL_H) / 2;

        addRenderableWidget(new FlatButton(panelX + panelWidth - 26, panelY + 8, 18, 18,
                Component.literal("×"), b -> CloseToGame.close(minecraft)));

        int resetW = 62;
        inputX = panelX + 12;
        inputY = panelY + 76;
        inputW = Math.max(80, panelWidth - 24 - resetW - 6);

        nameBox = new PlanFlatEditBox(font, inputX + 6, inputY + 6,
                Math.max(1, inputW - 12), 10, title);
        nameBox.setMaxLength(BindingStorage.MAX_CUSTOM_NAME_LENGTH);
        nameBox.setHint(MachineDisplayNameResolver.defaultDisplayName(machine));
        nameBox.setValue(draft);
        nameBox.moveCursorToEnd();
        nameBox.setResponder(value -> {
            draft = value == null ? "" : value;
            updateResetState();
        });
        addRenderableWidget(nameBox);
        setInitialFocus(nameBox);
        if (centerMoon()) nameBox.setHighlightPos(0);

        resetButton = addRenderableWidget(new FlatButton(inputX + inputW + 6, inputY, resetW, 20,
                Component.translatable("rsi.control_center.rename.reset"), b -> {
                    nameBox.setValue(originalName);
                    nameBox.moveCursorToEnd();
                    setFocused(nameBox);
                    draft = originalName;
                    updateResetState();
                })
                .tip(PlanTooltips.action(
                        "rsi.control_center.rename.reset",
                        "rsi.control_center.rename.reset.body")));
        updateResetState();

        int footerBtnY = panelY + PANEL_H - FOOTER_H + 6;
        int btnW = 78;
        addRenderableWidget(new FlatButton(panelX + panelWidth - 12 - btnW * 2 - 6, footerBtnY,
                btnW, 20, Component.translatable("gui.cancel"), b -> onClose())
                .tip(PlanTooltips.action("gui.cancel", "rsi.control_center.rename.cancel.body")));
        addRenderableWidget(new FlatButton(panelX + panelWidth - 12 - btnW, footerBtnY,
                btnW, 20, Component.translatable("rsi.control_center.rename.save"), b -> save())
                .style(FlatButton.Style.SELECTED)
                .tip(PlanTooltips.action(
                        "rsi.control_center.rename.save",
                        "rsi.control_center.rename.save.body",
                        "rsi.control_center.rename.save.hint")));
    }

    private void updateResetState() {
        if (resetButton != null) {
            String trimmed = draft == null ? "" : draft.trim();
            resetButton.active = !trimmed.equals(originalName);
        }
    }

    @Override
    public void tick() {
        if (nameBox != null) nameBox.tick();
    }

    @Override
    public void renderCenter(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (nameBox != null) {
            nameBox.setTextColor(Color.TEXT.value());
            nameBox.setTextColorUneditable(Color.MUTED.value());
        }

        if (centerMoon()) {
            renderDialog(g, mouseX, mouseY, partialTick);
            return;
        }
        ControlCenterChrome.renderFrame(g, canvasWidth(), canvasHeight(), panelX, panelY, panelWidth, PANEL_H,
                HEADER_H, FOOTER_H, partialTick);

        // 顶栏
        ControlCenterChrome.drawHubIcon(g, panelX + 10, panelY + 8, 18, 1);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, title.getString(), panelWidth - 68),
                panelX + 34, PlanUiDraw.textCenterY(font, panelY, HEADER_H), Color.TEXT.value(), false);

        // 机器身份摘要卡
        ItemStack icon = MachineTabRenderer.resolveIcon(machine);
        if (!icon.isEmpty()) FluidTokenRenderer.render(g, icon, panelX + 16, panelY + 46);
        String original = MachineDisplayNameResolver.defaultDisplayName(machine).getString();
        String location = SharedText.DETAIL_PAIR.text(SharedText.dimensionName(machine.dim()).getString(),
                machine.pos().toShortString()).getString();
        g.drawString(font, PlanWorkspaceChrome.fitText(font, original, panelWidth - 54),
                panelX + 42, panelY + 44, Color.TEXT.value(), false);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, location, panelWidth - 54),
                panelX + 42, panelY + 56, Color.MUTED.value(), false);

        // 输入凹槽
        PlanUiDraw.well(g, inputX, inputY, inputW, 20);
        if (nameBox != null && nameBox.isFocused()) {
            g.renderOutline(inputX, inputY, inputW, 20, Color.ACTIVE_BORDER.value());
        }
        g.drawString(font, PlanWorkspaceChrome.fitText(font,
                        Component.translatable("rsi.control_center.rename.hint").getString(), panelWidth - 24),
                panelX + 12, inputY + 26, Color.MUTED.value(), false);

        super.renderWidgets(g, mouseX, mouseY, partialTick);
        ControlCenterChrome.renderWidgetTooltips(g, font, children(), mouseX, mouseY, false);
    }

    private void renderDialog(GuiGraphics g, int mx, int my, float pt) {
        source.draw(g, canvasWidth(), canvasHeight(), pt);
        g.pose().pushPose();
        try {
            g.pose().translate(0, 0, 280);
            g.fill(0, 0, canvasWidth(), canvasHeight(), 0xa8000000);
            int x = panelX, y = panelY;
            PlanSurface.frame(g, x, y, panelWidth, PANEL_H, Color.PANEL.value(), Color.BORDER.value());
            PlanControlIcon.EDIT.paint(g, x + 17, y + 17, 10, Color.ACCENT.value());
            PlanSurface.strong(g, font, title.getString(), x + 30, y + 13, Color.TEXT.value());
            int rim = PlanSurface.frameInset();
            PlanSurface.line(g, x + rim, y + HEADER_H, x + panelWidth - rim, y + HEADER_H, Color.BORDER.value());
            ItemStack icon = MachineTabRenderer.resolveIcon(machine);
            if (!icon.isEmpty()) FluidTokenRenderer.render(g, icon, x + 12, y + 43, 22);
            String location = SharedText.DETAIL_PAIR.text(SharedText.dimensionName(machine.dim()).getString(),
                    machine.pos().toShortString()).getString();
            PlanSurface.strong(g, font, PlanWorkspaceChrome.fitText(font, originalName, panelWidth - 55),
                    x + 42, y + 43, Color.TEXT.value());
            g.drawString(font, PlanWorkspaceChrome.fitText(font, location, panelWidth - 55),
                    x + 42, y + 56, Color.MUTED.value(), false);
            PlanSurface.button(g, inputX, inputY, inputW, 20, Color.BACKGROUND.value(),
                    (nameBox.isFocused() ? Color.ACCENT : Color.BORDER).value());
            String counter = draft.length() + " / " + BindingStorage.MAX_CUSTOM_NAME_LENGTH;
            int counterX = x + panelWidth - 12 - font.width(counter);
            g.drawString(font, counter, counterX, inputY + 26, Color.MUTED.value(), false);
            String hint = Component.translatable("rsi.control_center.rename.hint").getString();
            g.drawString(font, PlanWorkspaceChrome.fitText(font, hint, counterX - inputX - 5), inputX,
                    inputY + 26, Color.MUTED.value(), false);
            super.renderWidgets(g, mx, my, pt);
            ControlCenterChrome.renderWidgetTooltips(g, font, children(), mx, my, false);
        } finally {
            g.pose().popPose();
        }
    }

    private void save() {
        if (machine.bindingBookId() != null && machine.endpointId() != null) {
            String trimmed = draft == null ? "" : draft.trim();
            String custom = trimmed.equals(originalName) ? "" : trimmed;
            NetworkHandler.CHANNEL.sendToServer(new MachineRenamePacket(
                    machine.bindingBookId(), machine.endpointId(), custom));
            back.accept(true);
            return;
        }
        onClose();
    }

    @Override
    public boolean centerMouseClicked(double x, double y, int button) {
        // Dispatch directly so vanilla's post-click focus assignment doesn't take
        // keyboard focus away from the input after restoring the default name.
        if (button == 0 && resetButton != null && resetButton.mouseClicked(x, y, button)) return true;
        if (button == 0 && nameBox != null
                && x >= inputX && x < inputX + inputW && y >= inputY && y < inputY + 20) {
            setFocused(nameBox);
            nameBox.setFocused(true);
            nameBox.mouseClicked(x, y, button);
            return true;
        }
        return super.centerMouseClicked(x, y, button);
    }

    @Override
    protected boolean centerKeyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            save();
            return true;
        }
        return super.centerKeyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        back.accept(false);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
