package com.huanghuang.rsintegration.feature.restock.client;

import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.client.ui.HostSkin;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.util.List;

/** 各类补货共用的短时提示、音效与缺料收藏。 */
@OnlyIn(Dist.CLIENT)
public final class RestockToastRenderer {
    public record Icon(ItemStack stack, @Nullable String label) {}

    private RestockToastRenderer() {}

    public static void playFeedbackSound(boolean success) {
        var player = Minecraft.getInstance().player;
        if (player != null) {
            player.playSound(success ? SoundEvents.EXPERIENCE_ORB_PICKUP : SoundEvents.NOTE_BLOCK_BASS.value(), 0.8F, 1.0F);
        }
    }

    public static void bookmarkIfMissing(ItemStack stack) {
        if (stack != null && !stack.isEmpty()) {
            RecipeBrowserBridge.addFavorite(stack);
        }
    }

    public static void render(GuiGraphics gfx, Screen screen, Component message,
                              boolean success, List<Icon> icons) {
        if (!(screen instanceof AbstractContainerScreen<?> host)) return;
        Minecraft mc = Minecraft.getInstance();
        int iconArea = icons.size() * 22;
        int padding = 7;
        int bottom = host.getGuiTop() + host.getYSize() + 3;
        // 重铸台等高容器在底部没有留白时，改用左下角空隙，避免挡住快捷栏。
        boolean side = screen.height - bottom < 31 && host.getGuiLeft() >= 68;
        int maxWidth = side ? Math.min(200, host.getGuiLeft() - 6) : Math.min(276, screen.width - 8);
        int textWidth = Math.max(1, maxWidth - 2 * padding - (side ? 0 : iconArea));
        String plain = ChatFormatting.stripFormatting(message.getString());
        // 优先在分句处换行，紧凑菜单也尽量让数量和单位保持在同一行。
        if (mc.font.width(plain) > textWidth) {
            for (int i = 1; i < plain.length() - 1; i++) {
                if ("，；,;".indexOf(plain.charAt(i)) < 0) continue;
                String first = plain.substring(0, i);
                String second = plain.substring(i + 1).stripLeading();
                if (mc.font.width(first) <= textWidth && mc.font.width(second) <= textWidth) {
                    plain = first + "\n" + second;
                    break;
                }
            }
        }
        var lines = mc.font.split(Component.literal(plain), textWidth);
        int contentWidth = lines.stream().mapToInt(mc.font::width).max().orElse(0);
        int width = 2 * padding + (side ? Math.max(iconArea, contentWidth) : iconArea + contentWidth);
        int iconRow = side && !icons.isEmpty() ? 19 : 0;
        int height = Math.max(icons.isEmpty() ? 20 : 26, 10 + iconRow + lines.size() * mc.font.lineHeight);
        int center = host.getGuiLeft() + host.getXSize() / 2;
        int x = side ? host.getGuiLeft() - width - 3 : Math.max(3, Math.min(center - width / 2, screen.width - width - 3));
        int y = Math.max(0, Math.min(bottom, screen.height - height - 3));
        if (canvas == null || !canvas.matches(gfx, 1, screen.width, screen.height))
            canvas = new PlanGraphics(gfx, 1, screen.width, screen.height);
        canvas.draw(gfx, g -> {
            g.pose().translate(0, 0, 90);
            HostSkin.frame(g, x, y, width, height);
            g.fill(x + 3, y + 4, x + 5, y + height - 4, (success ? Color.READY : Color.WARNING).value());
            int tx = x + (side ? (width - iconArea) / 2 : padding);
            for (Icon icon : icons) {
                int iy = side ? y + 5 : y + height / 2 - 8;
                g.renderItem(icon.stack(), tx, iy);
                if (icon.label() != null) g.renderItemDecorations(mc.font, icon.stack(), tx, iy, icon.label());
                tx += 22;
            }
            int ty = y + (height + iconRow - lines.size() * mc.font.lineHeight) / 2;
            for (var line : lines) {
                g.drawString(mc.font, line, x + padding + (side ? 0 : iconArea), ty, Color.TEXT.value(), false);
                ty += mc.font.lineHeight;
            }
        });
    }

    private static PlanGraphics canvas;
}
