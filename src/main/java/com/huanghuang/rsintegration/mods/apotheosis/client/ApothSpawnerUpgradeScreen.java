package com.huanghuang.rsintegration.mods.apotheosis.client;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ThemedPopupScreen;
import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.mods.apotheosis.model.ApothSpawnerModels.Entry;
import com.huanghuang.rsintegration.mods.apotheosis.model.ApothSpawnerStatePacket;
import com.huanghuang.rsintegration.mods.apotheosis.network.ApothSpawnerExecutePacket;
import com.huanghuang.rsintegration.mods.apotheosis.network.ApothSpawnerRefreshPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 神化刷怪笼远程升级弹窗，使用独立主题与控制中心控件。 */
@OnlyIn(Dist.CLIENT)
public final class ApothSpawnerUpgradeScreen extends ThemedPopupScreen {
    private int rowHeight = 26;
    private int summaryWidth;
    private final UiScroll summaryScroll = new UiScroll();
    private FlatButton clear;
    private final ItemStack cage = new ItemStack(Items.SPAWNER);
    private static final int ROW_GAP = 3;

    private enum View { UPGRADES, MATERIALS }

    private final ResourceLocation dimension;
    private final BlockPos pos;
    private List<Entry> entries;
    private final Map<ResourceLocation, Integer> selected = new HashMap<>();
    private View view = View.UPGRADES;
    private final ListScrollState scroll = new ListScrollState();
    private ListScrollBar scrollBar;
    private String message;
    private ResourceLocation draggingSlider;

    private UiRect list = UiRect.EMPTY;
    private int visibleRows;
    private int sliderX;
    private int sliderW;
    private FlatButton upgradesTab;
    private FlatButton materialsTab;
    private FlatButton executeButton;

    private ApothSpawnerUpgradeScreen(ApothSpawnerStatePacket packet) {
        super(Component.translatable("rsi.apotheosis.spawner.title"), UiBackgroundTarget.APOTH_SPAWNER, 620, 414);
        this.dimension = packet.dimension();
        this.pos = packet.pos();
        this.entries = packet.entries();
        this.message = packet.message();
        // 默认不自动勾选，避免展示可达上限时隐式安排全部改造执行。
    }

