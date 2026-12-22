package com.huanghuang.rsintegration.feature.experience.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.experience.ExperiencePoints;
import com.huanghuang.rsintegration.feature.experience.ExperienceWandNetwork;
import com.huanghuang.rsintegration.feature.experience.ExperienceWandNetwork.Action;
import com.huanghuang.rsintegration.feature.experience.ExperienceWandNetwork.StatePacket;
import com.huanghuang.rsintegration.feature.experience.ExperienceWandSettings;
import com.huanghuang.rsintegration.feature.experience.ExperienceWandSettings.Mode;
import com.huanghuang.rsintegration.feature.experience.ResonantExperienceWandItem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** 静态液态经验主题；沿用原版控件的输入、焦点与键盘操作。 */
public final class ExperienceWandScreen extends Screen {
    private static final int PANEL_WIDTH = 360, PANEL_HEIGHT = 248;
    private static final int TEXT = 0x334337, MUTED = 0x68796C, GREEN = 0x416A37, CYAN = 0x336B66, ERROR = 0xAA4A39;
    private static final ResourceLocation LIQUID =
            new ResourceLocation("rs_integration", "textures/block/experience_still.png");

    private StatePacket state;
    private Mode mode;
    private boolean mending, dirty;
    private String targetDraft, manualDraft;
    private UiRect panel = UiRect.EMPTY;
    private int overviewBottom, targetY, manualY, footerY, ticks, actionCooldown;
    private EditBox targetField, manualField;
    private Button stopButton;
    private final List<WandButton> modeButtons = new ArrayList<>();
    private final List<Button> actionButtons = new ArrayList<>();

    public ExperienceWandScreen(StatePacket state) {
        super(RsiItems.RESONANT_EXPERIENCE_WAND.get().getDescription());
        this.state = state;
        mode = state.settings().mode();
        mending = state.settings().mending();
        targetDraft = Integer.toString(state.settings().targetLevel());
        manualDraft = Integer.toString(state.settings().manualLevels());
    }

    public void accept(StatePacket packet) {
        if (state.id().equals(packet.id()) && state.hand() == packet.hand()) {
            state = packet;
            if (!dirty) mode = packet.settings().mode();
            updateButtons();
        }
    }

