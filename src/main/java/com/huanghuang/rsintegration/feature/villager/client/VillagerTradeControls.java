package com.huanghuang.rsintegration.feature.villager.client;

import com.huanghuang.rsintegration.client.ui.HostSkin;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.feature.restock.client.RestockControls;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraftforge.client.event.ScreenEvent;

import java.util.List;

/** 两侧小按钮与付款槽对齐，自动交易放在物品栏标题右侧。 */
final class VillagerTradeControls {
    enum Action {
        REFILL(new UiRect(111, 36, 18, 18)),
        RETURN(new UiRect(246, 36, 18, 18)),
        AUTO(new UiRect(166, 64, 103, 16));

        private final UiRect bounds;

        Action(UiRect bounds) {
            this.bounds = bounds;
        }
    }

    private static final Component START = Component.translatable("rsi.restock.auto_start");
    private static final Component STOP = Component.translatable("rsi.restock.auto_stop");
    private static final Component SOLD = Component.translatable("rsi.villager.restock.sold");

    private VillagerTradeControls() {}

    static Action at(MerchantScreen screen, double mx, double my) {
        for (Action action : Action.values()) {
            if (action.bounds.contains(mx - screen.getGuiLeft(), my - screen.getGuiTop())) return action;
        }
        return null;
    }

    static void draw(ScreenEvent.Render.Post event, MerchantScreen screen, MerchantOffer offer,
                     boolean running, boolean pending) {
        GuiGraphics g = event.getGuiGraphics();
        var menu = screen.getMenu();
        boolean emptyHand = menu.getCarried().isEmpty();
        boolean available = emptyHand && !pending && !offer.isOutOfStock();
        boolean canReturn = emptyHand && !pending && (menu.getSlot(0).hasItem() || menu.getSlot(1).hasItem());
        int remaining = Math.max(0, offer.getMaxUses() - offer.getUses());
        Action hover = at(screen, event.getMouseX(), event.getMouseY());
        g.pose().pushPose();
        g.pose().translate(screen.getGuiLeft(), screen.getGuiTop(), 70);
        try {
            RestockControls.drawRefill(g, Action.REFILL.bounds, hover == Action.REFILL, available && !running);
            RestockControls.drawReturn(g, Action.RETURN.bounds, hover == Action.RETURN, canReturn);
            UiRect auto = Action.AUTO.bounds;
            HostSkin.button(g, auto.x(), auto.y(), auto.w(), auto.h(), hover == Action.AUTO, running || available);
            int text = HostSkin.buttonText(running || available);
            var font = Minecraft.getInstance().font;
            Component title = running ? STOP : offer.isOutOfStock() ? SOLD : START;
            String count = remaining + "/" + offer.getMaxUses();
            int width = Math.min(39, font.width(count) + 6);
            UiDraw.centeredText(g, font, title.getString(), auto.trimRight(width), text);
            UiDraw.centeredText(g, font, count, auto.right(width), text);
            if (running) {
                int progress = (int) ((long) (auto.w() - 4) * remaining / Math.max(1, offer.getMaxUses()));
                g.fill(auto.x() + 2, auto.bottom() - 2, auto.x() + 2 + progress, auto.bottom() - 1, Color.READY.value());
            }
        } finally {
            g.pose().popPose();
        }
        if (hover == null || !emptyHand) return;
        List<Component> tip = switch (hover) {
            case REFILL -> List.of(Component.translatable("rsi.restock.refill").append("  [Space]"),
                    Component.translatable("rsi.restock.source"));
            case RETURN -> List.of(Component.translatable("rsi.villager.restock.return"));
            case AUTO -> List.of(Component.translatable("rsi.villager.restock.remaining", remaining),
                    running ? STOP : offer.isOutOfStock() ? SOLD : Component.translatable("rsi.restock.auto_hint"));
        };
        g.renderComponentTooltip(Minecraft.getInstance().font, tip, event.getMouseX(), event.getMouseY());
    }

}
