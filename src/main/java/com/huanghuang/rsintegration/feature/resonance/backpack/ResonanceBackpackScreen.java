package com.huanghuang.rsintegration.feature.resonance.backpack;

import com.huanghuang.rsintegration.client.ui.ResonanceCanvas;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.HostSkin;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

public class ResonanceBackpackScreen extends AbstractContainerScreen<ResonanceBackpackContainer> {
    private final ResonanceCanvas view = new ResonanceCanvas();

    public ResonanceBackpackScreen(ResonanceBackpackContainer menu, Inventory playerInv, Component title) {
        super(menu, playerInv, title);
        imageWidth = menu.classicGrid ? 176 + ResonanceBackpackContainer.CLASSIC_COLUMN : 458;
        imageHeight = menu.classicGrid ? 136 : 194;
    }

    @Override
    protected void init() {
        super.init();
        view.resize(width, height, imageWidth, imageHeight);
        leftPos = (view.width() - imageWidth) / 2;
        topPos = (view.height() - imageHeight) / 2;
    }

    @Override
    public void render(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
        renderBackground(gfx);
        var canvas = view.graphics(gfx);
        canvas.draw(gfx, g -> super.render(g, canvas.hover(mouseX, true), canvas.hover(mouseY, false), partialTick));
        // Tooltips use vanilla coordinates, including overlays from other mods.
        renderTooltip(gfx, mouseX, mouseY);
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        int x = leftPos, y = topPos;
        PlanSurface.frame(g, x, y, imageWidth, imageHeight, Color.PANEL.value(), Color.NODE_BORDER.value());
        PlanControlIcon.BAG.paint(g, x + 18, y + 15, 13, Color.ACCENT.value());
        PlanSurface.strong(g, font, title.getString(), x + 31, y + 11, Color.TEXT.value());
        String capacity = menu.getStoredCount() + " / " + menu.getCapacity();
        g.drawString(font, capacity, x + imageWidth - 14 - font.width(capacity), y + 11, Color.ACCENT.value(), false);
        if (!menu.classicGrid) g.fill(x + 1, y + 30, x + imageWidth - 1, y + 170, Color.BACKGROUND.value());
        drawGrid(g, 0, Component.translatable("item.rs_integration.resonance_storage_disk"), PlanControlIcon.STORAGE);
        drawGrid(g, 1, playerInventoryTitle, PlanControlIcon.BOX);
        String keys = Component.translatable("rsi.resonance_backpack.controls").getString();
        g.drawString(font, UiDraw.ellipsize(font, keys, imageWidth - 28), x + 14, y + imageHeight - 16, Color.MUTED.value(), false);
    }

    private void drawGrid(GuiGraphics g, int side, Component heading, PlanControlIcon icon) {
        if (menu.classicGrid) {
            int x = leftPos + 8 + side * ResonanceBackpackContainer.CLASSIC_COLUMN;
            int used = 0;
            for (int i = 0; i < 36; i++) {
                var slot = menu.getSlot(side * 36 + i);
                if (slot.hasItem()) used++;
                HostSkin.slot(g, leftPos + slot.x - 1, topPos + slot.y - 1);
            }
            String total = used + " / 36";
            g.drawString(font, UiDraw.ellipsize(font, heading.getString(), 153 - font.width(total)), x, topPos + 27, 0xFF404040, false);
            g.drawString(font, total, x + 160 - font.width(total), topPos + 27, 0xFF404040, false);
            return;
        }
        int x = leftPos + 10 + side * ResonanceBackpackContainer.COLUMN_WIDTH;
        int y = topPos + 38;
        PlanSurface.card(g, x, y, 212, 124, Color.PANEL.value(), Color.BORDER.value(), false);
        icon.paint(g, x + 15, y + 13, 11, Color.ACCENT.value());
        PlanSurface.strong(g, font, UiDraw.ellipsize(font, heading.getString(), 128), x + 26, y + 9, Color.TEXT.value());
        int used = 0;
        int regular = Color.SURFACE.value(), hotbar = Color.SELECTED.value();
        int edge = Color.BORDER.value(), highlight = Color.ACTIVE_BORDER.value();
        for (int i = 0; i < 36; i++) {
            var slot = menu.getSlot(side * 36 + i);
            if (slot.hasItem()) used++;
            PlanSurface.button(g, leftPos + slot.x - 2, topPos + slot.y - 2, 20, 20,
                    i >= 27 ? hotbar : regular, i >= 27 ? highlight : edge);
        }
        String total = used + " / 36";
        g.drawString(font, total, x + 201 - font.width(total), y + 9, Color.MUTED.value(), false);
    }

    @Override protected void renderLabels(GuiGraphics gfx, int x, int y) { }

    @Override public boolean mouseClicked(double x, double y, int button) {
        return super.mouseClicked(view.x(x), view.y(y), button);
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        return super.mouseReleased(view.x(x), view.y(y), button);
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return super.mouseDragged(view.x(x), view.y(y), button, dx / view.scale(), dy / view.scale());
    }

    @Override public int getGuiLeft() { return Math.round(leftPos * view.scale()); }
    @Override public int getGuiTop() { return Math.round(topPos * view.scale()); }
    @Override public int getXSize() { return Math.round(imageWidth * view.scale()); }
    @Override public int getYSize() { return Math.round(imageHeight * view.scale()); }
}
