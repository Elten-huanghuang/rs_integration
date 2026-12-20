package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.ItemStack;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome.fitText;

/** Drawing primitives for the standalone monitor. Material counts always come from the server. */
final class MonitorMoonlight {
    private MonitorMoonlight() {}

    static String text(String key) {
        return Language.getInstance().getOrDefault("rsi.monitor.center." + key);
    }

    static void card(GuiGraphics g, int x, int y, int w, int h, boolean active, boolean hover) {
        PlanSurface.button(g, x, y, w, h, (active ? Color.SELECTED : hover ? Color.HOVER : Color.SURFACE).value(),
                (active ? Color.ACCENT : hover ? Color.ACTIVE_BORDER : Color.BORDER).value());
    }

    static void badge(GuiGraphics g, Font f, int right, int y, int n) {
        String count = String.valueOf(n);
        int width = f.width(count) + 6;
        PlanSurface.button(g, right - width, y, width, 12, Color.SELECTED.value(), 0);
        g.drawString(f, count, right - width + 3, y + 2, Color.TEXT.value(), false);
    }

    static void track(GuiGraphics g, int x, int y, int w, int h, float fraction) {
        PlanSurface.button(g, x, y, w, h, PlanUiDraw.blend(Color.BACKGROUND.value(), Color.BORDER.value(), .25f), 0);
        int fill = Math.min(w, Math.round(fraction * w));
        if (fill > 0) PlanSurface.button(g, x, y, fill, h, Color.ACCENT.value(), 0);
    }

    static boolean finished(MonitorTaskView task) {
        var kind = task.diagnosis();
        return kind == MonitorDiagnostics.Kind.CANCELLED || kind == MonitorDiagnostics.Kind.SUCCEEDED
                || kind == MonitorDiagnostics.Kind.ATTENTION && CraftProgressTracker.hasFailure(task.id());
    }

    static Color tone(MonitorTaskView task) {
        if (task.diagnosis() == null) return Color.ACCENT;
        return switch (task.diagnosis()) {
            case ATTENTION -> Color.ERROR;
            case SUCCEEDED -> Color.READY;
            case CANCELLED -> Color.MUTED;
            case RUNNING, STOPPING -> Color.ACCENT;
            default -> Color.WARNING;
        };
    }

    static String status(MonitorTaskView task) {
        var kind = task.diagnosis();
        if (kind == null || kind == MonitorDiagnostics.Kind.RUNNING) return text("running");
        if (kind == MonitorDiagnostics.Kind.ATTENTION && CraftProgressTracker.hasFailure(task.id())) return text("failed");
        if (kind == MonitorDiagnostics.Kind.DEPENDENCIES) return text("waiting");
        if (kind == MonitorDiagnostics.Kind.SUCCEEDED) return Language.getInstance().getOrDefault("rsi.progress.step.state.succeeded");
        if (kind == MonitorDiagnostics.Kind.CANCELLED) return Language.getInstance().getOrDefault("rsi.progress.step.state.cancelled");
        return MonitorDiagnostics.category(kind).getString();
    }

    static String counter(MonitorTaskView task) {
        if (task.progress().getContents() instanceof TranslatableContents c
                && c.getKey().equals("rsi.monitor.task_output") && c.getArgs().length == 2) {
            return c.getArgs()[0] + " / " + c.getArgs()[1];
        }
        return task.progress().getString();
    }

