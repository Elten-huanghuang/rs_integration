package com.huanghuang.rsintegration.feature.restock.client;

import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.mojang.blaze3d.systems.RenderSystem;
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
        ENCHANTING(20, 11, 14),
        REFORGING(22, 12, 12),
        VILLAGER(20, 12, 14);

        private final int iconWidth;
        private final int iconInset;
        private final int textInset;

        BannerStyle(int iconWidth, int iconInset, int textInset) {
            this.iconWidth = iconWidth;
            this.iconInset = iconInset;
            this.textInset = textInset;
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
        int width = Math.max(180, mc.font.width(message) + 24 + iconArea);
        int x = (screen.width - width) / 2;
        int y = 8;
        gfx.pose().pushPose();
        gfx.pose().translate(0, 0, 1000);
        RenderSystem.disableDepthTest();
        gfx.fill(x - 1, y - 1, x + width + 1, y + 29, 0xFF000000);
        gfx.fill(x, y, x + width, y + 28, success ? 0xE0185A35 : 0xE08A321F);
        gfx.fill(x, y, x + 4, y + 28, success ? 0xFF55FF88 : 0xFFFFB04A);
        int tx = x + style.iconInset;
        for (Icon icon : icons) {
            gfx.renderItem(icon.stack(), tx, y + 6);
            if (icon.label() != null) {
                gfx.renderItemDecorations(mc.font, icon.stack(), tx, y + 6, icon.label());
            }
            tx += style.iconWidth;
        }
        gfx.drawString(mc.font, message, x + style.textInset + iconArea, y + 10, 0xFFFFFFFF, true);
        RenderSystem.enableDepthTest();
        gfx.pose().popPose();
    }
}
