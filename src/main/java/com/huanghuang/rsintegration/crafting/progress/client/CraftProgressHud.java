package com.huanghuang.rsintegration.crafting.progress.client;

import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanningHudLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressOverlay;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressTracker;
import com.mojang.math.Axis;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.locale.Language;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.lang.ref.WeakReference;

/** 仅展示进度，所有鼠标事件仍交给世界和 JEI 处理。 */
final class CraftProgressHud {
    static final int WIDTH = 172, MARGIN = 6;
    private static final int INSET = 9, PLANNING = 40, EXECUTION = 60, DETAIL = 14, FOOTER = 21;
    private static PlanGraphics canvas;
    private static WeakReference<CraftProgressSnapshot> last = new WeakReference<>(null);
    private static Language language;
    private static Job job;

    private CraftProgressHud() {}

    // 按屏幕实际尺寸限制整张卡片，避免新增任务时挤压已有任务或把提示挤出屏幕。
    static float ratio(int width, int height, double guiScale, double adjustment) {
        double size = Math.max(.75, Math.min(1.5, adjustment));
        double preferred = PlanGraphics.scaleFor(width, height, guiScale) * size;
        double limit = Math.min(.41 * width / WIDTH, .54 * height / height(true, true, true));
        return (float) Math.max(1.0 / guiScale, Math.min(preferred, limit));
    }

    static int height(boolean planning, boolean execution, boolean detail) {
        return FOOTER + (planning ? PLANNING : 0) + (execution ? EXECUTION + (detail ? DETAIL : 0) : 0);
    }

    static void draw(GuiGraphics source, @Nullable PlanningProgressSnapshot planning, long elapsedMillis,
                     int plans, @Nullable CraftProgressSnapshot execution, ItemStack target, int running) {
        double adjustment = RSIntegrationConfig.CLIENT_SPEC.isLoaded()
                ? RSIntegrationConfig.PROGRESS_HUD_SCALE.get() : 1;
        draw(source, planning, elapsedMillis, plans, execution, target, running,
                CraftProgressPresentation.horizontalPosition(), CraftProgressPresentation.verticalPosition(), adjustment);
    }

    static double displayScale(int width, int height, double guiScale, double adjustment) {
        float base = PlanGraphics.scaleFor(width, height, guiScale);
        return ratio(width, height, guiScale, adjustment) / base;
    }

    static PlanningHudLayout previewLayout(int screenWidth, int screenHeight, double guiScale, double adjustment,
                                           boolean planEnabled, boolean executionEnabled, double xFraction, double yFraction) {
        var planning = planEnabled ? PlanningProgressTracker.current() : null;
        var execution = executionEnabled ? CraftProgressTracker.first() : null;
        int plans = planEnabled ? PlanBackgroundClient.taskCount() : 0;
        Job current = execution == null ? null : describe(execution, CraftProgressTracker.target(execution.craftId()));
        if (planning == null && plans == 0 && current == null)
            return new PlanningHudLayout(0, 0, 0, 0, false);
        float ratio = ratio(screenWidth, screenHeight, guiScale, adjustment);
        int width = Math.round(screenWidth / ratio), height = Math.round(screenHeight / ratio);
        return PlanningHudLayout.place(width, height, WIDTH, WIDTH,
                height(planning != null, current != null, current != null && !current.detail.isBlank()),
                MARGIN, xFraction, yFraction);
    }

    static double draggedAnchor(double pointer, double offset, int available, int content, int margin, double fallback) {
        int travel = Math.max(0, available - margin * 2 - content);
        return travel == 0 ? fallback
                : Math.max(0.0, Math.min(1.0, (pointer - offset - margin) / travel));
    }

    /** 预览未保存的偏好，保持全局设置和任务状态不变。 */
    static void preview(GuiGraphics source, double xFraction, double yFraction, double adjustment,
                        boolean plan, boolean execute) {
        var planning = plan ? PlanningProgressTracker.current() : null;
        var execution = execute ? CraftProgressTracker.first() : null;
        int running = (int) CraftProgressTracker.snapshots().stream().filter(s -> !s.isTerminal()).count();
        PlanUiConfig.withCenterColors(() -> draw(source, planning,
                planning == null ? 0 : PlanningProgressTracker.elapsedMillis(),
                plan ? PlanBackgroundClient.taskCount() : 0, execution,
                execution == null ? ItemStack.EMPTY : CraftProgressTracker.target(execution.craftId()), running,
                xFraction, yFraction, adjustment));
    }

