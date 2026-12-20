package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

/** Paint the visible slice of the standalone monitor only. The panel owns all selection and scrolling. */
final class MonitorStepCards {
    private MonitorStepCards() {}

    static Component text(String key) { return Component.translatable("rsi.monitor.center." + key); }

    static final class ReasonButton extends Button {
        private MonitorDiagnostics.Group group;
        private boolean selected;
        private String count;

        ReasonButton(int x, int y, int width, OnPress press) {
            super(x, y, width, 18, Component.empty(), press, DEFAULT_NARRATION);
            visible = false;
        }

        void setGroup(MonitorDiagnostics.Group value, boolean focused) {
            if (group == value && selected == focused) return;
            group = value;
            selected = focused;
            if (value == null) return;
            count = Integer.toString(group.keys().size());
            setMessage(group.kind() == MonitorDiagnostics.Kind.DEPENDENCIES
                    || group.reason() == Reason.NONE ? MonitorDiagnostics.category(group.kind())
                    : Component.translatable(group.reason().translationKey()));
        }

        @Override protected void renderWidget(GuiGraphics g, int mx, int my, float tick) {
            if (group == null) return;
            var font = Minecraft.getInstance().font;
            int x = getX(), y = getY();
            int accent = switch (group.kind()) {
                case ATTENTION -> Color.ERROR.value();
                case QUEUED -> Color.WARNING.value();
                default -> Color.ACCENT.value();
            };
            PlanSurface.button(g, x, y, width, height,
                    selected ? PlanUiDraw.blend(Color.PANEL.value(), accent, .14f) : Color.BUTTON.value(),
                    selected || WidgetHighlight.visible(this) ? accent : Color.BORDER.value());
            var symbol = switch (group.kind()) {
                case ATTENTION -> PlanControlIcon.ALERT;
                case QUEUED -> PlanControlIcon.CLOCK;
                default -> PlanControlIcon.TREE;
            };
            symbol.paint(g, x + 10, y + 9, 9, accent);
            (selected ? PlanControlIcon.CLOSE : PlanControlIcon.FILTER).paint(g, x + width - 9, y + 9, 8, accent);
            int badge = font.width(count) + 6;
            int right = x + width - 17 - badge;
            PlanSurface.button(g, right, y + 3, badge, 12, PlanUiDraw.withAlpha(accent, 0x1d), 0);
            g.drawString(font, count, right + 3, y + 5, accent, false);
            g.drawString(font, fit(font, getMessage().getString(), right - x - 20), x + 17, y + 5, accent, false);
        }
    }

    private static String fit(Font font, String text, int width) {
        return PlanWorkspaceChrome.fitText(font, text, width);
    }

    private static void plate(GuiGraphics g, int x, int y, int w, int h, boolean hover) {
        PlanSurface.button(g, x, y, w, h, hover ? Color.HOVER.value() : Color.SURFACE.value(),
                hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value());
    }

    private static void progress(GuiGraphics g, int x, int y, int w, double fraction) {
        PlanSurface.button(g, x, y, w, 2, Color.BACKGROUND.value(), 0);
        int pixels = Math.min(w, (int) Math.round(w * fraction));
        if (pixels > 0) PlanSurface.button(g, x, y, pixels, 2, Color.ACCENT.value(), 0);
    }