    /** Stable during a snapshot, even when only the viewport's material counts change. */
    record Overview(String title, String network, String quantity, String percent, String time, String idle,
                    String status, Color statusColor, PlanControlIcon statusIcon) {
        static Overview from(MonitorTaskView task, MonitorExecution execution) {
            var snap = execution.snapshot();
            var out = snap.outputProgress();
            String total = out.known() ? CompactQuantityFormat.format(out.total()) : "";
            String quantity = out.known()
                    ? Component.translatable("rsi.monitor.produced", CompactQuantityFormat.format(out.completed()), total).getString()
                    : Component.translatable("rsi.monitor.nodes", snap.completedNodes(), snap.totalNodes()).getString();
            String title = out.known()
                    ? Component.translatable("rsi.monitor.center.task_amount", task.title(), total).getString() : task.title().getString();
            String network = "rsi.planning.tasks.scope.personal";
            var ref = CraftProgressTracker.network(task.id());
            if (ref != null) {
                String backend = ref.backendId() == null ? "" : ref.backendId().value();
                network = switch (backend) {
                    case "refinedstorage" -> "rsi.planning.tasks.scope.rs";
                    case "beyonddimensions" -> "rsi.planning.tasks.scope.bd";
                    default -> "rsi.planning.tasks.scope.network";
                };
            }
            String time = "", idle = "";
            if (snap.timing().known()) {
                time = Component.translatable(snap.isTerminal() ? "rsi.monitor.overview_total_time" : "rsi.monitor.overview_elapsed",
                        MonitorDiagnostics.duration(snap.timing().elapsedMillis())).getString();
                idle = snap.isTerminal() ? text("settled") : Component.translatable("rsi.monitor.center.idle",
                        MonitorDiagnostics.duration(snap.timing().sinceProgressMillis())).getString();
            } else time = MonitorDiagnostics.timingLabel(snap).getString();
            String percent = task.fraction() < 0 ? "" : Math.min(100, (int) (task.fraction() * 100)) + "%";
            var glyph = switch (snap.result()) {
                case RUNNING -> PlanControlIcon.MONITOR;
                case WAITING, STOPPING -> PlanControlIcon.CLOCK;
                case FAILED -> PlanControlIcon.ALERT;
                case SUCCEEDED -> PlanControlIcon.CIRCLE_CHECK;
                case CANCELLED -> PlanControlIcon.CLOSE;
            };
            return new Overview(title, Language.getInstance().getOrDefault(network), quantity, percent, time, idle,
                    MonitorMoonlight.status(task), tone(task), glyph);
        }

        void draw(GuiGraphics g, Font f, int x, int y, int w, int h, MonitorTaskView task, MonitorExecution execution) {
            boolean inline = h < 61;
            boolean compact = h < 81;
            int pad = compact ? 6 : 10;
            int left = x + pad, right = x + w - pad, top = y + (inline ? 3 : pad);
            int seat = compact ? 20 : 26;
            int titleX = left + seat + 7;
            int mid = top + seat / 2;
            int size = seat - 4;
            FluidTokenRenderer.render(g, execution.target(), left + 2, top + 2, size);
            int labelWidth = Math.min(w / 3, f.width(status) + 21), tagX = right - labelWidth;
            PlanSurface.button(g, tagX, mid - 8, labelWidth, 16, PlanUiDraw.withAlpha(Color.PANEL.value(), 0xe5), 0);
            statusIcon.paint(g, tagX + 8, mid, 9, statusColor.value());
            g.drawString(f, fitText(f, status, labelWidth - 18), tagX + 15, mid - 4, statusColor.value(), false);
            int titleW = tagX - titleX - 5;
            int networkW = inline ? Math.min(titleW / 3, 12 + f.width(network)) : titleW;
            int nameW = inline ? titleW - networkW - 8 : titleW;
            String name = fitText(f, title, nameW);
            PlanSurface.strong(g, f, name, titleX, mid - (inline ? 4 : 10), ControlCenterChrome.bannerTitle());
            int networkX = inline ? titleX + f.width(name) + 8 : titleX;
            int networkY = inline ? mid : mid + 6;
            PlanControlIcon.STORAGE.paint(g, networkX + 4, networkY, 8, ControlCenterChrome.bannerHint());
            g.drawString(f, fitText(f, network, networkW - 12), networkX + 12, networkY - 4, ControlCenterChrome.bannerHint(), false);
            int clockY = y + h - (compact ? 12 : 17);
            int barY = clockY - (compact ? 6 : 10);
            int countY = barY - (compact ? 11 : 15);
            int percentX = right - f.width(percent);
            g.drawString(f, fitText(f, quantity, percentX - left - 5), left, countY, ControlCenterChrome.bannerHint(), false);
            PlanSurface.strong(g, f, percent, percentX, countY, ControlCenterChrome.bannerTitle());
            track(g, left, barY, right - left, compact ? 3 : 4, task.fraction());
            PlanControlIcon.CLOCK.paint(g, left + 4, clockY + 4, 8, ControlCenterChrome.bannerHint());
            g.drawString(f, fitText(f, time, right - left - 12), left + 12, clockY, ControlCenterChrome.bannerHint(), false);
            int idleX = right - f.width(idle);
            if (idleX > left + 18 + f.width(time)) g.drawString(f, idle, idleX, clockY, ControlCenterChrome.bannerHint(), false);
        }
    }

