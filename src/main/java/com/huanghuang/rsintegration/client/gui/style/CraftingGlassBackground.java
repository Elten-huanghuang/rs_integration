package com.huanghuang.rsintegration.client.gui.style;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.PostPass;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.io.IOException;

/** 自有 1/4 分辨率降采样后处理链：在控件绘制前模糊场景，不替换 GameRenderer 的全局特效。 */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID, value = Dist.CLIENT)
public final class CraftingGlassBackground {
    private static final int DOWNSAMPLE = 4;
    private static final float BLUR_RADIUS = 5.0f;
    private static TextureTarget downA;
    private static TextureTarget downB;
    private static PostPass downsamplePass;
    private static PostPass blurHPass;
    private static PostPass blurVPass;
    private static PostPass upsamplePass;
    private static RenderTarget target;
    private static int width, height;
    private static boolean failed;

    private CraftingGlassBackground() {}

    public static void render(GuiGraphics graphics, CraftingUiTheme theme, float partialTick) {
        if (theme == null || !theme.usesFrostBlur()) { close(); return; }
        renderBlur(graphics, partialTick);
    }

    /** 始终对当前主帧缓冲执行 1/4 分辨率 2-pass 磨砂背景模糊（不影响 GameRenderer 全局特效）。 */
    public static void renderBlur(GuiGraphics graphics, float partialTick) {
        Minecraft game = Minecraft.getInstance();
        RenderTarget main = game == null ? null : game.getMainRenderTarget();
        if (main == null || failed || !RenderSystem.isOnRenderThread()) return;
        graphics.flush();
        Matrix4f projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting sorting = RenderSystem.getVertexSorting();
        try {
            if (target != main) {
                close();
                initPipeline(game.getResourceManager(), main);
                target = main;
                width = height = 0;
            }
            if (width != main.width || height != main.height) {
                resizePipeline(main.width, main.height);
                width = main.width;
                height = main.height;
            }
            downsamplePass.process(partialTick);
            blurHPass.process(partialTick);
            blurVPass.process(partialTick);
            upsamplePass.process(partialTick);
        } catch (Exception failure) {
            close(); failed = true;
            LogUtils.getLogger().warn("[RSI] 磨砂背景模糊不可用，暂时保留透明玻璃；重载资源后重试", failure);
        } finally {
            main.bindWrite(true);
            RenderSystem.setProjectionMatrix(projection, sorting);
            // 后处理全屏四边形会写入主目标的深度；GUI 的后续批次会重新开启深度测试。
            // 必须清掉这层深度，否则面板、字体和物品会整层被挡住，只剩模糊场景。
            RenderSystem.depthMask(true);
            RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.enableDepthTest();
            RenderSystem.setShaderColor(1, 1, 1, 1);
        }
    }

    private static void initPipeline(ResourceManager resources, RenderTarget main) throws IOException {
        int downW = Math.max(1, main.width / DOWNSAMPLE);
        int downH = Math.max(1, main.height / DOWNSAMPLE);
        downA = new TextureTarget(downW, downH, false, Minecraft.ON_OSX);
        downB = new TextureTarget(downW, downH, false, Minecraft.ON_OSX);
        downA.setFilterMode(GL11.GL_LINEAR);
        downB.setFilterMode(GL11.GL_LINEAR);
        downsamplePass = new PostPass(resources, "blit", main, downA);
        blurHPass = new PostPass(resources, "blur", downA, downB);
        blurHPass.getEffect().safeGetUniform("BlurDir").set(1.0f, 0.0f);
        blurHPass.getEffect().safeGetUniform("Radius").set(BLUR_RADIUS);
        blurVPass = new PostPass(resources, "blur", downB, downA);
        blurVPass.getEffect().safeGetUniform("BlurDir").set(0.0f, 1.0f);
        blurVPass.getEffect().safeGetUniform("Radius").set(BLUR_RADIUS);
        upsamplePass = new PostPass(resources, "blit", downA, main);
    }

    private static void resizePipeline(int mainW, int mainH) {
        int downW = Math.max(1, mainW / DOWNSAMPLE);
        int downH = Math.max(1, mainH / DOWNSAMPLE);
        downA.resize(downW, downH, Minecraft.ON_OSX);
        downB.resize(downW, downH, Minecraft.ON_OSX);
        downA.setFilterMode(GL11.GL_LINEAR);
        downB.setFilterMode(GL11.GL_LINEAR);
        Matrix4f downOrtho = new Matrix4f().setOrtho(0.0f, downW, 0.0f, downH, 0.1f, 1000.0f);
        Matrix4f mainOrtho = new Matrix4f().setOrtho(0.0f, mainW, 0.0f, mainH, 0.1f, 1000.0f);
        downsamplePass.setOrthoMatrix(downOrtho);
        blurHPass.setOrthoMatrix(downOrtho);
        blurVPass.setOrthoMatrix(downOrtho);
        upsamplePass.setOrthoMatrix(mainOrtho);
    }

    private static void close() {
        if (downsamplePass != null) downsamplePass.close();
        if (blurHPass != null) blurHPass.close();
        if (blurVPass != null) blurVPass.close();
        if (upsamplePass != null) upsamplePass.close();
        if (downA != null) downA.destroyBuffers();
        if (downB != null) downB.destroyBuffers();
        downsamplePass = blurHPass = blurVPass = upsamplePass = null;
        downA = downB = null;
        target = null;
    }

    @SubscribeEvent public static void closed(ScreenEvent.Closing event) { close(); }

    @Mod.EventBusSubscriber(modid = RsiCore.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Reload {
        private Reload() {}
        @SubscribeEvent public static void register(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) manager -> {
                Runnable release = () -> { close(); failed = false; };
                if (RenderSystem.isOnRenderThread()) release.run();
                else RenderSystem.recordRenderCall(release::run);
            });
        }
    }
}
