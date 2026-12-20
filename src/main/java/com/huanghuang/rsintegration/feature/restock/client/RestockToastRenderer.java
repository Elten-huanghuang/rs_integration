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

/** Shared HUD banner, sound feedback, and recipe-browser bookmarking for menu restock features. */
@OnlyIn(Dist.CLIENT)
public final class RestockToastRenderer {
    public record Icon(ItemStack stack, @Nullable String label) {}

    public enum BannerStyle {
        ENCHANTING(20),
        REFORGING(22),
        VILLAGER(20);

        private final int iconWidth;
        BannerStyle(int iconWidth) {
            this.iconWidth = iconWidth;
        }
    }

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

    public static void renderBanner(GuiGraphics gfx, Screen screen, Component message,
                                    boolean success, List<Icon> icons, BannerStyle style) {
        Minecraft mc = Minecraft.getInstance();
        int iconArea = icons.size() * style.iconWidth;
        int width = screen instanceof AbstractContainerScreen<?> host
                ? host.getXSize() : Math.min(240, screen.width - 10);
        int x = screen instanceof AbstractContainerScreen<?> host
                ? host.getGuiLeft() : (screen.width - width) / 2;
        // Legacy translations embed bright colours that become unreadable on light frames.
        int padding = 8;
        int textWidth = Math.max(1, width - 2 * padding - iconArea);
        String plain = ChatFormatting.stripFormatting(message.getString());
        // Prefer a clause break so the count and its unit stay together on compact menus.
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
        int height = Math.max(30, 12 + lines.size() * mc.font.lineHeight);
        int bottom = screen instanceof AbstractContainerScreen<?> menu
                ? menu.getGuiTop() + menu.getYSize() + 3 : screen.height - height - 5;
        int y = Math.min(bottom, screen.height - height - 3);
        if (canvas == null || !canvas.matches(gfx, 1, screen.width, screen.height))
            canvas = new PlanGraphics(gfx, 1, screen.width, screen.height);
        canvas.draw(gfx, g -> {
            g.pose().translate(0, 0, 90);
            int textColor = success ? Color.TEXT.value() : Color.WARNING.value();
            HostSkin.frame(g, x, y, width, height);
            int tx = x + padding;
            for (Icon icon : icons) {
                int iy = y + height / 2 - 8;
                g.renderItem(icon.stack(), tx, iy);
                if (icon.label() != null) g.renderItemDecorations(mc.font, icon.stack(), tx, iy, icon.label());
                tx += style.iconWidth;
            }
            int ty = y + (height - lines.size() * mc.font.lineHeight) / 2;
            for (var line : lines) {
                g.drawString(mc.font, line, x + padding + iconArea, ty, textColor, false);
                ty += mc.font.lineHeight;
            }
        });
    }

    private static PlanGraphics canvas;
}
