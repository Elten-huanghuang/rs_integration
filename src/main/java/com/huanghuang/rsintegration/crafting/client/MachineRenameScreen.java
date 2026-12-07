package com.huanghuang.rsintegration.crafting.client;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.client.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.plan.client.PlanTooltips;
import com.huanghuang.rsintegration.crafting.plan.client.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.plan.client.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.machine.client.MachineDisplayNameResolver;
import com.huanghuang.rsintegration.machine.client.MachineTabRenderer;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
import com.huanghuang.rsintegration.network.binding.BindingInfo;
import com.huanghuang.rsintegration.network.binding.BindingStorage;
import com.huanghuang.rsintegration.network.binding.MachineRenamePacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

/** 为单条机器绑定设置名称；留空恢复方块原名。 */
final class MachineRenameScreen extends Screen {
    private static final int HEADER_H = 34;
    private static final int FOOTER_H = 32;
    private static final int PANEL_H = 158;

    private final Runnable back;
    private final BindingInfo machine;
    private final String originalName;
    private String draft;
    private PlanFlatEditBox nameBox;
    private FlatButton resetButton;
    private int panelX;
    private int panelY;
    private int panelWidth;
    private int inputX, inputY, inputW;

    MachineRenameScreen(BindingInfo machine, Runnable back) {
        super(Component.translatable("rsi.control_center.rename"));
        this.machine = machine;
        this.back = back;
        this.originalName = MachineDisplayNameResolver.defaultDisplayName(machine).getString();
        this.draft = machine.customName().isEmpty() ? this.originalName : machine.customName();
    }

    @Override
    protected void init() {
        clearWidgets();
        panelWidth = Math.max(240, Math.min(360, width - 24));
        panelX = (width - panelWidth) / 2;
        panelY = (height - PANEL_H) / 2;

        addRenderableWidget(new FlatButton(panelX + panelWidth - 26, panelY + 8, 18, 18,
                Component.literal("×"), b -> onClose())
                .tip(PlanTooltips.action(
                        "rsi.control_center.close.title",
                        "rsi.control_center.close.body",
                        "rsi.control_center.close.hint")));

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

        resetButton = addRenderableWidget(new FlatButton(inputX + inputW + 6, inputY, resetW, 20,
                Component.translatable("rsi.control_center.rename.reset"), b -> {
                    nameBox.setValue(originalName);
                    nameBox.moveCursorToEnd();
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
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (nameBox != null) {
            nameBox.setTextColor(Color.TEXT.value());
            nameBox.setTextColorUneditable(Color.MUTED.value());
        }

        ControlCenterChrome.renderFrame(g, width, height, panelX, panelY, panelWidth, PANEL_H,
                HEADER_H, FOOTER_H, partialTick);

        // 顶栏
        ControlCenterChrome.drawHubIcon(g, panelX + 10, panelY + 8, 18, 1);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, title.getString(), panelWidth - 68),
                panelX + 34, PlanUiDraw.textCenterY(font, panelY, HEADER_H), Color.TEXT.value(), false);

        // 机器身份摘要卡
        PlanUiDraw.slot(g, panelX + 12, panelY + 42, 24, 24);
        ItemStack icon = MachineTabRenderer.resolveIcon(machine);
        if (!icon.isEmpty()) InkFluidRenderer.render(g, icon, panelX + 16, panelY + 46);
        String original = MachineDisplayNameResolver.defaultDisplayName(machine).getString();
        String location = SharedText.DETAIL_PAIR.text(MachineManagementScreen.dimensionLabel(machine.dim()),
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

        super.render(g, mouseX, mouseY, partialTick);
        ControlCenterChrome.renderWidgetTooltips(g, font, children(), mouseX, mouseY, false);
    }

    private void save() {
        if (machine.bindingBookId() != null && machine.endpointId() != null) {
            String trimmed = draft == null ? "" : draft.trim();
            String custom = trimmed.equals(originalName) ? "" : trimmed;
            NetworkHandler.CHANNEL.sendToServer(new MachineRenamePacket(
                    machine.bindingBookId(), machine.endpointId(), custom));
        }
        onClose();
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (button == 0 && nameBox != null
                && x >= inputX && x < inputX + inputW && y >= inputY && y < inputY + 20) {
            setFocused(nameBox);
            nameBox.setFocused(true);
            return nameBox.mouseClicked(x, y, button);
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            save();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        back.run();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
