package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.DollLaughAnimation;
import com.huanghuang.rsintegration.feature.doll.DollTitle;
import com.huanghuang.rsintegration.feature.doll.DollTitles.Select;
import com.huanghuang.rsintegration.feature.doll.DollTitles.State;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.mojang.math.Axis;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.EnumMap;
import java.util.function.Supplier;

import static com.huanghuang.rsintegration.feature.doll.DollTitle.KEY;

/** A GUI layer, not a new server menu. Only an unlocked title click sends a selection. */
final class DollTitleScreen extends Screen {
    private static final ResourceLocation BANNER = ResourceLocation.fromNamespaceAndPath(
            RsiCore.MOD_ID, "textures/gui/doll_title.png");
    private static final int W = 556, H = 308;
    private static final DollDisplayStyle[] STYLES = DollDisplayStyle.values();
    private final Supplier<State> currentState;
    private final EnumMap<DollTitle, Component> chats = new EnumMap<>(DollTitle.class);
    private final Component[] instructions = {
            text("rotate"), Component.translatable(KEY + "rename", "Dinnerbone / Grumm"),
            Component.translatable(KEY + "rename", "Mini"), Component.translatable(KEY + "rename", "Big / Giant")
    };
    private final Button[] rows = new Button[5];
    private State cached;
    private Component progress, current, unlocked, hint;
    private final Component heading = text("list"), gallery = text("styles"), chat = text("chat"),
            trying = text("try"), waiting = text("waiting"), locked = text("locked"),
            wear = text("wearing"), equip = text("choose"), selected = text("selected");
    private int left, top, vw, vh, style;
    private float scale, yaw = 26;
    private boolean dragging;
    private PlanGraphics canvas;

    DollTitleScreen(Supplier<State> currentState) {
        super(text("screen"));
        this.currentState = currentState;
    }

    private static Component text(String key) {
        return Component.translatable(KEY + key);
    }

    @Override
    protected void init() {
        double gui = minecraft.getWindow().getGuiScale();
        scale = PlanGraphics.scaleFor(width, height, gui);
        scale = Math.min(scale, Math.min(width / (W + 10f), height / (H + 10f)));
        vw = (int) (width / scale);
        vh = (int) (height / scale);
        left = (vw - W) / 2;
        top = (vh - H) / 2;
        cached = null;
        chats.clear();
        dragging = false;
        button(W - 25, 4, 20, Component.literal("×"), text("close"), this::onClose, -1);
        for (int i = 0; i < rows.length; i++) {
            rows[i] = addRenderableWidget(new Option(8, 106 + i * 34, 331, DollTitle.TIERS.get(i), i));
        }
        for (int i = 0; i < STYLES.length; i++) {
            int id = i;
            button(346 + i * 51, 238, 48, text(STYLES[i].getSerializedName()), null, () -> style = id, id);
        }
        button(523, 111, 19, Component.literal("↺"), text("reset"), () -> yaw = 26, -1);
        addRenderableWidget(new Option(8, H - 24, 77, DollTitle.AUTO, -1));
        addRenderableWidget(new Option(90, H - 24, 77, DollTitle.HIDDEN, -1));
        button(W - 80, H - 24, 72, CommonComponents.GUI_DONE, null, this::onClose, -2);
    }

    private void button(int x, int y, int w, Component label, Component tip, Runnable action, int id) {
        Button b = new Button(left + x, top + y, w, 19, label, ignored -> action.run(), narration -> narration.get()) {
            @Override
            protected void renderWidget(GuiGraphics g, int mx, int my, float partial) {
                boolean primary = id == -2, chosen = id >= 0 && style == id;
                boolean hot = WidgetHighlight.visible(this);
                int fill = primary ? Color.PRIMARY.value()
                        : chosen ? Color.SELECTED.value() : hot ? Color.HOVER.value() : Color.BUTTON.value();
                if (id < 0 && !chosen && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
                    PlanSurface.nativeButton(g, getX(), getY(), width, height, hot, active);
                    g.drawString(font, label, getX() + (width - font.width(label)) / 2, getY() + 5,
                            active ? 0xFFFFFFFF : 0xFFA0A0A0, true);
                    return;
                }
                PlanSurface.button(g, getX(), getY(), width, height, fill,
                        hot ? Color.TEXT.value() : primary || chosen ? Color.ACCENT.value() : Color.BORDER.value());
                boolean found = id >= 0 && cached != null && (cached.styles() & (1 << id)) != 0;
                if (id >= 0) {
                    int cx = getX() + 6, cy = getY() + 9;
                    PlanSurface.button(g, cx - 2, cy - 2, 5, 5, found ? Color.READY.value() : Color.SURFACE.value(), found ? Color.READY.value() : Color.MUTED.value());
                }
                int tx = getX() + (width - font.width(label)) / 2 + (id >= 0 ? 3 : 0);
                g.drawString(font, label, tx, getY() + 5, primary ? PlanUiConfig.primaryText() : Color.TEXT.value(), false);
            }
        };
        if (tip != null) b.setTooltip(Tooltip.create(tip));
        addRenderableWidget(b);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        if (canvas == null || !canvas.matches(g, scale, vw, vh)) canvas = new PlanGraphics(g, scale, vw, vh);
        int mx = canvas.hover(mouseX, true), my = canvas.hover(mouseY, false);
        State state = currentState.get();
        if (state != cached) {
            cached = state;
            if (state != null) {
                progress = Component.translatable(KEY + "progress", Integer.bitCount(state.styles()));
                unlocked = Component.literal(Integer.bitCount(state.unlocked()) + " / 5");
                current = state.choice() == DollTitle.AUTO ? DollTitle.AUTO.label() :
                        state.choice() == DollTitle.HIDDEN ? DollTitle.HIDDEN.label() : selected;
                hint = state.choice() == DollTitle.AUTO || state.choice() == DollTitle.HIDDEN
                        ? Component.translatable(state.choice().key() + ".tip")
                        : Component.translatable(KEY + "current", state.shown().label());
            }
        }
        canvas.draw(g, ui -> renderContent(ui, mx, my, partial));
    }

