package com.huanghuang.rsintegration.crafting.progress.client;
import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;

import com.huanghuang.rsintegration.crafting.planning.PlanningProgressSnapshot;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanningHudLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressOverlay;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressTracker;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.client.event.ScreenEvent;

import net.minecraftforge.eventbus.api.SubscribeEvent;

import javax.annotation.Nullable;
import java.util.Objects;
import java.util.UUID;

/** 常驻合成摘要；步骤、机器位置和管理操作保留在 P 界面。 */
@OnlyIn(Dist.CLIENT)
public final class CraftProgressOverlay {
    private static final String JEI_RECIPE_SCREEN = "mezz.jei.gui.recipes.RecipesGui";

    private static final int SCREEN_MARGIN = 8;
    private static final int CONTENT_PAD = 8;
    private static final int HEADER_HEIGHT = 16;
    private static final int ROW_GAP = 4;
    private static final int BAR_HEIGHT = 3;

    // taskCount() de-duplicates the planning queues, and snapshots()/target() make defensive
    // copies. Refresh that ancillary data at tick cadence, but render new progress immediately.
    private static long refreshAt;
    private static boolean countingPlans;
    private static long countedRequest;
    private static UUID countedCraft;
    private static int plans, running;
    private static ItemStack target;

    private CraftProgressOverlay() {}

