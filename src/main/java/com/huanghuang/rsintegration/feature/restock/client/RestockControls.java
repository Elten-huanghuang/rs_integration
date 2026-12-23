package com.huanghuang.rsintegration.feature.restock.client;

import com.huanghuang.rsintegration.client.ui.HostSkin;
import com.huanghuang.rsintegration.client.ui.UiRect;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.ScreenEvent;

import java.util.List;
import java.util.Set;

/** 单材料容器的按钮靠近材料槽所在侧，绘制、点击和配方浏览器避让使用同一布局。 */
public final class RestockControls {
    private static final Set<String> REFORGING = Set.of(
            "dev.shadowsoffire.apotheosis.adventure.affix.reforging.ReforgingScreen",
            "com.ianm1647.ancientreforging.screen.AncientReforgingScreen");
    private static final int SIZE = 18;
    private static final int GAP = 2;
    private static final int HEIGHT = SIZE * 2 + GAP;

    private RestockControls() {}

    public static boolean isReforging(Screen screen) {
        return REFORGING.contains(screen.getClass().getName());
    }

    private record Layout(int slot, UiRect area) {
        UiRect refill() { return area.top(SIZE); }
        UiRect takeBack() { return area.bottom(SIZE); }
    }

    private static Layout layout(AbstractContainerScreen<?> host) {
        int slot = host instanceof EnchantmentScreen ? 1 : isReforging(host) ? 2 : -1;
        if (slot < 0 || host.getMenu().slots.size() <= slot || host.height < HEIGHT) return null;
        var input = host.getMenu().getSlot(slot);
        int left = host.getGuiLeft() - SIZE - GAP;
        int right = host.getGuiLeft() + host.getXSize() + GAP;
        boolean fitsRight = right + SIZE <= host.width;
        if (left < 0 && !fitsRight) return null;
        int x = left < 0 || (fitsRight && input.x + 8 >= host.getXSize() / 2) ? right : left;
        int y = Math.max(0, Math.min(host.height - HEIGHT, host.getGuiTop() + input.y + 8 - HEIGHT / 2));
        return new Layout(slot, new UiRect(x, y, SIZE, HEIGHT));
    }

    public static Rect2i extraArea(Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?> host)) return null;
        Layout layout = layout(host);
        if (layout == null) return null;
        UiRect area = layout.area();
        return new Rect2i(area.x(), area.y(), area.w(), area.h());
    }

    public static void click(ScreenEvent.MouseButtonPressed.Pre event, ItemStack material, Runnable request) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> host)) return;
        Layout layout = layout(host);
        double mx = event.getMouseX(), my = event.getMouseY();
        if (layout == null || !layout.area().contains(mx, my)) return;
        // 位于容器外，手持物品点击禁用按钮或间隙也不能丢物。
        event.setCanceled(true);
        Minecraft mc = Minecraft.getInstance();
        var menu = host.getMenu();
        if (event.getButton() != 0 || mc.player == null || mc.gameMode == null
                || mc.player.containerMenu != menu || !menu.getCarried().isEmpty()) return;
        var input = menu.getSlot(layout.slot());
        if (layout.refill().contains(mx, my) && canRefill(host, layout, material)) {
            request.run();
        } else if (layout.takeBack().contains(mx, my) && input.hasItem() && input.mayPickup(mc.player)) {
            mc.gameMode.handleInventoryMouseClick(menu.containerId, layout.slot(), 0, ClickType.QUICK_MOVE, mc.player);
        }
    }

    private static boolean canRefill(AbstractContainerScreen<?> host, Layout layout, ItemStack material) {
        var input = host.getMenu().getSlot(layout.slot());
        return input.mayPlace(material) && (!input.hasItem() || ItemStack.isSameItemSameTags(input.getItem(), material))
                && input.getItem().getCount() < Math.min(input.getMaxStackSize(material), material.getMaxStackSize());
    }

    public static void draw(ScreenEvent.Render.Post event, ItemStack material) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> host)) return;
        Layout layout = layout(host);
        if (layout == null) return;
        GuiGraphics g = event.getGuiGraphics();
        var input = host.getMenu().getSlot(layout.slot());
        int mx = event.getMouseX(), my = event.getMouseY();
        boolean refill = layout.refill().contains(mx, my);
        boolean takeBack = layout.takeBack().contains(mx, my);
        boolean free = host.getMenu().getCarried().isEmpty();
        drawRefill(g, layout.refill(), refill, free && canRefill(host, layout, material));
        drawReturn(g, layout.takeBack(), takeBack, free && input.hasItem());
        if (!free || !(refill || takeBack)) return;
        int limit = Math.min(input.getMaxStackSize(material), material.getMaxStackSize());
        Component count = material.getHoverName().copy().append("  " + input.getItem().getCount() + "/" + limit);
        List<Component> tip = refill
                ? List.of(count, Component.translatable(host instanceof EnchantmentScreen
                        ? "rsi.restock.storage" : "rsi.restock.source"), Component.translatable("rsi.restock.refill").append("  [Space]"))
                : List.of(count, Component.translatable("rsi.restock.clear"));
        g.renderComponentTooltip(Minecraft.getInstance().font, tip, mx, my);
    }

    public static void drawRefill(GuiGraphics g, UiRect r, boolean hover, boolean enabled) {
        HostSkin.button(g, r.x(), r.y(), r.w(), r.h(), hover, enabled);
        int color = HostSkin.buttonText(enabled);
        UiRect icon = r.inset(4);
        g.fill(icon.x() + 4, icon.y(), icon.x() + 6, icon.bottom(), color);
        g.fill(icon.x(), icon.y() + 4, icon.right(), icon.y() + 6, color);
    }

    public static void drawReturn(GuiGraphics g, UiRect r, boolean hover, boolean enabled) {
        HostSkin.button(g, r.x(), r.y(), r.w(), r.h(), hover, enabled);
        int color = HostSkin.buttonText(enabled);
        UiRect icon = r.inset(4);
        g.fill(icon.x() + 4, icon.y(), icon.x() + 6, icon.y() + 7, color);
        for (int i = 0; i < 4; i++) {
            g.fill(icon.x() + 1 + i, icon.y() + 3 + i, icon.right() - 1 - i, icon.y() + 4 + i, color);
        }
        g.fill(icon.x(), icon.bottom() - 2, icon.right(), icon.bottom(), color);
    }
}
