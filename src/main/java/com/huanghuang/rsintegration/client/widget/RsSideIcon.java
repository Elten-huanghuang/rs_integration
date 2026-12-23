package com.huanghuang.rsintegration.client.widget;

import com.huanghuang.rsintegration.core.RsiCore;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.io.IOException;

/** RS 侧边按钮 16 像素内容区内的单色图标。 */
public enum RsSideIcon {
    BACKPACK, MACHINES, MONITOR, ALL, ITEMS, FLUID;

    private static final int DEFAULT_INK = 0xFF373737;
    private static volatile int ink = DEFAULT_INK;

    @Mod.EventBusSubscriber(modid = RsiCore.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Palette {
        private Palette() {}

        @SubscribeEvent
        public static void register(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) manager -> {
                // RS SideButton uses icons.png at (238,16), with a two-pixel bevel.
                // Read the inner plate once per reload, never on the rendering path.
                var icons = ResourceLocation.fromNamespaceAndPath("refinedstorage", "textures/icons.png");
                try (var stream = manager.open(icons); var image = NativeImage.read(stream)) {
                    int sum = 0;
                    for (int y = 18; y < 32; y++) {
                        for (int x = 240; x < 254; x++) {
                            int pixel = image.getPixelRGBA(x * image.getWidth() / 256, y * image.getHeight() / 256);
                            sum += (pixel & 255) * 3 + (pixel >> 8 & 255) * 6 + (pixel >> 16 & 255);
                        }
                    }
                    int brightness = sum / (14 * 14 * 10);
                    ink = brightness < 90 ? 0xFFF2F2F2 : brightness < 140 ? 0xFF151515 : DEFAULT_INK;
                } catch (IOException | IllegalArgumentException invalidPack) {
                    ink = DEFAULT_INK;
                }
            });
        }
    }

    public void draw(GuiGraphics g, int x, int y) {
        int color = ink;
        g.drawManaged(() -> {
            switch (this) {
                case BACKPACK -> {
                    g.renderOutline(x + 5, y + 2, 6, 3, color);
                    g.renderOutline(x + 3, y + 4, 10, 10, color);
                    g.fill(x + 4, y + 5, x + 12, y + 7, color);
                    g.renderOutline(x + 5, y + 9, 6, 4, color);
                    g.fill(x + 2, y + 8, x + 3, y + 13, color);
                    g.fill(x + 13, y + 8, x + 14, y + 13, color);
                }
                case MACHINES -> {
                    for (int row = 2; row <= 8; row += 6) {
                        g.renderOutline(x + 2, y + row, 12, 5, color);
                        g.fill(x + 4, y + row + 2, x + 6, y + row + 3, color);
                        g.fill(x + 8, y + row + 2, x + 12, y + row + 3, color);
                    }
                }
                case MONITOR -> {
                    g.renderOutline(x + 2, y + 2, 12, 10, color);
                    for (int i = 0; i < 3; i++)
                        g.fill(x + 4 + 3*i, y + 8 - 2*i, x + 6 + 3*i, y + 10, color);
                    g.fill(x + 7, y + 12, x + 9, y + 13, color);
                    g.fill(x + 5, y + 13, x + 11, y + 14, color);
                }
                case ALL -> {
                    for (int i = 0; i < 4; i++)
                        g.fill(x + 3 + i%2*6, y + 3 + i/2*6, x + 7 + i%2*6, y + 7 + i/2*6, color);
                }
                case ITEMS -> {
                    g.renderOutline(x + 3, y + 3, 10, 10, color);
                    g.fill(x + 4, y + 6, x + 12, y + 7, color);
                    g.fill(x + 7, y + 7, x + 9, y + 9, color);
                }
                case FLUID -> {
                    for (int i = 0; i < 4; i++)
                        g.fill(x + 7 - i, y + 2 + 2*i, x + 9 + i, y + 11, color);
                    g.fill(x + 5, y + 11, x + 11, y + 12, color);
                    g.fill(x + 6, y + 12, x + 10, y + 13, color);
                }
            }
        });
    }
}