    @SubscribeEvent
    public static void onRenderOverlay(RenderGuiEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen != null) return;
        render(minecraft, event.getGuiGraphics());
    }

    /** JEI 配方屏幕在游戏 HUD 之后绘制，进度摘要需排在 JEI 屏幕之上。 */
    @SubscribeEvent
    public static void onRecipeScreenRender(ScreenEvent.Render.Post event) {
        if (!isRecipeViewerScreen(event.getScreen())) return;
        render(Minecraft.getInstance(), event.getGuiGraphics());
    }

    private static final ClassValue<Boolean> RECIPE_VIEWER_SCREEN_CACHE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> cur = type; cur != null; cur = cur.getSuperclass()) {
                if (JEI_RECIPE_SCREEN.equals(cur.getName())) return Boolean.TRUE;
            }
            return Boolean.FALSE;
        }
    };

    public static boolean isRecipeViewerScreen(Screen screen) {
        return screen != null && RECIPE_VIEWER_SCREEN_CACHE.get(screen.getClass());
    }

    private static void render(Minecraft minecraft, GuiGraphics graphics) {
        if (minecraft.player == null || minecraft.options.hideGui) return;
        boolean planningVisible = PlanningProgressOverlay.isVisible();
        var planning = planningVisible ? PlanningProgressTracker.current() : null;
        var execution = CraftProgressTracker.isVisible() ? CraftProgressTracker.first() : null;
        long now = Util.getMillis();
        long request = planning == null ? -1 : planning.requestId();
        UUID craft = execution == null ? null : execution.craftId();
        if (now >= refreshAt || countingPlans != planningVisible || request != countedRequest
                || !Objects.equals(craft, countedCraft)) {
            refreshAt = now + 50;
            countingPlans = planningVisible;
            countedRequest = request;
            countedCraft = craft;
            plans = planningVisible ? PlanBackgroundClient.taskCount() : 0;
            target = craft == null ? ItemStack.EMPTY : CraftProgressTracker.target(craft);
            running = 0;
            if (planning != null || plans != 0 || execution != null) {
                for (var task : CraftProgressTracker.snapshots()) {
                    if (!task.isTerminal()) running++;
                }
            }
        }
        if (planning == null && plans == 0 && execution == null) return;
        renderSummary(graphics, planning, planning == null ? 0 : PlanningProgressTracker.elapsedMillis(),
                plans, execution, target, running);
    }

    /** The world and the JEI overlay share one read-only summary and a single configured anchor. */
    public static void renderSummary(GuiGraphics graphics, @Nullable PlanningProgressSnapshot planning,
                                     long elapsedMillis, int plans, @Nullable CraftProgressSnapshot execution,
                                     ItemStack target, int running) {
        if (planning == null && plans == 0 && execution == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (graphics.bufferSource() != null && com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) {
            PlanUiConfig.withCenterColors(() -> CraftProgressHud.draw(graphics, planning, elapsedMillis,
                    plans, execution, target, running));
            return;
        }
        Font font = minecraft.font;
        boolean hasDetail = execution != null && !hudDetail(execution).getString().isBlank();
        var layout = combinedLayout(minecraft.getWindow().getGuiScaledWidth(), minecraft.getWindow().getGuiScaledHeight(),
                font.lineHeight, planning != null, execution != null, hasDetail);
        if (!layout.visible()) return;
        int x = layout.x(), y = layout.y(), right = x + layout.width() - CONTENT_PAD;
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, UiDepth.PROGRESS);
        graphics.fill(x, y, x + layout.width(), y + layout.height(), Color.BORDER.value());
        graphics.fill(x + 1, y + 1, x + layout.width() - 1, y + layout.height() - 1, PlanUiDraw.withAlpha(Color.PANEL.value(), 0xf4));
        int cy = y + CONTENT_PAD;
        if (planning != null) {
            int color = PlanningProgressOverlay.accent(planning.state());
            String text = Component.translatable(PlanningProgressOverlay.titleKey(planning.state())).getString()
                    + " · " + Component.translatable(PlanningProgressOverlay.phaseKey(planning.phase())).getString();
            graphics.drawString(font, fitText(font, text, layout.width() - CONTENT_PAD * 2), x + CONTENT_PAD, cy, color, false);
            cy += font.lineHeight + ROW_GAP;
            graphics.fill(x + CONTENT_PAD, cy, right, cy + 1, Color.BORDER.value());
            cy += ROW_GAP + 1;
        }
        if (execution != null) {
            String quantity = hudQuantity(execution, target);
            if (!target.isEmpty()) FluidTokenRenderer.render(graphics, target, x + CONTENT_PAD, cy);
            String name = target.isEmpty() ? Component.translatable("rsi.progress.target_unknown").getString() : target.getHoverName().getString();
            graphics.drawString(font, fitText(font, name, layout.width() - CONTENT_PAD * 2 - 22 - font.width(quantity) - ROW_GAP),
                    x + CONTENT_PAD + 22, cy + 3, Color.TEXT.value(), false);
            graphics.drawString(font, quantity, right - font.width(quantity), cy + 3, Color.TEXT.value(), false);
            cy += Math.max(HEADER_HEIGHT, font.lineHeight) + ROW_GAP;
            String status = title(execution.result()).getString();
            String progress = hudProgress(execution).getString();
            if (!progress.isBlank()) status += " · " + progress;
            graphics.drawString(font, fitText(font, status, layout.width() - CONTENT_PAD * 2), x + CONTENT_PAD, cy, accent(execution.result()), false);
            cy += font.lineHeight + ROW_GAP;
            if (hasDetail) {
                graphics.drawString(font, fitText(font, hudDetail(execution).getString(), layout.width() - CONTENT_PAD * 2),
                        x + CONTENT_PAD, cy, Color.MUTED.value(), false);
                cy += font.lineHeight + ROW_GAP;
            }
            graphics.fill(x + CONTENT_PAD, cy, right, cy + BAR_HEIGHT, Color.BACKGROUND.value());
            graphics.fill(x + CONTENT_PAD, cy,
                    x + CONTENT_PAD + (right - x - CONTENT_PAD) * hudProgressPercent(execution) / 100, cy + BAR_HEIGHT, accent(execution.result()));
            cy += BAR_HEIGHT + ROW_GAP;
        }
        // 唯一入口行，与计算和执行正文共同定位，禁止再独立叠加第二块 HUD。
        Component hint = hudHint(CraftProgressKeybind.translatedKeyMessage(), plans, running);
        graphics.drawString(font, fitText(font, hint.getString(), layout.width() - CONTENT_PAD * 2), x + CONTENT_PAD, cy, Color.MUTED.value(), false);
        graphics.pose().popPose();
    }

    public static PlanningHudLayout combinedLayout(int screenWidth, int screenHeight, int lineHeight,
                                             boolean planning, boolean execution, boolean detail) {
        int contentHeight = CONTENT_PAD * 2 + lineHeight;
        if (planning) contentHeight += lineHeight + ROW_GAP * 2 + 1;
        if (execution) contentHeight += Math.max(HEADER_HEIGHT, lineHeight) + ROW_GAP + lineHeight + ROW_GAP
                + BAR_HEIGHT + ROW_GAP + (detail ? lineHeight + ROW_GAP : 0);
        return PlanningHudLayout.place(screenWidth, screenHeight, 172, 132, contentHeight, SCREEN_MARGIN,
                CraftProgressPresentation.horizontalPosition(), CraftProgressPresentation.verticalPosition());
    }

    private static String fitText(Font font, String text, int width) {
        if (width <= 0) return "";
        if (font.width(text) <= width) return text;
        String ellipsis = "…";
        int available = width - font.width(ellipsis);
        return available < 0 ? "" : font.plainSubstrByWidth(text, available) + ellipsis;
    }

    public static String hudQuantity(ItemStack target) {
        return CraftProgressPresentation.hudQuantity(target);
    }

    public static String hudQuantity(CraftProgressSnapshot snapshot, ItemStack target) {
        return CraftProgressPresentation.hudQuantity(snapshot, target);
    }

    public static int hudProgressPercent(CraftProgressSnapshot snapshot) {
        return CraftProgressPresentation.hudProgressPercent(snapshot);
    }

    public static Component hudHint(Component key, int plans, int running) {
        return CraftProgressPresentation.hudHint(key, plans, running);
    }

    public static Component hudProgress(CraftProgressSnapshot snapshot) {
        return CraftProgressPresentation.hudProgress(snapshot);
    }

    public static Component hudDetail(CraftProgressSnapshot snapshot) {
        return CraftProgressPresentation.hudDetail(snapshot);
    }

    public static Component title(CraftProgressSnapshot.Result result) {
        return CraftProgressPresentation.title(result);
    }

    public static String titleKey(CraftProgressSnapshot.Result result) {
        return CraftProgressPresentation.titleKey(result);
    }

    public static int accent(CraftProgressSnapshot.Result result) {
        return CraftProgressPresentation.accent(result);
    }

    public static boolean cancellable(CraftProgressSnapshot.Result result) {
        return CraftProgressPresentation.cancellable(result);
    }

    public static Component detail(CraftProgressSnapshot snapshot) {
        return CraftProgressPresentation.detail(snapshot);
    }

    public static int progressPercent(CraftProgressSnapshot snapshot) {
        return CraftProgressPresentation.progressPercent(snapshot);
    }

    /** 单步骤实时完成比例：综合已完成操作数与机器本轮实时加工进度（如熔炉烧制条）。 */
    public static float nodeProgressFraction(CraftProgressSnapshot.NodeProgress node) {
        return CraftProgressPresentation.nodeProgressFraction(node);
    }

    /** 监控中心总进度百分比：汇总各步骤操作进度与机器本轮进度，避免单步批量加工时长期停在 0%。 */
    public static int detailedProgressPercent(CraftProgressSnapshot snapshot) {
        return CraftProgressPresentation.detailedProgressPercent(snapshot);
    }
}
