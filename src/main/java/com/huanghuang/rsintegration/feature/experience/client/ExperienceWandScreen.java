package com.huanghuang.rsintegration.feature.experience.client;

import com.huanghuang.rsintegration.crafting.ui.ClassicCheckbox;
import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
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
import com.huanghuang.rsintegration.client.ui.ResonanceCanvas;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.feature.experience.ExperienceFluids;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** 静态液态经验主题；沿用原版控件的输入、焦点与键盘操作。 */
public final class ExperienceWandScreen extends Screen {
    private static final int PANEL_WIDTH = 502, PANEL_HEIGHT = 268;
    private final ResonanceCanvas view = new ResonanceCanvas();
    // Header uses the same first frame as the HTML mockup, without ticking a 3D item renderer.
    private static final ResourceLocation WAND = ResourceLocation.fromNamespaceAndPath(
            "rs_integration", "textures/item/resonant_experience_wand.png");
    private String xp = "";
    private float progress;
    private int autoX, transferX;
    private String network, buffer, level, equivalent;
    private Component status;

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
        refreshValues();
        mode = state.settings().mode();
        mending = state.settings().mending();
        targetDraft = Integer.toString(state.settings().targetLevel());
        manualDraft = Integer.toString(state.settings().manualLevels());
    }

    public void accept(StatePacket packet) {
        if (state.id().equals(packet.id()) && state.hand() == packet.hand()) {
            state = packet;
            refreshValues();
            if (!dirty) mode = packet.settings().mode();
            updateButtons();
        }
    }

    @Override
    protected void init() {
        view.resize(width, height, PANEL_WIDTH, PANEL_HEIGHT);
        panel = UiRect.centered(view.width(), view.height(), PANEL_WIDTH, PANEL_HEIGHT);
        overviewBottom = panel.y() + 92;
        autoX = panel.x() + 22;
        transferX = panel.x() + 268;
        int modeY = panel.y() + 130;
        targetY = modeY + 32;
        manualY = modeY;
        footerY = panel.bottom() - 28;
        modeButtons.clear();
        actionButtons.clear();

        Mode[] modes = Mode.values();
        int modeW = 216 / modes.length;
        for (Mode candidate : modes) {
            int i = candidate.ordinal();
            int bx = autoX + i * modeW;
            int bw = modeW - 2;
            WandButton btn = new WandButton(bx, modeY, bw, 22, modeName(candidate), unused -> {
                mode = candidate;
                dirty = true;
                send(Action.SAVE);
                updateButtons();
            }, Color.TEXT, Icon.NONE);
            btn.setTooltip(Tooltip.create(text("mode." + candidate.name().toLowerCase(Locale.ROOT) + ".tip")));
            modeButtons.add(addRenderableWidget(btn));
        }

        targetField = numberField(autoX + 93, targetY, 95, targetDraft, "target_label",
                text("range", format(ExperiencePoints.MAX_LEVEL)), v -> targetDraft = v);
        manualField = numberField(transferX + 93, manualY, 95, manualDraft, "manual_label",
                text("manual_range", format(ExperiencePoints.MAX_LEVEL)), v -> manualDraft = v);
        addSteppers(autoX, targetY, true);
        addSteppers(transferX, manualY, false);

        action("deposit", Action.STORE_LEVELS, transferX, manualY + 32, 104, Color.READY, Icon.DEPOSIT);
        action("withdraw", Action.TAKE_LEVELS, transferX + 110, manualY + 32, 104, Color.ACCENT, Icon.WITHDRAW);
        action("store_all", Action.STORE_ALL, transferX, manualY + 62, 104, Color.READY, Icon.DEPOSIT);
        action("take_all", Action.TAKE_ALL, transferX + 110, manualY + 62, 104, Color.ACCENT, Icon.WITHDRAW);

        Checkbox checkbox = new Checkbox(autoX, targetY + 31, 214, 20, text("mending"), mending) {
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
                int rail = x + getWidth() - 24;
                if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
                    ClassicCheckbox.draw(g, rail + 12, y + 6, selected(), active, WidgetHighlight.visible(this));
                } else {
                    PlanSurface.button(g, rail, y, 24, 12, selected() ? Color.READY.value() : Color.BORDER.value(),
                            WidgetHighlight.visible(this) ? Color.ACCENT.value() : 0);
                    int thumb = rail + (selected() ? 14 : 2);
                    PlanSurface.button(g, thumb, y + 2, 8, 8, selected() ? Color.PANEL.value() : Color.TEXT.value(), 0);
                }
                drawTrimmed(g, getMessage(), x, getY() + 6, getWidth() - 31, Color.TEXT.value());
            }
        };
        checkbox.setTooltip(Tooltip.create(text("mending.tip")));
        addRenderableWidget(checkbox);
        addRenderableWidget(new WandButton(panel.right() - 76, footerY, 64, 20,
                Component.translatable("gui.done"), unused -> onClose(), Color.PRIMARY, Icon.NONE));
        stopButton = addRenderableWidget(new WandButton(panel.right() - 54, panel.y() + 5, 18, 18,
                text("stop"), unused -> send(Action.STOP), Color.ERROR, Icon.STOP));
        stopButton.setTooltip(Tooltip.create(text("stop")));
        addRenderableWidget(new WandButton(panel.right() - 30, panel.y() + 5, 18, 18,
                Component.translatable("gui.done"), unused -> onClose(), Color.TEXT, Icon.CLOSE))
                .setTooltip(Tooltip.create(Component.translatable("gui.done")));
        setInitialFocus(targetField);
        updateButtons();
    }

    private EditBox numberField(int x, int y, int fieldWidth, String value, String label,
                                Component tip, Consumer<String> onChange) {
        EditBox field = new EditBox(font, x + 7, y + 7, fieldWidth - 14, 10, text(label));
        field.setBordered(false);
        field.setMaxLength(9);
        field.setFilter(s -> s.isEmpty() || s.chars().allMatch(c -> c >= '0' && c <= '9'));
        field.setValue(value);
        field.setTooltip(Tooltip.create(tip));
        field.setResponder(v -> { onChange.accept(v); dirty = true; updateButtons(); });
        return addRenderableWidget(field);
    }

    private void action(String label, Action action, int x, int y, int buttonWidth, Color accent, Icon icon) {
        var btn = new WandButton(x, y, buttonWidth, 22, text(label), unused -> send(action), accent, icon);
        String tipKey = switch (action) {
            case STORE_LEVELS -> "store_levels";
            case TAKE_LEVELS -> "take_levels";
            default -> label;
        };
        btn.setTooltip(Tooltip.create(text(tipKey)));
        actionButtons.add(addRenderableWidget(btn));
    }

    private void addSteppers(int x, int y, boolean target) {
        addRenderableWidget(new WandButton(x + 67, y, 22, 22, text("decrease"),
                unused -> step(target, -1), Color.TEXT, Icon.MINUS)).setTooltip(Tooltip.create(text("decrease")));
        addRenderableWidget(new WandButton(x + 192, y, 22, 22, text("increase"),
                unused -> step(target, 1), Color.TEXT, Icon.PLUS)).setTooltip(Tooltip.create(text("increase")));
    }

    private void step(boolean target, int direction) {
        int min = target ? 0 : 1;
        int current = parse(target ? targetDraft : manualDraft, min);
        if (current < 0) current = target ? state.settings().targetLevel() : state.settings().manualLevels();
        int amount = hasControlDown() ? 1000 : hasShiftDown() ? 10 : 1;
        (target ? targetField : manualField).setValue(Integer.toString(Math.max(min, Math.min(ExperiencePoints.MAX_LEVEL, current + direction * amount))));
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

    private void refreshValues() {
        network = state.networkMb() < 0 ? "--" : format(state.networkMb());
        buffer = format(state.bufferedMb());
        level = format(state.playerLevel());
        var player = net.minecraft.client.Minecraft.getInstance().player;
        progress = player == null ? 0 : Math.max(0, Math.min(1, player.experienceProgress));
        long required = ExperiencePoints.toNextLevel(state.playerLevel());
        xp = (long) (progress * (double) required) + " / " + required + " XP";
        equivalent = state.networkMb() < 0 ? "" : "≈ " + format(state.networkMb() / ExperienceFluids.MILLIBUCKETS_PER_EXPERIENCE_POINT) + " XP";
        status = state.uncertainMb() > 0L ? text("uncertain", format(state.uncertainMb()))
                : !state.effective() ? text("other_wand")
                : state.busy() ? text("busy")
                : text(state.connected() ? "connected" : "disconnected");
    }

    @Override
    public void render(GuiGraphics source, int mouseX, int mouseY, float partialTick) {
        renderBackground(source);
        var canvas = view.graphics(source);
        canvas.draw(source, g -> drawWand(g, canvas.hover(mouseX, true), canvas.hover(mouseY, false), partialTick));
    }

    private void drawWand(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        int x = panel.x(), y = panel.y();
        PlanSurface.frame(g, x, y, panel.w(), panel.h(), Color.PANEL.value(), Color.NODE_BORDER.value());
        int rim = PlanSurface.frameInset();
        g.fill(x + rim, y + 29, panel.right() - rim, footerY - 7, Color.BACKGROUND.value());
        PlanSurface.strong(g, font, title.getString(), x + 33, y + 10, Color.TEXT.value());
        int statusColor = state.uncertainMb() > 0L ? Color.ERROR.value()
                : !state.effective() || !state.connected() ? Color.WARNING.value() : state.busy() ? Color.ACCENT.value() : Color.READY.value();
        int statusX = panel.right() - 64 - Math.min(font.width(status), 255);
        PlanControlIcon.DISC.paint(g, statusX - 7, y + 14, 5, statusColor);
        drawTrimmed(g, status, statusX, y + 10, 255, statusColor);

        int row = y + 39;
        PlanSurface.card(g, x + 10, row, 154, 53,
                CraftingUiTheme.blend(Color.PANEL.value(), Color.READY.value(), 10),
                CraftingUiTheme.blend(Color.BORDER.value(), Color.READY.value(), 28), false);
        PlanSurface.card(g, x + 174, row, 154, 53, Color.SELECTED.value(), Color.ACTIVE_BORDER.value(), false);
        PlanSurface.card(g, x + 338, row, 154, 53, Color.SURFACE.value(), Color.BORDER.value(), false);
        metric(g, "current_label", level, x + 22, row + 8, 130, Color.READY.value());
        metric(g, "network_label", network, x + 186, row + 8, 130, Color.ACCENT.value());
        metric(g, "buffer_label", buffer, x + 350, row + 8, 130, Color.TEXT.value());
        if (font.width(xp) + font.width(level) * 1.32F + 8 < 130) {
            g.drawString(font, xp, x + 152 - font.width(xp), row + 24, Color.MUTED.value(), false);
        }
        g.fill(x + 22, row + 41, x + 152, row + 44, Color.BORDER.value());
        g.fill(x + 22, row + 41, x + 22 + Math.round(130 * progress), row + 44, Color.READY.value());
        g.drawString(font, equivalent, x + 186, row + 37, Color.MUTED.value(), false);
        drawTrimmed(g, modeName(mode), x + 350, row + 37, 130, mode == Mode.OFF ? Color.MUTED.value() : Color.READY.value());

        int body = y + 102;
        PlanSurface.card(g, x + 10, body, 236, 121, Color.PANEL.value(), Color.BORDER.value(), false);
        PlanSurface.card(g, x + 256, body, 236, 121, Color.PANEL.value(), Color.BORDER.value(), false);
        PlanSurface.strong(g, font, text("auto_title").getString(), autoX, body + 10, Color.TEXT.value());
        String transfer = text("transfer_title").getString();
        PlanSurface.strong(g, font, transfer, transferX, body + 10, Color.TEXT.value());
        int hintWidth = 205 - font.width(transfer);
        String hint = UiDraw.ellipsize(font, text("transfer_hint").getString(), hintWidth);
        g.drawString(font, hint, transferX + 214 - font.width(hint), body + 10, Color.MUTED.value(), false);
        drawTrimmed(g, text("target_label"), autoX, targetY + 7, 64, Color.TEXT.value());
        drawTrimmed(g, text("manual_label"), transferX, manualY + 7, 64, Color.TEXT.value());
        fieldFrame(g, targetField, parse(targetDraft, 0) >= 0);
        fieldFrame(g, manualField, parse(manualDraft, 1) >= 0);
        g.drawString(font, "Shift  ±10      Ctrl  ±1000", x + 14, footerY + 6, Color.MUTED.value(), false);
        g.flush();
        g.blit(WAND, x + 10, y + 6, 16, 16, 0, 0, 64, 64, 64, 2048);
        super.render(g, mouseX, mouseY, partialTick);
        if (mouseY >= y && mouseY < overviewBottom && mouseX >= x && mouseX < panel.right() - (mouseY < y + 29 ? 58 : 0)) {
            g.renderTooltip(font, List.of(status, text("network_label").copy().append(": " + network),
                    text("buffer_label").copy().append(": " + buffer), text("level", level))
                    .stream().map(Component::getVisualOrderText).toList(), mouseX, mouseY);
        }
    }

    private void metric(GuiGraphics g, String label, String value, int x, int y, int maxWidth, int color) {
        drawTrimmed(g, text(label), x, y, maxWidth, Color.MUTED.value());
        // 保留 long 数量的所有位数，缩放只影响绘制，不把数值转成浮点数。
        float scale = Math.min(1.32F, (float) maxWidth / Math.max(1, font.width(value)));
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
        field.setTextColor(valid ? Color.TEXT.value() : Color.ERROR.value());
        field.setTextColorUneditable(Color.MUTED.value());
        int edge = !valid ? Color.ERROR.value() : field.isFocused() ? Color.ACCENT.value() : Color.BORDER.value();
        UiRect r = fieldRect(field);
        PlanSurface.button(g, r.x(), r.y(), r.w(), r.h(), Color.BACKGROUND.value(), edge);
    }

    private void drawTrimmed(GuiGraphics g, Component text, int x, int y, int maxWidth, int color) {
        g.drawString(font, UiDraw.ellipsize(font, text.getString(), maxWidth), x, y, color, false);
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return super.mouseDragged(view.x(x), view.y(y), button, dx / view.scale(), dy / view.scale());
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        return super.mouseReleased(view.x(x), view.y(y), button);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        mouseX = view.x(mouseX);
        mouseY = view.y(mouseY);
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
        private final Color accent;
        private final Icon icon;
        private boolean selected;

        private WandButton(int x, int y, int width, int height, Component label, OnPress press, Color accent, Icon icon) {
            super(x, y, width, height, label, press, DEFAULT_NARRATION);
            this.accent = accent;
            this.icon = icon;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY(), w = getWidth(), h = getHeight();
            boolean header = icon == Icon.CLOSE || icon == Icon.STOP;
            boolean hovered = active && WidgetHighlight.visible(this);
            boolean done = accent == Color.PRIMARY;
            int ink = !active ? Color.DISABLED.value() : done ? PlanUiConfig.primaryText()
                    : selected ? Color.ACCENT.value() : accent.value();
            if (!header || hovered) {
                int edge = hovered ? Color.TEXT.value() : done ? Color.PRIMARY_BORDER.value()
                        : selected ? Color.ACCENT.value() : Color.BORDER.value();
                int fill = !active ? Color.PANEL.value() : done ? Color.PRIMARY.value()
                        : selected ? Color.SELECTED.value() : hovered ? Color.HOVER.value() : Color.BUTTON.value();
                PlanSurface.button(g, x, y, w, h, fill, edge);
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
            if (isFocused()) g.fill(x + 2, y + h - 2, x + w - 2, y + h - 1, ink);
        }

        private void drawIcon(GuiGraphics g, int x, int y, int color) {
            int ink = color;
            switch (icon) {
                case MINUS -> PlanControlIcon.MINUS.paint(g, x + 4, y + 4, 9, ink);
                case PLUS -> PlanControlIcon.PLUS.paint(g, x + 4, y + 4, 9, ink);
                case CLOSE -> PlanControlIcon.CLOSE.paint(g, x + 4, y + 4, 10, ink);
                case STOP -> PlanControlIcon.STOP.paint(g, x + 4, y + 4, 10, ink);
                case DEPOSIT -> PlanControlIcon.DOWNLOAD.paint(g, x + 4, y + 4, 11, ink);
                case WITHDRAW -> {
                    g.pose().pushPose();
                    g.pose().translate(x + 4, y + 4, 0);
                    g.pose().scale(-1, -1, 1);
                    PlanControlIcon.DOWNLOAD.paint(g, 0, 0, 11, ink);
                    g.pose().popPose();
                }
                default -> { }
            }
        }
    }
}