    static void banner(GuiGraphics g, int x, int y, int w, int h) {
        PlanSurface.button(g, x, y, w, h, Color.SELECTED.value(), Color.BORDER.value());
        ControlCenterChrome.drawCenterBanner(g, x + 1, y + 1, w - 2, h - 2);
    }


    /** Prepared only for visible slots and reused until the next material packet. */
    record Tile(String name, String amount, Color color, String second) {
        static Tile from(CraftMaterialView.Row row, MonitorMaterialCell cell, boolean complete, Font font, int width) {
            String name = cell.tooltip().get(0).getString();
            String suffix = FluidTokenItem.isToken(row.material().toStack(1)) ? " mB" : "";
            String key;
            long n;
            Color ink;
            if (row.processing() > 0) { key = "processing"; n = row.processing(); ink = Color.ACCENT; }
            else if (row.crafting() > 0) { key = "crafting"; n = row.crafting(); ink = Color.ACCENT; }
            else if (row.toExtract() > 0) { key = "to_extract"; n = row.toExtract(); ink = Color.WARNING; }
            else if (row.available() > 0) { key = "available"; n = row.available(); ink = Color.READY; }
            else if (row.scheduled() > 0) { key = "scheduled"; n = row.scheduled(); ink = Color.MUTED; }
            else if (row.produced() > 0) { key = "produced"; n = row.produced(); ink = Color.READY; }
            else {
                String state = row.uncertain() ? "rsi.monitor.material.uncertain" : "rsi.monitor.material.settled";
                return new Tile(name, Language.getInstance().getOrDefault(state), row.uncertain() ? Color.WARNING : Color.MUTED, "");
            }
            var compact = MonitorMaterialCell.amount(key, n, suffix);
            String amount = MonitorMaterialCell.TextCell.fitDetail(font, compact, width - (width < 90 ? 6 : 12));
            return new Tile(name, amount.replace(": ", " "), ink, key.equals("produced") ? "" : output(row, complete, suffix));
        }

        static String output(CraftMaterialView.Row row, boolean complete, String suffix) {
            // Only crafting and scheduled represent unpublished output. Processing is input held by machines.
            long total = SaturatingLongMath.add(row.produced(), SaturatingLongMath.add(row.crafting(), row.scheduled()));
            if (complete && !row.uncertain() && total > 0) {
                return CompactQuantityFormat.format(row.produced()) + " / " + CompactQuantityFormat.format(total) + suffix;
            }
            return row.produced() > 0 ? MonitorMaterialCell.amount("produced", row.produced(), suffix).getString() : "";
        }

