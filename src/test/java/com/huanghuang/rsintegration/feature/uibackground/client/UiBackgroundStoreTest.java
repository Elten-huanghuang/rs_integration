package com.huanghuang.rsintegration.feature.uibackground.client;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundStore;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;

import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTemplate.DrawRect;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTemplate.FitMode;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTemplate.Scope;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class UiBackgroundStoreTest extends BootstrapTest {
    @Test
    void computesDrawRectForAllFitModesAndOffsets() {
        UiBackgroundTemplate base = UiBackgroundTemplate.createDefault("t1", "测试")
                .withScale(1.0f).withOffsetX(0.0f).withOffsetY(0.0f);

        // 200x100 图片放入 400x400 容器
        DrawRect contain = base.withFitMode(FitMode.CONTAIN).computeDrawRect(10, 20, 400, 400, 200, 100);
        assertEquals(new DrawRect(10, 120, 400, 200), contain);

        DrawRect cover = base.withFitMode(FitMode.COVER).computeDrawRect(10, 20, 400, 400, 200, 100);
        assertEquals(new DrawRect(-190, 20, 800, 400), cover);

        DrawRect stretch = base.withFitMode(FitMode.STRETCH).computeDrawRect(10, 20, 400, 400, 200, 100);
        assertEquals(new DrawRect(10, 20, 400, 400), stretch);

        // 自由缩放以当前容器等比适应尺寸为 100% 基准，避免高分辨率原图过大
        DrawRect freeScaled = base.withFitMode(FitMode.FREE).withScale(0.5f)
                .withOffsetX(0.5f).withOffsetY(-0.5f)
                .computeDrawRect(0, 0, 400, 400, 1920, 960);
        assertEquals(new DrawRect(200, 50, 200, 100), freeScaled);
    }

    @Test
    void clampsOutOfRangeParameters() {
        UiBackgroundTemplate clamped = new UiBackgroundTemplate(
                "id", "", "bg.png", Scope.FULLSCREEN, FitMode.COVER,
                99.0f, -5.0f, 5.0f, -1.0f, 2.0f);
        assertEquals("未命名模板", clamped.name());
        assertEquals(UiBackgroundTemplate.MAX_SCALE, clamped.scale());
        assertEquals(-1.0f, clamped.offsetX());
        assertEquals(1.0f, clamped.offsetY());
        assertEquals(0.0f, clamped.imageAlpha());
        assertEquals(0.90f, clamped.scrimAlpha());
    }

    @Test
    void decouplesTemplateSelectionAndEnableStatePerTarget(@TempDir Path tempDir) throws Exception {
        Path tplDir = tempDir.resolve("templates");
        Path imgDir = tempDir.resolve("images");
        UiBackgroundStore store = new UiBackgroundStore(tplDir, imgDir);

        UiBackgroundTemplate planTpl = store.createTemplate(UiBackgroundTarget.PLAN, "合成图");
        planTpl = planTpl.withScope(Scope.FULLSCREEN).withImageAlpha(0.6f).withScrimAlpha(0.35f);
        store.saveTemplate(planTpl);

        UiBackgroundTemplate monitorTpl = store.saveAsTemplate(UiBackgroundTarget.CONTROL_CENTER, planTpl, "控制中心图");
        monitorTpl = monitorTpl.withScope(Scope.FRAME).withFitMode(FitMode.CONTAIN);
        store.saveTemplate(monitorTpl);

        // PLAN 与 CONTROL_CENTER 各自独立绑定与启用；控制中心三页共用 CONTROL_CENTER
        assertTrue(store.isEnabled(UiBackgroundTarget.PLAN));
        assertTrue(store.isEnabled(UiBackgroundTarget.CONTROL_CENTER));
        assertEquals(planTpl.id(), store.savedActiveTemplate(UiBackgroundTarget.PLAN).id());
        assertEquals(monitorTpl.id(), store.savedActiveTemplate(UiBackgroundTarget.CONTROL_CENTER).id());

        // 关闭控制中心背景不影响递归合成界面
        store.setEnabled(UiBackgroundTarget.CONTROL_CENTER, false);
        assertTrue(store.isEnabled(UiBackgroundTarget.PLAN));
        assertFalse(store.isEnabled(UiBackgroundTarget.CONTROL_CENTER));

        // 重载后仍保持各自独立的绑定与开关状态
        UiBackgroundStore reloaded = new UiBackgroundStore(tplDir, imgDir);
        reloaded.ensureLoaded();
        assertEquals(2, reloaded.templates().size());
        assertTrue(reloaded.isEnabled(UiBackgroundTarget.PLAN));
        assertFalse(reloaded.isEnabled(UiBackgroundTarget.CONTROL_CENTER));
        assertEquals(planTpl.id(), reloaded.savedActiveTemplate(UiBackgroundTarget.PLAN).id());
        assertEquals(monitorTpl.id(), reloaded.savedActiveTemplate(UiBackgroundTarget.CONTROL_CENTER).id());

        reloaded.deleteTemplate(planTpl.id());
        assertEquals(1, reloaded.templates().size());
        assertNull(reloaded.savedActiveTemplate(UiBackgroundTarget.PLAN));
        assertEquals(monitorTpl.id(), reloaded.savedActiveTemplate(UiBackgroundTarget.CONTROL_CENTER).id());
    }

    @Test
    void importsStaticPngAndJpgAndRejectsUnsupportedExtensions(@TempDir Path tempDir) throws Exception {
        Path tplDir = tempDir.resolve("templates");
        Path imgDir = tempDir.resolve("images");
        Path srcDir = tempDir.resolve("external");
        Files.createDirectories(srcDir);

        BufferedImage sample = new BufferedImage(32, 24, BufferedImage.TYPE_INT_ARGB);
        sample.setRGB(0, 0, 0x80336699);
        Path png = srcDir.resolve("sample.png");
        ImageIO.write(sample, "png", png.toFile());

        BufferedImage jpgImg = new BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB);
        jpgImg.setRGB(0, 0, 0xFFAA5522);
        Path jpg = srcDir.resolve("photo.jpg");
        ImageIO.write(jpgImg, "jpg", jpg.toFile());

        Path gif = srcDir.resolve("anim.gif");
        Files.writeString(gif, "GIF89a", StandardCharsets.US_ASCII);

        UiBackgroundStore store = new UiBackgroundStore(tplDir, imgDir);
        String importedPng = store.importImage(png);
        String importedJpg = store.importImage(jpg);
        assertNotNull(importedPng);
        assertNotNull(importedJpg);
        assertTrue(Files.isRegularFile(imgDir.resolve(importedPng)));
        assertTrue(Files.isRegularFile(imgDir.resolve(importedJpg)));

        try (var decodedPng = UiBackgroundStore.decodeImage(imgDir.resolve(importedPng));
             var decodedJpg = UiBackgroundStore.decodeImage(imgDir.resolve(importedJpg))) {
            assertEquals(32, decodedPng.getWidth());
            assertEquals(24, decodedPng.getHeight());
            assertEquals(32, decodedJpg.getWidth());
            assertEquals(24, decodedJpg.getHeight());
        }

        assertThrows(IOException.class, () -> store.importImage(gif));
    }
}