    private void renderContent(GuiGraphics g, int mx, int my, float partial) {
        g.fill(0, 0, vw + 1, vh + 1, Color.SHADOW.value());
        int x = left, y = top;
        PlanSurface.frame(g, x, y, W, H, Color.FRAME.value(), Color.NODE_BORDER.value());
        PlanSurface.strong(g, font, title.getString(), x + 10, y + 10, Color.TEXT.value());
        int rim = PlanSurface.frameInset();
        PlanSurface.line(g, x + rim, y + 27, x + W - rim, y + 27, Color.BORDER.value());
        PlanSurface.card(g, x + 8, y + 34, W - 16, 50, Color.PANEL.value(), Color.BORDER.value(), false);
        g.flush();
        // Extend the dark sky behind chat while preserving the pixel aspect of the landscape and doll.
        int panorama = 216 * 48 / 40;
        int sky = W - 18 - panorama;
        g.blit(BANNER, x + 9, y + 35, sky, 48, 0, 0, 72, 40, 288, 40);
        g.blit(BANNER, x + 9 + sky, y + 35, panorama, 48, 72, 0, 216, 40, 288, 40);
        g.drawString(font, chat, x + 18, y + 42, 0xFFF3F5FF, false);
        if (cached == null) {
            g.drawString(font, waiting, x + 18, y + 62, 0xFFCFD6EE, false);
        } else {
            DollTitle shown = cached.shown(), displayed = shown;
            for (int i = 0; i < rows.length; i++) {
                if (rows[i].isMouseOver(mx, my) || (rows[i].isFocused() && minecraft.getLastInputType().isKeyboard())) {
                    displayed = DollTitle.TIERS.get(i);
                    break;
                }
            }
            g.drawString(font, displayed == shown ? current : trying, x + 88, y + 42, 0xFFCFD6EE, false);
            Component name = chats.computeIfAbsent(displayed, tier -> {
                if (minecraft.player == null) return tier.label();
                String user = minecraft.player.getScoreboardName();
                return tier.chatName(tier.prefix(Component.literal(user), user));
            });
            g.pose().pushPose();
            g.pose().translate(x + 18, y + 60, 0);
            float ratio = Math.min(1.45f, 375f / Math.max(1, font.width(name)));
            g.pose().scale(ratio, ratio, 1);
            g.drawString(font, name, 0, 0, 0xFFFFFFFF, true);
            g.pose().popPose();
            right(g, unlocked, x + 339, y + 91, Color.MUTED.value());
            right(g, progress, x + W - 8, y + 91, Color.MUTED.value());
            right(g, hint, x + W - 88, y + H - 19, Color.MUTED.value());
        }
        g.drawString(font, heading, x + 8, y + 91, Color.TEXT.value(), false);
        g.drawString(font, gallery, x + 346, y + 91, Color.TEXT.value(), false);
        PlanSurface.card(g, x + 346, y + 106, 202, 128, Color.BACKGROUND.value(), Color.BORDER.value(), false);
        Component tip = instructions[style];
        g.drawString(font, tip, x + 447 - font.width(tip) / 2, y + 264, Color.MUTED.value(), false);
        PlanSurface.line(g, x + rim, y + H - 29, x + W - rim, y + H - 29, Color.BORDER.value());
        super.render(g, mx, my, partial);
        renderDoll(g);
    }

    private void right(GuiGraphics g, Component c, int end, int y, int color) {
        g.drawString(font, c, end - font.width(c), y, color, false);
    }