    static void step(GuiGraphics g, Font font, MonitorStepEntry entry, NodeProgress node,
                     int x, int y, int w, int h, boolean hovered) {
        plate(g, x, y, w, h, hovered);
        int muted = Color.MUTED.value();
        int left = x + 6;
        int right = x + w - 6;
        int titleY = y + 7;
        int index = entry.elementIndex() + 1;
        String number = index < 10 ? "0" + index : Integer.toString(index);
        if (w >= 136 && font.width(number) <= 16) {
            g.drawString(font, number, left, titleY, muted, false);
            left += font.width(number) + 4;
        }
        if (!entry.item().isEmpty()) {
            FluidTokenRenderer.render(g, entry.item(), left, titleY - 3, 14);
            left += 17;
        }
        PlanControlIcon.CHEVRON_RIGHT.paint(g, right - 2, titleY + 4, 8, muted);
        String counts = node.completedOperations() + " / " + node.totalOperations();
        counts = fit(font, counts, Math.max(32, (right - left) / 2));
        int cx = right - 9 - font.width(counts);
        g.drawString(font, counts, cx, titleY, muted, false);
        PlanSurface.strong(g, font, fit(font, entry.title().getString(), cx - left - 4),
                left, titleY, Color.TEXT.value());

        int accent = switch (entry.priority()) {
            case 0 -> Color.ERROR.value();
            case 1 -> Color.ACCENT.value();
            case 2 -> Color.WARNING.value();
            default -> entry.active() ? muted : Color.READY.value();
        };
        String state = entry.state().getString();
        if (entry.priority() == 3 && !node.waitingInputs().isEmpty()) state = text("wait_step").getString();
        if (node.machineProgress().known() && entry.priority() == 1 && !node.draining()) state = text("processing").getString();
        int sy = y + (h >= 38 ? 21 : 18);
        left = x + (w >= 150 ? 18 : 6);
        state = fit(font, state, (right - left) / 2);
        g.drawString(font, state, left, sy, accent, false);
        String cycle = node.machineProgress().known() ? " · " + node.machineProgress().percent() + "%" : "";
        Component name = entry.machine();
        if (name.getContents() instanceof TranslatableContents assigned
                && assigned.getArgs().length != 0 && assigned.getArgs()[0] instanceof Component compact
                && (assigned.getKey().equals("rsi.common.detail_pair")
                || assigned.getKey().equals("rsi.monitor.machine_candidate")
                || assigned.getKey().equals("rsi.monitor.machine_unassigned"))) {
            name = compact;
        }
        String machine = fit(font, name.getString(),
                right - left - font.width(state) - font.width(cycle) - 4) + cycle;
        g.drawString(font, machine, right - font.width(machine), sy, muted, false);
        // The tooltip describes this bar as completed operations. Single-cycle timing has its own detail bar.
        if (node.runningOperations() > 0 && entry.completedFraction() >= 0) {
            progress(g, x + 7, y + h - 5, w - 14, entry.completedFraction());
        }
    }

    static void detail(GuiGraphics g, Font font, MonitorDependencyDetails.Row row, NodeProgress node, int index,
                       int x, int y, int w, int h, boolean hovered) {
        boolean link = row.targetNodeId() >= 0;
        plate(g, x, y, w, h, link && hovered);
        var text = row.title().getContents();
        boolean cycle = text instanceof TranslatableContents tr && tr.getKey().equals("rsi.monitor.cycle.progress");
        int left = x + 6;
        int right = x + w - 6;
        if (!row.icon().isEmpty()) {
            FluidTokenRenderer.render(g, row.icon(), left, y + h / 2 - 8);
            left += 20;
        }
        if (link) {
            PlanControlIcon.CHEVRON_RIGHT.paint(g, right - 3, y + h / 2, 8, Color.ACCENT.value());
            right -= 10;
        }
        int room = right - left;
        int base = y + (h - 21) / 2;
        String title = row.title().getString(), detail = row.detail().getString();
        if (node != null && index == 1) {
            title = text("count").getString() + "    " + node.completedOperations() + " / " + node.totalOperations();
            detail = row.title().getString();
            if (node.totalOperations() > 0) progress(g, left, y + h - 5, room,
                    (double) node.completedOperations() / node.totalOperations());
        } else if (node != null && cycle) {
            title = text("cycle").getString() + "    " + node.machineProgress().percent() + "%";
            progress(g, left, y + h - 5, room, node.machineProgress().percent() / 100.0);
        }
        PlanSurface.strong(g, font, fit(font, title, room), left, base, link ? Color.ACCENT.value() : Color.TEXT.value());
        g.drawString(font, fit(font, detail, room), left, base + 12, Color.MUTED.value(), false);
    }
}