    private static void draw(GuiGraphics source, @Nullable PlanningProgressSnapshot planning, long elapsedMillis,
                             int plans, @Nullable CraftProgressSnapshot execution, ItemStack target, int running,
                             double xFraction, double yFraction, double adjustment) {
        var mc = Minecraft.getInstance();
        var window = mc.getWindow();
        float ratio = ratio(window.getGuiScaledWidth(), window.getGuiScaledHeight(), window.getGuiScale(), adjustment);
        int width = Math.round(window.getGuiScaledWidth() / ratio);
        int height = Math.round(window.getGuiScaledHeight() / ratio);
        if (canvas == null || !canvas.matches(source, ratio, width, height)) {
            canvas = new PlanGraphics(source, ratio, width, height);
        }
        Job current = execution == null ? null : describe(execution, target);
        boolean extra = current != null && !current.detail.isBlank();
        var layout = PlanningHudLayout.place(width, height, WIDTH, WIDTH,
                height(planning != null, current != null, extra), MARGIN, xFraction, yFraction);
        if (!layout.visible()) return;
        canvas.draw(source, g -> {
            var pose = g.pose();
            pose.pushPose();
            try {
                pose.translate(0, 0, UiDepth.PROGRESS);
                int x = layout.x(), y = layout.y(), bottom = y + layout.height();
                PlanSurface.card(g, x, y, WIDTH, layout.height(), PlanUiDraw.withAlpha(Color.PANEL.value(), 0xf4), Color.BORDER.value(), false);
                if (planning != null) {
                    planning(g, mc.font, planning, elapsedMillis, x + INSET, y);
                    y += PLANNING;
                    if (current != null) PlanSurface.line(g, x + 1, y, x + WIDTH - 1, y, Color.BORDER.value());
                }
                if (current != null) execution(g, mc.font, current, target, x + INSET, y, extra);
                footer(g, mc.font, x, bottom - FOOTER, plans, running, planning != null || current != null);
            } finally {
                pose.popPose();
            }
        });
    }

    private static void planning(GuiGraphics g, Font f, PlanningProgressSnapshot task, long elapsed, int x, int y) {
        int tone = switch (task.state()) {
            case WARMING_UP, QUEUED -> Color.WARNING.value();
            case FAILED, TIMED_OUT -> Color.ERROR.value();
            case SUCCEEDED -> Color.READY.value();
            case CANCELLED, STALE -> Color.MUTED.value();
            default -> Color.ACCENT.value();
        };
        PlanControlIcon icon = switch (task.state()) {
            case SUCCEEDED -> PlanControlIcon.CIRCLE_CHECK;
            case FAILED, TIMED_OUT -> PlanControlIcon.ALERT;
            case CANCELLED, STALE -> PlanControlIcon.CLOSE;
            default -> PlanControlIcon.SPINNER;
        };
        if (icon == PlanControlIcon.SPINNER) {
            var pose = g.pose();
            pose.pushPose();
            try {
                pose.translate(x + 4, y + 13, 0);
                if (!PlanUiConfig.reduceEffects()) {
                    pose.mulPose(Axis.ZP.rotationDegrees((Util.getMillis() % 1300) * (360f / 1300f)));
                }
                // 图集中只有四分之一圆弧，四段合批绘制。
                for (int i = 0; i < 4; i++) {
                    icon.paint(g, 0, 0, 9, i < 2 ? tone : (tone & 0xFFFFFF) | 0x48000000);
                    pose.last().pose().rotateZ((float) (Math.PI / 2));
                }
            } finally {
                pose.popPose();
            }
        } else icon.paint(g, x + 4, y + 13, 9, tone);
        int right = x + WIDTH - INSET * 2;
        String time = Math.max(0L, elapsed) / 1000 + "s";
        int timeX = right - f.width(time);
        String title = I18n.get(PlanningProgressOverlay.titleKey(task.state()));
        PlanSurface.strong(g, f, fit(f, title, timeX - x - 17), x + 13, y + 9, tone);
        g.drawString(f, time, timeX, y + 9, tone, false);
        g.drawString(f, fit(f, planningDetail(task), right - x), x, y + 23, Color.MUTED.value(), false);
    }

    static String planningDetail(PlanningProgressSnapshot task) {
        // 结束包可能仍携带上一个执行阶段的名称。
        if (task.terminal()) {
            String reason = task.detail().getString().strip();
            if (!reason.isEmpty()) return reason;
            if (task.state() == PlanningProgressSnapshot.State.TIMED_OUT) return I18n.get("rsi.planning.detail.no_update");
            if (task.state() == PlanningProgressSnapshot.State.CANCELLED) return I18n.get("rsi.plan.failure.planning_cancelled");
        }
        return I18n.get(PlanningProgressOverlay.phaseKey(task.phase()));
    }

    private record Job(ItemStack item, String name, String quantity, String state, String progress,
                       String step, String detail, int percent, String percentText, PlanControlIcon icon, Color tone) {}

    static int percentage(CraftProgressSnapshot s) {
        return !s.outputProgress().known() && s.nodes().size() == 1 && s.totalNodes() == 1
                ? CraftProgressPresentation.detailedProgressPercent(s) : CraftProgressPresentation.hudProgressPercent(s);
    }