    // Title glyphs have their own fixed artwork, independent of the GUI palette.
    private static boolean lightSurface() {
        int color = Color.SURFACE.value();
        return ((color >> 16 & 255) * 3 + (color >> 8 & 255) * 6 + (color & 255)) > 1400;
    }

    private void renderDoll(GuiGraphics g) {
        var pose = g.pose();
        var variant = STYLES[style];
        float size = Math.min(98, 81 * variant.scale());
        pose.pushPose();
        try {
            pose.translate(left + 447, top + 169 + size * .43f, 110);
            float factor = size / variant.scale();
            pose.scale(factor, -factor, -factor);
            pose.mulPose(Axis.XP.rotationDegrees(-10));
            pose.mulPose(Axis.YP.rotationDegrees(yaw));
            pose.translate(-.5, 0, -.59);
            DollBlockEntityRenderer.renderDoll(pose, g.bufferSource(), LightTexture.FULL_BRIGHT,
                    OverlayTexture.NO_OVERLAY, variant, DollLaughAnimation.Pose.IDLE, -1, 0,
                    DollBlockEntityRenderer.HUANG_SKIN);
        } finally {
            pose.popPose();
        }
    }

    private double map(double pos, boolean horizontal) {
        var win = minecraft.getWindow();
        return PlanGraphics.mapMouse(pos, horizontal ? win.getWidth() : win.getHeight(),
                horizontal ? width : height, win.getGuiScale(), scale);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        double mx = map(x, true), my = map(y, false);
        if (super.mouseClicked(mx, my, button)) return true;
        dragging = button == 0 && mx >= left + 346 && mx < left + 548 && my >= top + 106 && my < top + 234;
        return dragging;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (dragging && button == 0) {
            yaw = (float) ((yaw + dx * 1.8 / scale) % 360);
            return true;
        }
        return super.mouseDragged(map(x, true), map(y, false), button, dx / scale, dy / scale);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        dragging = false;
        return super.mouseReleased(map(x, true), map(y, false), button);
    }

    private final class Option extends Button {
        private final DollTitle choice;
        private final int index;
        private final String number, description;

        Option(int x, int y, int w, DollTitle tier, int index) {
            super(left + x, top + y, w, index < 0 ? 19 : 31, tier.label(), button -> {}, DEFAULT_NARRATION);
            this.choice = tier;
            this.index = index;
            number = "T" + (index + 1);
            var tip = Component.translatable(choice.key() + ".tip");
            description = index < 0 ? "" : UiDraw.ellipsize(font, tip.getString(), w - 110);
            setTooltip(Tooltip.create(tip));
        }

        @Override
        public void onPress() {
            State state = currentState.get();
            if (state == null) return;
            if (!choice.available(state.unlocked())) {
                if (choice == DollTitle.COLLECTOR || choice == DollTitle.LEADER) {
                    for (int i = 0; i < STYLES.length; i++) {
                        if ((state.styles() & (1 << i)) == 0) { style = i; break; }
                    }
                }
            } else if (choice != state.choice()) {
                PacketRegistrar.sendToServer(new Select(choice));
            }
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partial) {
            active = cached != null;
            boolean chosen = active && cached.choice() == choice;
            boolean shown = active && index >= 0 && cached.shown() == choice;
            int x = getX(), y = getY();
            boolean hot = WidgetHighlight.visible(this);
            int fill = chosen || shown ? Color.SELECTED.value() : hot ? Color.HOVER.value() : Color.SURFACE.value();
            int border = chosen || hot ? Color.ACCENT.value() : shown ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
            PlanSurface.button(g, x, y, width, height, fill, border);
            if (index < 0) {
                g.drawString(font, getMessage(), x + (width - font.width(getMessage())) / 2,
                        y + 5, chosen ? Color.ACCENT.value() : Color.TEXT.value(), false);
                return;
            }
            int rgb = lightSurface() ? CraftingUiTheme.blend(Color.TEXT.value(), 0xff000000 | choice.accent, 25)
                    : 0xff000000 | choice.accent;
            PlanSurface.button(g, x + 5, y + 5, 23, 21, CraftingUiTheme.blend(fill, rgb, 14), 0);
            PlanSurface.strong(g, font, number, x + 11, y + 11, rgb);
            g.drawString(font, getMessage(), x + 34, y + 5, Color.TEXT.value(), false);
            g.drawString(font, description, x + 34, y + 18, Color.MUTED.value(), false);
            if (!active) return;
            Component action = !choice.available(cached.unlocked())
                    ? choice == DollTitle.COLLECTOR ? progress : locked
                    : chosen ? selected : shown ? wear : equip;
            right(g, action, x + width - 8, y + 11, shown ? Color.READY.value() : Color.MUTED.value());
        }
    }
}