    public static void accept(ApothSpawnerStatePacket packet) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof ApothSpawnerUpgradeScreen screen
                && screen.dimension.equals(packet.dimension()) && screen.pos.equals(packet.pos())) {
            screen.entries = packet.entries();
            screen.message = packet.message();
            screen.selected.keySet().removeIf(id -> screen.entries.stream()
                    .noneMatch(e -> e.recipeId().equals(id) && selectable(e)));
            screen.selected.replaceAll((id, amount) -> Math.min(amount, screen.entries.stream()
                    .filter(e -> e.recipeId().equals(id)).mapToInt(Entry::applications).findFirst().orElse(0)));
            screen.draggingSlider = null;
            screen.summaryScroll.endDrag();
            screen.updateScrollRange();
            screen.updateButtonStates();
            return;
        }
        mc.setScreen(new ApothSpawnerUpgradeScreen(packet));
    }

    @Override
    protected void initPopup() {
        summaryScroll.endDrag();
        rowHeight = panel.h() < 300 ? 26 : 31;
        summaryWidth = panel.w() >= 446 ? panel.w() * 29 / 100 : 0;
        int listY = panel.y() + HEADER_H + 30;
        int listHeight = Math.max(0, panel.bottom() - FOOTER_H - listY - 6);
        visibleRows = (listHeight + ROW_GAP) / rowHeight;
        list = new UiRect(panel.x() + 10, listY, panel.w() - 20 - summaryWidth, listHeight);
        int barWidth = ScrollBarStyle.COMPACT_WIDTH;
        scrollBar = addRenderableWidget(new ListScrollBar(list.right() - barWidth, list.y(),
                barWidth, listHeight, scroll, () -> draggingSlider = null));
        updateScrollRange();
        draggingSlider = null;
        sliderW = Math.min(129, Math.max(36, list.w() / 3 - 12));
        sliderX = scrollBar.getX() - ScrollBarStyle.CONTENT_GAP - 80 - sliderW;

        int buttonW = (list.w() - 12) / 4;
        int toolbarY = panel.y() + HEADER_H + 6;
        upgradesTab = addRenderableWidget(new FlatButton(list.x(), toolbarY, buttonW, 18,
                Component.translatable("rsi.apotheosis.spawner.upgrades"), b -> switchView(View.UPGRADES)));
        materialsTab = addRenderableWidget(new FlatButton(list.x() + buttonW + 4, toolbarY, buttonW, 18,
                Component.translatable("rsi.apotheosis.spawner.materials"), b -> switchView(View.MATERIALS)));
        addRenderableWidget(new FlatButton(list.x() + 2 * (buttonW + 4), toolbarY, buttonW, 18,
                Component.translatable("rsi.apotheosis.spawner.select_all"), b -> selectAll()));
        addRenderableWidget(new FlatButton(list.right() - buttonW, toolbarY, buttonW, 18,
                SharedText.REFRESH.text(), b ->
                NetworkHandler.CHANNEL.sendToServer(new ApothSpawnerRefreshPacket(dimension, pos))));

        int footerBtnY = panel.bottom() - FOOTER_H + 6;
        clear = addRenderableWidget(new FlatButton(panel.right() - 132, footerBtnY, 52, 20,
                Component.translatable("rsi.bg.btn.clear"), b -> {
                    selected.clear();
                    updateButtonStates();
                }));
        executeButton = addRenderableWidget(new FlatButton(panel.right() - 76, footerBtnY, 66, 20,
                Component.translatable("gui.done"), b -> execute()));
        updateButtonStates();
    }

    private void updateScrollRange() {
        scroll.range(entries.size(), visibleRows);
        scrollBar.visible = visibleRows > 0 && scroll.maximum() > 0;
        scrollBar.active = scroll.maximum() > 0 && scrollBar.visible;
    }

    private void switchView(View next) {
        view = next;
        scroll.offset(0);
        draggingSlider = null;
        updateButtonStates();
    }

    private void selectAll() {
        selected.clear();
        for (Entry entry : entries) {
            if (selectable(entry)) selected.put(entry.recipeId(), entry.applications());
        }
        updateButtonStates();
    }

    private void updateButtonStates() {
        if (upgradesTab != null) {
            upgradesTab.style(view == View.UPGRADES ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        }
        if (materialsTab != null) {
            materialsTab.style(view == View.MATERIALS ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        }
        if (executeButton != null) {
            boolean hasSelection = selected.values().stream().anyMatch(v -> v > 0);
            if (hasSelection) {
                boolean shortage = entries.stream().anyMatch(e -> selected.getOrDefault(e.recipeId(), 0) > e.available());
                executeButton.setMessage(Component.translatable(shortage ?
                        "rsi.apotheosis.spawner.replenish" : "rsi.apotheosis.spawner.apply"));
            } else {
                executeButton.setMessage(Component.translatable("gui.done"));
            }
            executeButton.active = hasSelection;
            clear.active = hasSelection;
            executeButton.style(hasSelection ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        }
    }

    private void execute() {
        selected.entrySet().removeIf(e -> e.getValue() <= 0);
        updateButtonStates();
        if (!selected.isEmpty()) {
            NetworkHandler.CHANNEL.sendToServer(
                    new ApothSpawnerExecutePacket(dimension, pos, Map.copyOf(selected), true));
        }
    }

    @Override
    protected void renderPopup(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderHeader(graphics, title.getString(), summaryWidth == 0 ? pos.toShortString() : "");
        if (summaryWidth > 0) renderSummary(graphics, mouseX, mouseY);

        for (int i = 0; i < visibleRows && scroll.offset() + i < entries.size(); i++) {
            UiRect row = rowBounds(i);
            renderRow(graphics, entries.get(scroll.offset() + i), row, row.contains(mouseX, mouseY));
        }

        if (message == null || message.isEmpty()) {
            graphics.drawString(font, selected.size() + " / " + entries.size(), panel.x() + 13,
                    PlanUiDraw.textCenterY(font, panel.bottom() - FOOTER_H, FOOTER_H), Color.ACCENT.value(), false);
        } else {
            String key = message.contains(":") ? message.substring(0, message.indexOf(':')) : message;
            int footerTextY = PlanUiDraw.textCenterY(font, panel.bottom() - FOOTER_H, FOOTER_H);
            String shown = PlanWorkspaceChrome.fitText(font, Component.translatable(key).getString(), panel.w() - 150);
            graphics.drawString(font, shown, panel.x() + 12, footerTextY, Color.WARNING.value(), false);
        }
        renderWidgets(graphics, mouseX, mouseY, partialTick);
        if (summaryWidth > 0 && mouseX >= list.right() + 6 && mouseX < panel.right() - 10) {
            int index = (mouseY - panel.y() - HEADER_H - 60) / 21;
            if (mouseY >= panel.y() + HEADER_H + 60 && index < summaryRows()) {
                var materials = entries.stream().filter(e -> selected.getOrDefault(e.recipeId(), 0) > 0).toList();
                if (summaryScroll.offset() + index < materials.size()) {
                    graphics.renderTooltip(font, materials.get(summaryScroll.offset() + index).material(), mouseX, mouseY);
                }
            }
        }
    }

    private int summaryRows() {
        return Math.max(0, (panel.bottom() - FOOTER_H - list.y() - 32) / 21);
    }

    private void renderSummary(GuiGraphics g, int mx, int my) {
        int x = list.right() + 6, y = panel.y() + HEADER_H + 6, w = summaryWidth - 6;
        PlanSurface.button(g, x, y + 38, w, panel.bottom() - FOOTER_H - y - 44,
                Color.FRAME.value(), Color.BORDER.value());
        PlanSurface.button(g, x, y, w, 34, Color.SELECTED.value(), Color.BORDER.value());
        g.renderItem(cage, x + 6, y + 9);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, cage.getHoverName().getString(), w - 34),
                x + 28, y + 6, Color.TEXT.value(), false);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, pos.toShortString(), w - 34),
                x + 28, y + 19, Color.MUTED.value(), false);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, materialsTab.getMessage().getString(), w - 28),
                x + 3, y + 42, Color.MUTED.value(), false);
        String total = Integer.toString(selected.size());
        g.drawString(font, total, x + w - font.width(total) - 3, y + 42, Color.ACCENT.value(), false);
        int rows = summaryRows();
        summaryScroll.setExtent(selected.size(), rows);
        int index = 0;
        for (Entry entry : entries) {
            int amount = selected.getOrDefault(entry.recipeId(), 0);
            if (amount <= 0 || index++ < summaryScroll.offset()) continue;
            if (index - summaryScroll.offset() > rows) break;
            int ry = y + 54 + (index - summaryScroll.offset() - 1) * 21;
            if (my >= ry && my < ry + 21 && mx >= x && mx < x + w)
                PlanSurface.button(g, x, ry, w, 21, Color.HOVER.value(), Color.BORDER.value());
            g.renderItem(entry.material(), x + 2, ry + 2);
            String stock = amount + " / " + entry.available();
            int sx = x + w - 11 - font.width(stock);
            if (sx > x + 32) g.drawString(font,
                    PlanWorkspaceChrome.fitText(font, entry.material().getHoverName().getString(), sx - x - 25),
                    x + 21, ry + 6, Color.TEXT.value(), false);
            g.drawString(font, stock, sx, ry + 6, amount > entry.available() ? Color.ERROR.value() : Color.READY.value(), false);
        }
        UiRect track = summaryTrack();
        int thumb = Math.min(track.h(), Math.max(12, track.h() * rows / Math.max(1, selected.size())));
        if (summaryScroll.canScroll()) UiDraw.scrollRail(g, track.right() - 4, track.y(), 3, track.h(),
                summaryScroll.thumbY(track.y(), track.h(), thumb), thumb, Color.BORDER.value(), Color.ACCENT.value());
    }

    private UiRect summaryTrack() {
        return new UiRect(panel.right() - 17, panel.y() + HEADER_H + 60, 7, summaryRows() * 21);
    }

    private UiRect rowBounds(int index) {
        int x = list.x();
        int right = scrollBar.visible ? scrollBar.getX() - ScrollBarStyle.CONTENT_GAP : list.right();
        int span = list.h() + ROW_GAP;
        int start = index * span / visibleRows;
        int end = (index + 1) * span / visibleRows;
        return new UiRect(x, list.y() + start, right - x, end - start - ROW_GAP);
    }

    private void renderRow(GuiGraphics graphics, Entry entry, UiRect row, boolean hovered) {
        int x = row.x(), y = row.y(), rowW = row.w(), rowH = row.h();
        int chosen = selected.getOrDefault(entry.recipeId(), 0);
        boolean active = chosen > 0;

        int fill;
        int border;
        int stripe = 0;
        if (entry.complete()) {
            fill = hovered ? Color.HOVER.value() : Color.SELECTED.value();
            border = Color.ACTIVE_BORDER.value();
            stripe = Color.READY.value();
        } else if (!entry.supported()) {
            fill = Color.ERROR_SURFACE.value();
            border = Color.BORDER.value();
            stripe = Color.ERROR.value();
        } else if (active) {
            fill = hovered ? Color.HOVER.value() : Color.SELECTED.value();
            border = Color.ACCENT.value();
            stripe = Color.ACCENT.value();
        } else {
            fill = hovered ? Color.HOVER.value() : Color.SURFACE.value();
            border = hovered ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
        }
        PlanSurface.button(graphics, x, y, rowW, rowH, fill, stripe == 0 ? border : stripe);
        y += (rowH - 23) / 2;
        rowH = 23;

        graphics.renderItem(entry.material(), x + 6, y + 3);

        String name = Component.translatable("rsi.apotheosis.spawner.stat." + entry.statId()).getString();
        int detailX = view == View.UPGRADES ? sliderX - 18 : x + Math.min(165, rowW / 2);
        int nameMaxW = detailX - (x + 28) - 8;
        graphics.drawString(font, PlanWorkspaceChrome.fitText(font, name, nameMaxW),
                x + 28, y + 3, Color.TEXT.value(), false);

        if (view == View.UPGRADES) {
            int previewTarget = entry.applications() == 0 ? entry.currentValue()
                    : entry.currentValue() + (int) Math.round((entry.targetValue() - entry.currentValue())
                    * (chosen / (double) entry.applications()));
            String value = entry.complete()
                    ? Component.translatable("rsi.apotheosis.spawner.complete").getString()
                    : entry.currentValue() + " → " + previewTarget;
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, value, nameMaxW), x + 28, y + 13,
                    entry.complete() ? Color.READY.value() : Color.MUTED.value(), false);

            if (selectable(entry)) {
                stepButton(graphics, sliderX - 22, y + 3, false, chosen > 0);
                stepButton(graphics, sliderX + sliderW + 6, y + 3, true, chosen < entry.applications());
                int sy = y + 11;
                int filled = (int) Math.round(sliderW * chosen / (double) entry.applications());
                graphics.fill(sliderX, sy, sliderX + sliderW, sy + 2, Color.BORDER.value());
                if (filled > 0) {
                    graphics.fill(sliderX, sy, sliderX + filled, sy + 2, Color.ACCENT.value());
                }
                int knobX = sliderX + filled;
                PlanSurface.button(graphics, knobX - 3, sy - 2, 6, 6, Color.ACCENT.value(), Color.TEXT.value());
                graphics.drawString(font, chosen + "/" + entry.applications(),
                        sliderX + sliderW + 26, PlanUiDraw.textCenterY(font, y, rowH),
                        chosen > 0 ? Color.ACCENT.value() : Color.MUTED.value(), false);
            }
        } else {
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, entry.material().getHoverName().getString(), nameMaxW),
                    x + 28, y + 13, Color.MUTED.value(), false);
            Component stock = chosen == 0 ? Component.translatable("rsi.apotheosis.spawner.not_selected")
                    : Component.translatable("rsi.apotheosis.spawner.stock", entry.available(), chosen);
            Color stockColor = chosen == 0 ? Color.MUTED : chosen <= entry.available() ? Color.READY : Color.ERROR;
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, stock.getString(), row.right() - detailX - 4),
                    detailX, PlanUiDraw.textCenterY(font, y, rowH), stockColor.value(), false);
        }
    }

    private void stepButton(GuiGraphics g, int x, int y, boolean add, boolean enabled) {
        boolean vanilla = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        if (vanilla) PlanSurface.nativeButton(g, x, y, 16, 16, false, enabled);
        else PlanSurface.button(g, x, y, 16, 16, Color.SURFACE.value(), Color.BORDER.value());
        int ink = enabled ? Color.TEXT.value() : Color.DISABLED.value();
        g.fill(x + 5, y + 8, x + 12, y + 9, ink);
        if (add) g.fill(x + 8, y + 5, x + 9, y + 12, ink);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (themeButton.isWheelOpen()) {
            return themeButton.mouseClicked(mouseX, mouseY, button);
        }
        // 先让按钮控件消费点击，避免底部完成按钮被当作隐藏列表行拦截。
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (button != 0) return false;
        if (summaryWidth > 0) {
            summaryScroll.setExtent(selected.size(), summaryRows());
            UiRect track = summaryTrack();
            int thumb = Math.min(track.h(), Math.max(12, track.h() * summaryRows() / Math.max(1, selected.size())));
            if (summaryScroll.beginDrag(track, thumb, mouseX, mouseY)) return true;
        }
        if (summaryWidth > 0 && mouseX >= list.right() + 6 && mouseX < panel.right() - 10) {
            int y = (int) mouseY - panel.y() - HEADER_H - 60;
            if (y < 0 || y >= summaryRows() * 21) return false;
            int target = summaryScroll.offset() + y / 21;
            for (Entry entry : entries) {
                if (selected.containsKey(entry.recipeId()) && target-- == 0) {
                    selected.remove(entry.recipeId());
                    updateButtonStates();
                    return true;
                }
            }
            return false;
        }
        if (view != View.UPGRADES) return false;
        int local = 0;
        while (local < visibleRows && mouseY >= rowBounds(local).bottom()) local++;
        if (local < 0 || local >= visibleRows || !rowBounds(local).contains(mouseX, mouseY)) return false;
        int index = scroll.offset() + local;
        if (index >= entries.size()) return false;
        Entry entry = entries.get(index);
        if (!selectable(entry)) return false;

        int step = mouseX >= sliderX - 22 && mouseX < sliderX - 6 ? -1 :
                mouseX >= sliderX + sliderW + 6 && mouseX < sliderX + sliderW + 22 ? 1 : 0;
        if (step != 0) {
            int amount = Math.min(entry.applications(), selected.getOrDefault(entry.recipeId(), 0) + step);
            if (amount <= 0) selected.remove(entry.recipeId());
            else selected.put(entry.recipeId(), amount);
            updateButtonStates();
            return true;
        }
        if (entry.applications() == 1 || mouseX < sliderX - 22) {
            if (selected.getOrDefault(entry.recipeId(), 0) > 0) selected.remove(entry.recipeId());
            else selected.put(entry.recipeId(), 1);
            updateButtonStates();
            return true;
        }
        if (mouseX >= sliderX - 4 && mouseX <= sliderX + sliderW + 4) {
            draggingSlider = entry.recipeId();
            setSliderAmount(entry, mouseX);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (themeButton.isWheelOpen()) return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        if (button == 0 && summaryScroll.drag(mouseY)) return true;
        if (button == 0 && draggingSlider != null) {
            Entry entry = entries.stream()
                    .filter(e -> e.recipeId().equals(draggingSlider)).findFirst().orElse(null);
            if (entry != null && selectable(entry)) setSliderAmount(entry, mouseX);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (themeButton.isWheelOpen()) return super.mouseReleased(mouseX, mouseY, button);
        if (button == 0 && summaryScroll.endDrag()) return true;
        draggingSlider = null;
        // 原版只向指针下方的控件派发松开事件，拖出轨道后也要结束抓取。
        if (scrollBar.mouseReleased(mouseX, mouseY, button)) {
            setDragging(false);
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (themeButton.isWheelOpen()) return super.mouseScrolled(mouseX, mouseY, delta);
        if (summaryWidth > 0 && mouseX > list.right() && mouseX < panel.right() && mouseY >= list.y() && mouseY < panel.bottom() - FOOTER_H) {
            summaryScroll.setExtent(selected.size(), summaryRows());
            summaryScroll.wheel(Math.signum(delta), 1);
            return true;
        }
        int previous = scroll.offset();
        scroll.scroll(-(int) Math.signum(delta));
        if (previous != scroll.offset()) draggingSlider = null;
        return true;
    }

    private static boolean selectable(Entry entry) {
        return entry.supported() && !entry.complete() && entry.applications() > 0;
    }

    private int sliderAmount(Entry entry, double mouseX) {
        if (entry.applications() <= 0) return 0;
        int value = (int) Math.round((mouseX - sliderX) / (double) sliderW * entry.applications());
        return Math.max(0, Math.min(entry.applications(), value));
    }

    private void setSliderAmount(Entry entry, double mouseX) {
        int amount = sliderAmount(entry, mouseX);
        if (amount <= 0) selected.remove(entry.recipeId());
        else selected.put(entry.recipeId(), amount);
        updateButtonStates();
    }
}
