package com.huanghuang.rsintegration.feature.uibackground.client;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 在后台线程调起 Windows 原生文件选择框，避免阻塞游戏主渲染循环并防止连点重入。
 */
public final class NativeImagePicker {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicBoolean PICKING = new AtomicBoolean(false);

    private NativeImagePicker() {}

    public static boolean isPicking() {
        return PICKING.get();
    }

    public static boolean openAsync(String dialogTitle, @Nullable Path defaultDir, Consumer<Path> onComplete) {
        if (!PICKING.compareAndSet(false, true)) {
            return false;
        }
        Thread worker = new Thread(() -> {
            Path selected = null;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer filters = stack.mallocPointer(3);
                filters.put(stack.UTF8("*.png"));
                filters.put(stack.UTF8("*.jpg"));
                filters.put(stack.UTF8("*.jpeg"));
                filters.flip();
                String initialPath = defaultDir == null ? "" : defaultDir.toAbsolutePath() + "\\";
                String chosen = TinyFileDialogs.tinyfd_openFileDialog(
                        dialogTitle, initialPath, filters, "图片文件 (*.png, *.jpg, *.jpeg)", false);
                if (chosen != null && !chosen.isBlank()) {
                    selected = Path.of(chosen);
                }
            } catch (Throwable failure) {
                LOGGER.warn("[RSI] 调起原生文件选择框失败", failure);
            } finally {
                PICKING.set(false);
            }
            Path finalPath = selected;
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> onComplete.accept(finalPath));
            } else {
                onComplete.accept(finalPath);
            }
        }, "RSI-ImagePicker");
        worker.setDaemon(true);
        worker.start();
        return true;
    }
}