    // 快照可能包含数千个节点，仅在发布时读取。
    // 客户端任务过期后，不再持有合成图。
    private static Job describe(CraftProgressSnapshot s, ItemStack target) {
        if (s == last.get() && language == Language.getInstance() && ItemStack.matches(job.item, target)) return job;
        int percent = percentage(s);
        Color tone = switch (s.result()) {
            case RUNNING, STOPPING -> Color.ACCENT;
            case WAITING -> Color.WARNING;
            case FAILED -> Color.ERROR;
            case SUCCEEDED -> Color.READY;
            case CANCELLED -> Color.MUTED;
        };
        PlanControlIcon icon = switch (s.result()) {
            case RUNNING -> PlanControlIcon.MONITOR;
            case WAITING, STOPPING -> PlanControlIcon.CLOCK;
            case FAILED -> PlanControlIcon.ALERT;
            case CANCELLED -> PlanControlIcon.STOP;
            case SUCCEEDED -> PlanControlIcon.CIRCLE_CHECK;
        };
        String name = target.isEmpty() ? I18n.get("rsi.progress.target_unknown") : target.getHoverName().getString();
        String quantity = CraftProgressPresentation.hudQuantity(s, target).replace("/", " / ");
        String progress = CraftProgressPresentation.hudProgress(s).getString().replace("/", " / ");
        var step = CraftProgressPresentation.stepWithReason(s);
        var output = step == null ? ItemStack.EMPTY : step.displayOutput();
        String stepName = output.isEmpty() ? "" : output.getHoverName().getString();
        String detail = s.result() == CraftProgressSnapshot.Result.STOPPING
                ? I18n.get("rsi.monitor.draining") : CraftProgressPresentation.hudDetail(s, step).getString();
        job = new Job(target.copy(), name, quantity, I18n.get(CraftProgressPresentation.titleKey(s.result())),
                progress, stepName, detail, percent, percent + "%", icon, tone);
        language = Language.getInstance();
        last = new WeakReference<>(s);
        return job;
    }

    private static void execution(GuiGraphics g, Font f, Job data, ItemStack target, int x, int y, boolean extra) {
        int tone = data.tone.value(), right = x + WIDTH - 2 * INSET;
        int textX = x;
        if (!target.isEmpty()) {
            FluidTokenRenderer.render(g, target, x + 3, y + 11);
            textX += 27;
        }
        int qtyX = right - f.width(data.quantity);
        PlanSurface.strong(g, f, fit(f, data.name, qtyX - textX - 5), textX, y + 15, Color.TEXT.value());
        PlanSurface.strong(g, f, data.quantity, qtyX, y + 15, Color.TEXT.value());
        data.icon.paint(g, x + 4, y + 40, 9, tone);
        int percentX = right - f.width(data.percentText);
        int statusX = x + 13;
        String state = fit(f, data.state, percentX - statusX - 4);
        PlanSurface.strong(g, f, state, statusX, y + 36, tone);
        int progressX = statusX + f.width(state) + 5;
        g.drawString(f, fit(f, data.progress, percentX - progressX - 4), progressX, y + 36, Color.MUTED.value(), false);
        PlanSurface.strong(g, f, data.percentText, percentX, y + 36, tone);
        if (extra) {
            int detailX = x;
            int space = right - x - f.width(data.detail) - f.width(" · ");
            if (!data.step.isBlank() && space >= 32) {
                String prefix = fit(f, data.step, space) + " · ";
                g.drawString(f, prefix, x, y + 49, Color.MUTED.value(), false);
                detailX += f.width(prefix);
            }
            g.drawString(f, fit(f, data.detail, right - detailX), detailX, y + 49, Color.MUTED.value(), false);
        }
        int trackY = y + 50 + (extra ? DETAIL : 0);
        PlanSurface.button(g, x, trackY, right - x, 3, Color.BACKGROUND.value(), 0);
        if (data.percent > 0) {
            PlanSurface.button(g, x, trackY, Math.max(1, (right - x) * data.percent / 100), 3, tone, 0);
        }
    }

    private static void footer(GuiGraphics g, Font f, int x, int y, int plans, int running, boolean hasContent) {
        if (hasContent) PlanSurface.line(g, x + 1, y, x + WIDTH - 1, y, Color.BORDER.value());
        int left = x + INSET, right = x + WIDTH - INSET;
        String counts = I18n.get("rsi.progress.hud.counts", plans, running);
        int countsX = right - f.width(counts);
        String key = fit(f, CraftProgressKeybind.translatedKeyMessage().getString(), countsX - left - 10);
        int keyHeight = 13;
        int keyWidth = Math.max(keyHeight, f.width(key) + 6);
        PlanSurface.button(g, left, y + 4, keyWidth, keyHeight, Color.SELECTED.value(), Color.ACTIVE_BORDER.value());
        PlanSurface.keyLabel(g, f, key, left + keyWidth * 0.5f, y + 4 + keyHeight * 0.5f, Color.ACCENT.value());
        int labelX = left + keyWidth + 5;
        g.drawString(f, fit(f, I18n.get("rsi.center.title"), countsX - labelX - 4), labelX, y + 7, Color.MUTED.value(), false);
        g.drawString(f, counts, countsX, y + 7, Color.MUTED.value(), false);
    }

    private static String fit(Font font, String text, int width) {
        return width < font.width("…") ? "" : PlanWorkspaceChrome.fitText(font, text, width);
    }
}
