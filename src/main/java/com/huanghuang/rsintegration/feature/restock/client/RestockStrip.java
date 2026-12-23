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

import java.util.ArrayList;

/** 仅占用宿主上方的空白区，避开原版槽位、交易列表和 JEI 输入区。 */
public final class RestockStrip {
    private static final Component CLEAR = Component.translatable("rsi.restock.clear");
    private static final Component REFILL = Component.translatable("rsi.restock.refill");
    private static final Component SOURCE = Component.translatable("rsi.restock.source");
    private static final Component STORAGE = Component.translatable("rsi.restock.storage");
    private static final Component START = Component.translatable("rsi.restock.auto_start");
    private static final Component STOP = Component.translatable("rsi.restock.auto_stop");
    private static final Component AUTO_HINT = Component.translatable("rsi.restock.auto_hint");
    private static final int HEIGHT = 30;
    private static PlanGraphics canvas;

    private RestockStrip() {}

    private record Box(float scale, int x, int y, int w) {
        int action(double mx, double my) {
            double u = mx / scale - x, v = my / scale - y;
            if (u < 0 || u >= w || v < 0 || v >= HEIGHT) return -1;
            if (v < 5 || v >= 25) return 0;
            if (w > 134 && u >= w - 102 && u < w - 48) return 2;
            return u >= w - 45 && u < w - 5 ? 1 : 0;
        }
    }

    private static Box box(AbstractContainerScreen<?> host, MerchantOffer offer) {
        // 沿用原版 GUI 单位，仅在宿主高度不足时收缩。
        float scale = Math.min(1, (host.getGuiTop() - 6f) / HEIGHT);
        if (scale <= 0 || scale * Minecraft.getInstance().getWindow().getGuiScale() < .96) return null;
        int width = offer == null ? 134 : offer.getCostB().isEmpty() ? 177 : 215;
        int x = Math.round((host.getGuiLeft() + host.getXSize() / 2f) / scale - width / 2f);
        return new Box(scale, x, Math.round((host.getGuiTop() - 3) / scale) - HEIGHT, width);
    }

    public static boolean click(ScreenEvent.MouseButtonPressed.Pre event, int slot, MerchantOffer offer) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> host)) return false;
        if (slot == 0 && offer == null) return false;
        Box box = box(host, offer);
        if (box == null) return false;
        int action = box.action(event.getMouseX(), event.getMouseY());
        if (action < 0) return false;
        event.setCanceled(true);
        Minecraft mc = Minecraft.getInstance();
        var menu = host.getMenu();
        if (menu.slots.size() <= slot || event.getButton() != 0 || mc.player == null || mc.gameMode == null ||
                mc.player.containerMenu != menu || !menu.getCarried().isEmpty()) return false;
        if (action == 2) return true;
        if (action == 1) {
            for (int i = slot; i <= (slot == 0 ? 1 : slot); i++) {
                if (menu.getSlot(i).hasItem() && menu.getSlot(i).mayPickup(mc.player)) {
                    mc.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, ClickType.QUICK_MOVE, mc.player);
                }
            }
        }
        return false;
    }

    public static void draw(ScreenEvent.Render.Post event, int slot, ItemStack material, MerchantOffer offer) {
        draw(event, slot, material, offer, false);
    }

    public static void draw(ScreenEvent.Render.Post event, int slot, ItemStack material, MerchantOffer offer, boolean running) {
        if (event.getScreen() instanceof AbstractContainerScreen<?> host)
            draw(event.getGuiGraphics(), host, event.getMouseX(), event.getMouseY(), slot, material, offer, running);
    }

    public static void draw(GuiGraphics source, AbstractContainerScreen<?> host, int mx, int my,
                            int slot, ItemStack material, MerchantOffer offer) {
        draw(source, host, mx, my, slot, material, offer, false);
    }

    private static void draw(GuiGraphics source, AbstractContainerScreen<?> host, int mx, int my,
                             int slot, ItemStack material, MerchantOffer offer, boolean running) {
        if (slot == 0 && offer == null) return;
        Box box = box(host, offer);
        if (box == null || host.getMenu().slots.size() <= slot) return;
        int w = Math.round(host.width / box.scale), h = Math.round(host.height / box.scale);
        if (canvas == null || !canvas.matches(source, box.scale, w, h))
            canvas = new PlanGraphics(source, box.scale, w, h);
        int hover = box.action(mx, my);
        canvas.draw(source, g -> {
            var font = Minecraft.getInstance().font;
            int x = box.x, y = box.y, end = x + box.w, row = y + 5;
            // 容器外的物品装饰需预留 200 层，同时低于原版提示框（+400）。
            g.pose().translate(0, 0, 70);
            HostSkin.frame(g, x, y, box.w, HEIGHT);
            boolean trade = slot == 0;
            var menu = host.getMenu();
            boolean occupied = menu.getSlot(slot).hasItem() || (trade && menu.getSlot(1).hasItem());
            int muted = Color.MUTED.value();
            if (offer != null) {
                int pos = ingredient(g, x + 6, row, material);
                ItemStack other = offer.getCostB();
                // 使用固定槽距，折扣导致位数变化时符号仍然居中。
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
                boolean enabled = running || !offer.isOutOfStock();
                HostSkin.button(g, end - 102, row, 54, 20, hover == 2, enabled);
                centered(g, (running ? STOP : START).getString(), end - 102, row, 54, HostSkin.buttonText(enabled));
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
            HostSkin.button(g, end - 45, row, 40, 20, hover == 1, occupied);
            centered(g, CLEAR.getString(), end - 45, row, 40, HostSkin.buttonText(occupied));
        });
        if (hover >= 0 && host.getMenu().getCarried().isEmpty()) {
            var tip = new ArrayList<Component>(4);
            if (hover == 2) {
                tip.add(running ? STOP : START);
                tip.add(AUTO_HINT);
            } else if (hover == 1) {
                tip.add(CLEAR);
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
