package com.huanghuang.rsintegration.feature.villager.client;

import com.huanghuang.rsintegration.client.ui.HostSkin;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraftforge.client.event.ScreenEvent;

import java.util.List;

/** 物品栏标题右侧只显示自动交易按钮。 */
final class VillagerTradeControls {
    private static final UiRect AUTO = new UiRect(166, 64, 103, 16);
    private static final Component START = Component.translatable("rsi.restock.auto_start");
    private static final Component STOP = Component.translatable("rsi.restock.auto_stop");
    private static final Component SOLD = Component.translatable("rsi.villager.restock.sold");

    private VillagerTradeControls() {}

    static boolean contains(MerchantScreen screen, double mx, double my) {
        return AUTO.contains(mx - screen.getGuiLeft(), my - screen.getGuiTop());
    }

    static void draw(ScreenEvent.Render.Post event, MerchantScreen screen, MerchantOffer offer,
                     boolean running, boolean pending) {
        GuiGraphics g = event.getGuiGraphics();
        boolean emptyHand = screen.getMenu().getCarried().isEmpty();
        boolean enabled = running || (emptyHand && !pending && !offer.isOutOfStock());
        int remaining = Math.max(0, offer.getMaxUses() - offer.getUses());
        boolean hover = contains(screen, event.getMouseX(), event.getMouseY());
        g.pose().pushPose();
        g.pose().translate(screen.getGuiLeft(), screen.getGuiTop(), 70);
        try {
            HostSkin.button(g, AUTO.x(), AUTO.y(), AUTO.w(), AUTO.h(), hover, enabled);
            var font = Minecraft.getInstance().font;
            Component title = running ? STOP : offer.isOutOfStock() ? SOLD : START;
            String label = title.getString() + "  " + remaining + "/" + offer.getMaxUses();
            // 大额交易或宽字体优先保留操作名，悬停提示仍显示完整余量。
            int space = AUTO.w() - 8;
            if (font.width(label) > space) label = UiDraw.ellipsize(font, title.getString(), space);
            g.drawCenteredString(font, label, AUTO.x() + AUTO.w() / 2,
                    AUTO.y() + (AUTO.h() - 8) / 2, HostSkin.buttonText(enabled));
        } finally {
            g.pose().popPose();
        }
        if (!hover || !emptyHand) return;
        List<Component> tip = List.of(Component.translatable("rsi.villager.restock.remaining", remaining),
                running ? STOP : offer.isOutOfStock() ? SOLD : Component.translatable("rsi.restock.auto_hint"));
        g.renderComponentTooltip(Minecraft.getInstance().font, tip, event.getMouseX(), event.getMouseY());
    }

}