    @Override
    protected void init() {
        panel = UiRect.centered(width, height, Math.min(PANEL_WIDTH, width - 12), Math.min(PANEL_HEIGHT, height - 16));
        overviewBottom = panel.y() + Math.max(76, panel.h() - 156);
        int modeY = overviewBottom + 7;
        targetY = modeY + 28;
        manualY = targetY + 34;
        footerY = panel.bottom() - 28;
        modeButtons.clear();
        actionButtons.clear();

        Mode[] modes = Mode.values();
        int modeW = (panel.w() - 24) / modes.length;
        for (Mode candidate : modes) {
            int i = candidate.ordinal();
            int bx = panel.x() + 12 + i * modeW;
            int bw = i == modes.length - 1 ? panel.right() - 12 - bx : modeW;
            WandButton btn = new WandButton(bx, modeY, bw, 22, modeName(candidate), unused -> {
                mode = candidate;
                dirty = true;
                send(Action.SAVE);
                updateButtons();
            }, GREEN, Icon.NONE);
            btn.setTooltip(Tooltip.create(text("mode." + candidate.name().toLowerCase(Locale.ROOT) + ".tip")));
            modeButtons.add(addRenderableWidget(btn));
        }

        targetField = numberField(panel.x() + 100, targetY, panel.w() - 164, targetDraft, "target_label",
                text("range", format(ExperiencePoints.MAX_LEVEL)), v -> targetDraft = v);
        addRenderableWidget(new WandButton(panel.right() - 60, targetY, 22, 22,
                text("decrease"), unused -> step(-1), GREEN, Icon.MINUS)).setTooltip(Tooltip.create(text("decrease")));
        addRenderableWidget(new WandButton(panel.right() - 34, targetY, 22, 22,
                text("increase"), unused -> step(1), GREEN, Icon.PLUS)).setTooltip(Tooltip.create(text("increase")));
        manualField = numberField(panel.x() + 52, manualY, 56, manualDraft, "manual_label",
                text("manual_range", format(ExperiencePoints.MAX_LEVEL)), v -> manualDraft = v);

        int actionW = (panel.w() - 132) / 2, half = (panel.w() - 28) / 2;
        action("deposit", Action.STORE_LEVELS, panel.x() + 116, manualY, actionW, GREEN, Icon.DEPOSIT);
        action("withdraw", Action.TAKE_LEVELS, panel.x() + 120 + actionW, manualY, panel.w() - 132 - actionW, CYAN, Icon.WITHDRAW);
        action("store_all", Action.STORE_ALL, panel.x() + 12, manualY + 26, half, GREEN, Icon.DEPOSIT);
        action("take_all", Action.TAKE_ALL, panel.x() + 16 + half, manualY + 26, panel.w() - 28 - half, CYAN, Icon.WITHDRAW);

        Checkbox checkbox = new Checkbox(panel.x() + 12, footerY, panel.w() - 100, 20, text("mending"), mending) {
            @Override
            public void onPress() {
                super.onPress();
                mending = selected();
                dirty = true;
                send(Action.SAVE);
            }

            @Override
            public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
                int x = getX(), y = getY() + 4;
                UiDraw.box(g, new UiRect(x, y, 24, 12), selected() ? 0xFF5A8248 : 0xFFA4B1A5,
                        0xFF000000 | (isHoveredOrFocused() ? GREEN : 0x8B9E8D));
                int thumb = x + (selected() ? 14 : 2);
                g.fill(thumb, y + 2, thumb + 8, y + 10, 0xFFF3F6ED);
                drawTrimmed(g, getMessage(), x + 31, getY() + 6, getWidth() - 31, TEXT);
            }
        };
        checkbox.setTooltip(Tooltip.create(text("mending.tip")));
        addRenderableWidget(checkbox);
        addRenderableWidget(new WandButton(panel.right() - 76, footerY, 64, 20,
                Component.translatable("gui.done"), unused -> onClose(), GREEN, Icon.NONE));
        stopButton = addRenderableWidget(new WandButton(panel.right() - 54, panel.y() + 5, 18, 18,
                text("stop"), unused -> send(Action.STOP), ERROR, Icon.STOP));
        stopButton.setTooltip(Tooltip.create(text("stop")));
        addRenderableWidget(new WandButton(panel.right() - 30, panel.y() + 5, 18, 18,
                Component.translatable("gui.done"), unused -> onClose(), GREEN, Icon.CLOSE))
                .setTooltip(Tooltip.create(Component.translatable("gui.done")));
        setInitialFocus(targetField);
        updateButtons();
    }

    private EditBox numberField(int x, int y, int fieldWidth, String value, String label,
                                Component tip, Consumer<String> onChange) {
        EditBox field = new EditBox(font, x + 7, y + 7, fieldWidth - 14, 10, text(label));
        field.setBordered(false);
        field.setTextColor(TEXT);
        field.setTextColorUneditable(MUTED);
        field.setMaxLength(9);
        field.setFilter(s -> s.isEmpty() || s.chars().allMatch(c -> c >= '0' && c <= '9'));
        field.setValue(value);
        field.setTooltip(Tooltip.create(tip));
        field.setResponder(v -> { onChange.accept(v); dirty = true; updateButtons(); });
        return addRenderableWidget(field);
    }

    private void action(String label, Action action, int x, int y, int buttonWidth, int accent, Icon icon) {
        var btn = new WandButton(x, y, buttonWidth, 22, text(label), unused -> send(action), accent, icon);
        String tipKey = switch (action) {
            case STORE_LEVELS -> "store_levels";
            case TAKE_LEVELS -> "take_levels";
            default -> label;
        };
        btn.setTooltip(Tooltip.create(text(tipKey)));
        actionButtons.add(addRenderableWidget(btn));
    }

    private void step(int direction) {
        int current = parse(targetDraft, 0);
        if (current < 0) current = state.settings().targetLevel();
        int amount = hasControlDown() ? 1000 : hasShiftDown() ? 10 : 1;
        targetField.setValue(Integer.toString(Math.max(0, Math.min(ExperiencePoints.MAX_LEVEL, current + direction * amount))));
    }

    private boolean valid() { return parse(targetDraft, 0) >= 0 && parse(manualDraft, 1) >= 0; }

    private void send(Action action) {
        if (minecraft == null || minecraft.player == null) return;
        if (action == Action.REFRESH || action == Action.STOP) {
            ExperienceWandNetwork.send(action, state.hand(), state.id(), state.settings());
            if (action == Action.STOP) { actionCooldown = 4; updateButtons(); }
            return;
        }
        if (!valid()) return;
        if (action.isManualTransfer()) mode = Mode.OFF;
        ExperienceWandNetwork.send(action, state.hand(), state.id(),
                new ExperienceWandSettings(mode, parse(targetDraft, 0), mending, parse(manualDraft, 1)));
        dirty = false;
        if (action != Action.SAVE) actionCooldown = 4;
        updateButtons();
    }

    private void updateButtons() {
        boolean ok = valid();
        Mode[] modes = Mode.values();
        for (int i = 0; i < modeButtons.size(); i++) modeButtons.get(i).selected = modes[i] == mode;
        boolean canAct = ok && actionCooldown == 0 && !state.busy() && state.uncertainMb() == 0L;
        for (Button btn : actionButtons) btn.active = canAct;
        if (targetField != null) targetField.setTextColor(parse(targetDraft, 0) < 0 ? ERROR : TEXT);
        if (manualField != null) manualField.setTextColor(parse(manualDraft, 1) < 0 ? ERROR : TEXT);
        if (stopButton != null) { stopButton.visible = state.busy(); stopButton.active = actionCooldown == 0; }
    }

    @Override
    public void tick() {
        if (minecraft == null || minecraft.player == null) return;
        if (!(minecraft.player.getItemInHand(state.hand()).getItem() instanceof ResonantExperienceWandItem)) {
            onClose();
            return;
        }
        targetField.tick();
        manualField.tick();
        if (actionCooldown > 0) { actionCooldown--; updateButtons(); }
        if (++ticks % 20 == 0) send(Action.REFRESH);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        g.fill(panel.x() + 3, panel.y() + 4, panel.right() + 3, panel.bottom() + 4, 0x60000000);
        UiDraw.box(g, new UiRect(panel.x() - 1, panel.y() - 1, panel.w() + 2, panel.h() + 2), 0xFFDDE3DA, 0xFF788A79);
        g.fill(panel.x(), panel.y(), panel.right(), panel.y() + 28, 0xFF2C3930);
        g.fill(panel.x() + 1, panel.y(), panel.right() - 1, panel.y() + 1, 0xFF8DA47D);
        g.fill(panel.x(), panel.y() + 27, panel.right(), panel.y() + 28, 0xFFAAC18C);
        // 仅取液态经验贴图的首帧，界面不播放动画。
        g.fill(panel.x() + 11, panel.y() + 6, panel.x() + 27, panel.y() + 22, 0xFF18261D);
        g.blit(LIQUID, panel.x() + 13, panel.y() + 8, 12, 12, 0, 0, 16, 16, 16, 512);
        g.fill(panel.x() + 13, panel.y() + 8, panel.x() + 25, panel.y() + 9, 0x66FFFFFF);
        drawTrimmed(g, title, panel.x() + 35, panel.y() + 10, panel.w() - 96, 0xF0F6E9);

        Component status = state.uncertainMb() > 0L ? text("uncertain", format(state.uncertainMb()))
                : !state.effective() ? text("other_wand")
                : state.busy() ? text("busy")
                : text(state.connected() ? "connected" : "disconnected");
        int statusColor = state.uncertainMb() > 0L ? ERROR
                : !state.effective() || !state.connected() ? 0x8E692E : state.busy() ? CYAN : GREEN;
        g.fill(panel.x(), panel.y() + 28, panel.right(), overviewBottom, 0xFFEAF0E3);
        g.fill(panel.x() + 12, panel.y() + 35, panel.x() + 16, panel.y() + 39, 0xFF000000 | statusColor);
        drawTrimmed(g, status, panel.x() + 22, panel.y() + 33, panel.w() - 34, statusColor);

        int colW = (panel.w() - 24) / 3, metricY = panel.y() + 47 + Math.max(0, overviewBottom - panel.y() - 76) / 3;
        metric(g, "network_label", state.networkMb() < 0L ? "--" : format(state.networkMb()), panel.x() + 12, metricY, colW - 10, GREEN);
        metric(g, "buffer_label", format(state.bufferedMb()), panel.x() + 12 + colW, metricY, colW - 10, CYAN);
        metric(g, "current_label", format(state.playerLevel()), panel.x() + 12 + colW * 2, metricY, colW - 10, TEXT);
        for (int i = 1; i < 3; i++) {
            int sx = panel.x() + 6 + colW * i;
            g.fill(sx, metricY, sx + 1, metricY + 23, 0xFFCCD8C4);
        }
        g.fill(panel.x() + 12, overviewBottom - 1, panel.right() - 12, overviewBottom, 0xFFBCCCB1);
        g.drawString(font, text("target_label"), panel.x() + 12, targetY + 7, TEXT, false);
        g.fill(panel.x() + 12, manualY - 7, panel.right() - 12, manualY - 6, 0xFFB9C6B6);
        g.drawString(font, text("quantity_label"), panel.x() + 12, manualY + 7, TEXT, false);
        fieldFrame(g, targetField, parse(targetDraft, 0) >= 0);
        fieldFrame(g, manualField, parse(manualDraft, 1) >= 0);
        g.fill(panel.x(), footerY - 5, panel.right(), panel.bottom(), 0xFFCFD9CB);
        g.fill(panel.x() + 12, footerY - 5, panel.right() - 12, footerY - 4, 0xFFB7C4B2);
        super.render(g, mouseX, mouseY, partialTick);

        if (new UiRect(panel.x() + 12, panel.y() + 29, panel.w() - 24, overviewBottom - panel.y() - 29).contains(mouseX, mouseY)) {
            Component networkAmount = text("network_label").copy().append(": ")
                    .append(state.networkMb() < 0L ? "?" : format(state.networkMb()));
            Component bufferedAmount = text("buffer_label").copy().append(": ").append(format(state.bufferedMb()));
            g.renderTooltip(font, List.of(status, networkAmount, bufferedAmount, text("level", format(state.playerLevel())))
                    .stream().map(Component::getVisualOrderText).toList(), mouseX, mouseY);
        }
    }

    private void metric(GuiGraphics g, String label, String value, int x, int y, int maxWidth, int color) {
        drawTrimmed(g, text(label), x, y, maxWidth, MUTED);
        // 保留 long 数量的所有位数，缩放只影响绘制，不把数值转成浮点数。
        float scale = Math.min(1.0F, (float) maxWidth / Math.max(1, font.width(value)));
        g.pose().pushPose();
        g.pose().translate(x, y + 14 + font.lineHeight * (1.0F - scale) / 2.0F, 0);
        g.pose().scale(scale, scale, 1.0F);
        g.drawString(font, value, 0, 0, color, false);
        g.pose().popPose();
    }

    private static UiRect fieldRect(EditBox field) {
        return new UiRect(field.getX() - 7, field.getY() - 7, field.getWidth() + 14, 22);
    }

    private void fieldFrame(GuiGraphics g, EditBox field, boolean valid) {
        int edge = !valid ? ERROR : field.isFocused() ? GREEN : 0x9DAC97;
        UiDraw.box(g, fieldRect(field), 0xFFF5F7F0, 0xFF000000 | edge);
    }

    private void drawTrimmed(GuiGraphics g, Component text, int x, int y, int maxWidth, int color) {
        g.drawString(font, UiDraw.ellipsize(font, text.getString(), maxWidth), x, y, color, false);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // 无边框输入框的外壳也可点击，不要求精确点到文字区域。
        if (button == 0) {
            for (EditBox field : List.of(targetField, manualField)) {
                if (fieldRect(field).contains(mouseX, mouseY)) {
                    setFocused(field);
                    return field.mouseClicked(Math.max(field.getX(), Math.min(mouseX, field.getX() + field.getWidth() - 1)),
                            field.getY() + 2, button);
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            saveIfDirty();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override public void onClose() { saveIfDirty(); super.onClose(); }
    @Override public void removed() { saveIfDirty(); super.removed(); }
    @Override public boolean isPauseScreen() { return false; }

    private void saveIfDirty() { if (dirty && valid()) send(Action.SAVE); }

    private static int parse(String value, int minimum) {
        try {
            int n = Integer.parseInt(value);
            return n >= minimum && n <= ExperiencePoints.MAX_LEVEL ? n : -1;
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    private static Component text(String key, Object... arguments) {
        return Component.translatable("experience.rs_integration." + key, arguments);
    }

    private static Component modeName(Mode mode) { return text("mode." + mode.name().toLowerCase(Locale.ROOT)); }

    static String format(long amount) { return NumberFormat.getIntegerInstance(Locale.ROOT).format(amount); }

    private enum Icon { NONE, MINUS, PLUS, CLOSE, STOP, DEPOSIT, WITHDRAW }

    private final class WandButton extends Button {
        private final int accent;
        private final Icon icon;
        private boolean selected;

        private WandButton(int x, int y, int width, int height, Component label, OnPress press, int accent, Icon icon) {
            super(x, y, width, height, label, press, DEFAULT_NARRATION);
            this.accent = accent;
            this.icon = icon;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY(), w = getWidth(), h = getHeight();
            boolean header = icon == Icon.CLOSE || icon == Icon.STOP;
            boolean hovered = active && isHoveredOrFocused();
            int ink = !active ? 0x8C978A : selected ? 0xF1F8E8 : header ? 0xDCE8D3 : accent;
            if (!header) {
                int edge = selected || hovered ? accent : 0xA9B8A1;
                int fill = !active ? 0xD2DACE : selected ? accent : hovered ? 0xFCFFF6 : 0xEEF2E8;
                UiDraw.box(g, new UiRect(x, y, w, h), 0xFF000000 | fill, 0xFF000000 | edge);
                if (selected) g.fill(x + 3, y + h - 3, x + w - 3, y + h - 2, 0xFFB9DB85);
                else if (active) g.fill(x + 1, y + 1, x + w - 1, y + 2, 0xFFFAFCF5);
            } else if (hovered) {
                g.fill(x, y, x + w, y + h, 0xFF526449);
            }
            boolean onlyIcon = icon != Icon.NONE && icon != Icon.DEPOSIT && icon != Icon.WITHDRAW;
            if (onlyIcon) {
                drawIcon(g, x + w / 2 - 4, y + h / 2 - 4, ink);
            } else {
                int iconW = icon == Icon.NONE ? 0 : 13;
                int maxLabelW = w - 12 - iconW;
                int contentX = x + (w - Math.min(font.width(getMessage()), maxLabelW) - iconW) / 2;
                if (iconW > 0) drawIcon(g, contentX, y + h / 2 - 4, ink);
                drawTrimmed(g, getMessage(), contentX + iconW, y + (h - 8) / 2, maxLabelW, ink);
            }
            if (isFocused()) g.fill(x + 2, y + h - 2, x + w - 2, y + h - 1, 0xFF000000 | ink);
        }

        private void drawIcon(GuiGraphics g, int x, int y, int color) {
            int ink = 0xFF000000 | color;
            switch (icon) {
                case MINUS, PLUS -> {
                    g.fill(x, y + 3, x + 9, y + 4, ink);
                    if (icon == Icon.PLUS) g.fill(x + 4, y - 1, x + 5, y + 8, ink);
                }
                case CLOSE -> {
                    for (int i = 0; i < 7; i++) {
                        g.fill(x + i, y + i, x + i + 1, y + i + 1, ink);
                        g.fill(x + 6 - i, y + i, x + 7 - i, y + i + 1, ink);
                    }
                }
                case STOP -> g.fill(x + 1, y + 1, x + 8, y + 8, ink);
                case DEPOSIT, WITHDRAW -> {
                    boolean down = icon == Icon.DEPOSIT;
                    g.fill(x + 4, y + 1, x + 5, y + 7, ink);
                    for (int i = 0; i < 3; i++) {
                        int row = y + (down ? 4 + i : 3 - i);
                        g.fill(x + 2 + i, row, x + 7 - i, row + 1, ink);
                    }
                    g.fill(x + 1, y + (down ? 8 : -1), x + 8, y + (down ? 9 : 0), ink);
                }
                default -> { }
            }
        }
    }
}
