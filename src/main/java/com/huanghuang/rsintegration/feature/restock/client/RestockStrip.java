package com.huanghuang.rsintegration.feature.restock.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.client.ui.HostSkin;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraftforge.client.event.ScreenEvent;

/** Occupies only free space above the host. Keep native slots, offer list and JEI input intact. */
public final class RestockStrip {
    private static final Component CLEAR = Component.translatable("rsi.restock.clear");
    private static final Component REFILL = Component.translatable("rsi.restock.refill");
    private static final Component TRADE = Component.translatable("rsi.restock.trade");
    private static final Component SOURCE = Component.translatable("rsi.restock.source");
    private static final Component STORAGE = Component.translatable("rsi.restock.storage");
    private static final int HEIGHT = 30;
    private static PlanGraphics canvas;

    private RestockStrip() {}

    private record Box(float scale, int x, int y, int w) {
        int action(double mx, double my) {
            double u = mx / scale - x, v = my / scale - y;
            if (u < 0 || u >= w || v < 0 || v >= HEIGHT) return -1;
            if (v < 5 || v >= 25) return 0;
            if (u >= w - 45 && u < w - 5) return 2;
            return u >= w - 88 && u < w - 48 ? 1 : 0;
        }
    }

    private static Box box(AbstractContainerScreen<?> host) {
        // Match vanilla's GUI units exactly, shrinking only for short modded hosts.
        float scale = Math.min(1, (host.getGuiTop() - 6f) / HEIGHT);
        if (scale <= 0 || scale * Minecraft.getInstance().getWindow().getGuiScale() < .96) return null;
        int x = Math.round(host.getGuiLeft() / scale);
        int right = Math.round((host.getGuiLeft() + host.getXSize()) / scale);
        return new Box(scale, x, Math.round((host.getGuiTop() - 3) / scale) - HEIGHT, right - x);
    }

    public static void click(ScreenEvent.MouseButtonPressed.Pre event, int slot, boolean ready, Runnable request) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> host)) return;
        Box box = box(host);
        if (box == null) return;
        int action = box.action(event.getMouseX(), event.getMouseY());
        if (action < 0) return;
        event.setCanceled(true);
        Minecraft mc = Minecraft.getInstance();
        var menu = host.getMenu();
        if (menu.slots.size() <= slot || event.getButton() != 0 || mc.player == null || mc.gameMode == null ||
                mc.player.containerMenu != menu || !menu.getCarried().isEmpty()) return;
        if (action == 2 && ready) request.run();
        if (action == 1) {
            for (int i = slot; i <= (slot == 0 ? 1 : slot); i++) {
                if (menu.getSlot(i).hasItem() && menu.getSlot(i).mayPickup(mc.player)) {
                    mc.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, ClickType.QUICK_MOVE, mc.player);
                }
            }
        }
    }

    public static void draw(ScreenEvent.Render.Post event, int slot, ItemStack material, MerchantOffer offer) {
        if (event.getScreen() instanceof AbstractContainerScreen<?> host)
            draw(event.getGuiGraphics(), host, event.getMouseX(), event.getMouseY(), slot, material, offer);
    }

    public static void draw(GuiGraphics source, AbstractContainerScreen<?> host, int mx, int my,
                            int slot, ItemStack material, MerchantOffer offer) {
        Box box = box(host);
        if (box == null || host.getMenu().slots.size() <= slot) return;
        int w = Math.round(host.width / box.scale), h = Math.round(host.height / box.scale);
        if (canvas == null || !canvas.matches(source, box.scale, w, h))
            canvas = new PlanGraphics(source, box.scale, w, h);
        int hover = box.action(mx, my);
        canvas.draw(source, g -> {
            var font = Minecraft.getInstance().font;
            int x = box.x, y = box.y, end = x + box.w, row = y + 5;
            // Outside the menu: leave 200 units for item decorations below vanilla tooltips (+400).
            g.pose().translate(0, 0, 70);
            HostSkin.frame(g, x, y, box.w, HEIGHT);
            boolean trade = slot == 0;
            boolean ready = !trade || offer != null;
            var menu = host.getMenu();
            boolean occupied = menu.getSlot(slot).hasItem() || (trade && menu.getSlot(1).hasItem());
            int muted = Color.MUTED.value();
            if (offer != null) {
                int pos = ingredient(g, x + 6, row, material);
                ItemStack other = offer.getCostB();
                // Fixed slot pitch keeps symbols centred even when a discount changes digit count.
                if (!other.isEmpty()) {
                    g.fill(pos + 6, row + 9, pos + 14, row + 11, muted);
                    g.fill(pos + 9, row + 6, pos + 11, row + 14, muted);
                    pos = ingredient(g, pos + 20, row, other);
                }
                int ax = pos + 6;
                g.fill(ax, row + 9, ax + 16, row + 11, muted);
                for (int i = 1; i <= 4; i++) {
                    g.fill(ax + 13 - i, row + 9 - i, ax + 16 - i, row + 10 - i, muted);
                    g.fill(ax + 13 - i, row + 10 + i, ax + 16 - i, row + 11 + i, muted);
                }
                ingredient(g, pos + 28, row, offer.getResult());
            } else if (trade) {
                g.drawString(font, TRADE.getString(), x + 8, row + 6, muted, false);
            } else {
                var input = menu.getSlot(slot);
                int count = input.getItem().getCount();
                int cap = Math.max(1, Math.min(input.getMaxStackSize(material), material.getMaxStackSize()));
                HostSkin.slot(g, x + 6, row + 1);
                g.renderItem(material, x + 7, row + 2);
                g.drawString(font, count + " / " + cap, x + 29, row + 2, Color.TEXT.value(), false);
                g.fill(x + 29, row + 15, x + 82, row + 17, Color.BORDER.value());
                g.fill(x + 29, row + 15, x + 29 + Math.min(53, 53 * count / cap), row + 17, Color.READY.value());
            }
            HostSkin.button(g, end - 88, row, 40, 20, hover == 1, occupied);
            centered(g, CLEAR.getString(), end - 88, row, 40, HostSkin.buttonText(occupied));
            HostSkin.button(g, end - 45, row, 40, 20, hover == 2, ready);
            centered(g, REFILL.getString(), end - 45, row, 40, HostSkin.buttonText(ready));
        });
        if (hover >= 0 && host.getMenu().getCarried().isEmpty()) {
            var tip = new java.util.ArrayList<Component>(4);
            if (slot == 0 && offer == null) {
                tip.add(TRADE);
            } else {
                tip.add(material.getHoverName());
                if (offer != null && !offer.getCostB().isEmpty()) tip.add(offer.getCostB().getHoverName());
                tip.add(slot == 1 ? STORAGE : SOURCE);
                tip.add(REFILL.copy().append("  [Space]"));
            }
            source.renderComponentTooltip(Minecraft.getInstance().font, tip, mx, my);
        }
    }

    private static void centered(GuiGraphics g, String label, int x, int y, int w, int color) {
        var font = Minecraft.getInstance().font;
        String title = UiDraw.ellipsize(font, label, w - 4);
        g.drawString(font, title, x + (w - font.width(title)) / 2, y + 6, color, false);
    }

    private static int ingredient(GuiGraphics g, int x, int y, ItemStack item) {
        HostSkin.slot(g, x, y + 1);
        g.renderItem(item, x + 1, y + 2);
        g.renderItemDecorations(Minecraft.getInstance().font, item, x + 1, y + 2);
        return x + 18;
    }
}