        void draw(GuiGraphics g, Font font, MonitorIcon icon, int x, int y, int width, int height) {
            int pad = width < 90 ? 3 : 6;
            int left = x + pad, right = x + width - pad;
            int top = y + Math.max(2, (height - 29) / 2);
            icon.draw(g, left, top);
            PlanSurface.strong(g, font, fitText(font, name, right - left - 19), left + 19, top + 4, Color.TEXT.value());
            int labelY = y + height - 9 - Math.max(3, (height - 28) / 2);
            g.drawString(font, fitText(font, amount, right - left), left, labelY, color.value(), false);
            int secondaryX = right - font.width(second);
            if (!second.isEmpty() && secondaryX > left + font.width(amount) + 3)
                g.drawString(font, second, secondaryX, labelY, Color.MUTED.value(), false);
        }
    }

    /** The expanded card follows material identity across reordered packets. */
    static final class MaterialDetails {
        private static final int W = 220;
        final int x, y, bottom;
        final ItemStack stack;
        private int index;
        private boolean related;

        MaterialDetails(int centerX, int centerY, ItemStack stack, int index, boolean related) {
            this.stack = stack;
            this.index = index;
            this.related = related;
            this.x = centerX - W / 2;
            this.y = centerY - 102;
            this.bottom = y + 204;
        }

        boolean refresh(MonitorExecution execution, java.util.function.Predicate<ItemStack> hasMaterialStep) {
            index = execution.materialIndex(stack);
            related = index >= 0 && hasMaterialStep.test(stack);
            return index >= 0;
        }

        boolean inside(double mx, double my) {
            return mx >= x && mx < x + W && my >= y && my < bottom;
        }

        boolean link(double mx, double my) {
            return related && mx >= x + 10 && mx < x + W - 10 && my >= bottom - 29 && my < bottom - 8;
        }

        boolean close(double mx, double my) {
            return mx >= x + W - 25 && mx < x + W - 5 && my >= y + 4 && my < y + 24;
        }

        void render(GuiGraphics g, Font font, int vw, int vh, List<MonitorMaterialCell> cells, int mx, int my) {
            if (index < 0 || index >= cells.size()) return;
            var lines = cells.get(index).tooltip();
            if (lines.size() < 8) return;
            g.pose().pushPose();
            g.pose().translate(0, 0, 340);
            g.fill(0, 0, vw, vh, 0x9a000000);
            PlanSurface.card(g, x, y, W, bottom - y, Color.PANEL.value(), Color.BORDER.value(), false);
            PlanSurface.strong(g, font, text("material_details"), x + 10, y + 10, Color.TEXT.value());
            PlanControlIcon.CLOSE.paint(g, x + W - 15, y + 14, 10, close(mx, my) ? Color.ERROR.value() : Color.MUTED.value());
            FluidTokenRenderer.render(g, stack, x + 11, y + 29);
            PlanSurface.strong(g, font, fitText(font, lines.get(0).getString(), W - 51), x + 35, y + 33, Color.TEXT.value());
            PlanSurface.line(g, x + 10, y + 52, x + W - 10, y + 52, Color.BORDER.value());
            for (int i = 2; i < 8; i++) {
                g.drawString(font, lines.get(i), x + 12, y + 59 + (i - 2) * 14, Color.TEXT.value(), false);
            }
            int lineY = y + 143;
            for (int i = 8; i < lines.size(); i++) {
                g.drawString(font, fitText(font, lines.get(i).getString(), W - 24), x + 12, lineY, Color.WARNING.value(), false);
                lineY += 12;
            }
            String button = related ? text("related") : Language.getInstance().getOrDefault("gui.back");
            boolean over = mx >= x + 10 && mx < x + W - 10 && my >= bottom - 29 && my < bottom - 8;
            PlanSurface.button(g, x + 10, bottom - 29, W - 20, 21,
                    (over ? Color.SELECTED : Color.SURFACE).value(), (over ? Color.ACCENT : Color.BORDER).value());
            g.drawString(font, button, x + (W - font.width(button)) / 2, bottom - 22, Color.ACCENT.value(), false);
            g.pose().popPose();
        }
    }
}
