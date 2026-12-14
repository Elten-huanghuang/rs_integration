package com.huanghuang.rsintegration.mods.apotheosis.client;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ThemedPopupScreen;
import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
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
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 神化刷怪笼远程升级弹窗，使用独立主题与控制中心控件。 */
@OnlyIn(Dist.CLIENT)
public final class ApothSpawnerUpgradeScreen extends ThemedPopupScreen {
    private static final int ROW_H = 26;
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
        super(Component.translatable("rsi.apotheosis.spawner.title"), UiBackgroundTarget.APOTH_SPAWNER, 376, 264);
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
            screen.updateScrollRange();
            screen.updateButtonStates();
            return;
        }
        mc.setScreen(new ApothSpawnerUpgradeScreen(packet));
    }

    @Override
    protected void initPopup() {
        int listY = panel.y() + HEADER_H + 30;
        visibleRows = Math.max(0, (panel.bottom() - FOOTER_H - listY - 10) / ROW_H);
        list = new UiRect(panel.x() + 10, listY, panel.w() - 20, visibleRows * ROW_H + 6);
        int barWidth = ScrollBarStyle.COMPACT_WIDTH;
        scrollBar = addRenderableWidget(new ListScrollBar(list.right() - 3 - barWidth, list.y() + 3,
                barWidth, visibleRows * ROW_H, scroll, () -> draggingSlider = null));
        updateScrollRange();
        draggingSlider = null;
        sliderW = Math.min(96, Math.max(36, list.w() / 3));
        sliderX = scrollBar.getX() - ScrollBarStyle.CONTENT_GAP - 65 - sliderW;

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
        executeButton = addRenderableWidget(new FlatButton(panel.right() - 76, footerBtnY, 66, 20,
                Component.translatable("gui.done"), b -> execute()));
        updateButtonStates();
    }

    private void updateScrollRange() {
        scroll.range(entries.size(), visibleRows);
        scrollBar.visible = visibleRows > 0;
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
            executeButton.active = hasSelection;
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
        renderHeader(graphics, title.getString(), pos.toShortString());
        PlanUiDraw.well(graphics, list.x(), list.y(), list.w(), list.h());
        renderWidgets(graphics, mouseX, mouseY, partialTick);

        for (int i = 0; i < visibleRows && scroll.offset() + i < entries.size(); i++) {
            UiRect row = rowBounds(i);
            renderRow(graphics, entries.get(scroll.offset() + i), row, row.contains(mouseX, mouseY));
        }

        if (message != null && !message.isEmpty()) {
            String key = message.contains(":") ? message.substring(0, message.indexOf(':')) : message;
            int footerTextY = PlanUiDraw.textCenterY(font, panel.bottom() - FOOTER_H, FOOTER_H);
            String shown = PlanWorkspaceChrome.fitText(font, Component.translatable(key).getString(), panel.w() - 100);
            graphics.drawString(font, shown, panel.x() + 12, footerTextY, Color.WARNING.value(), false);
        }
    }

    private UiRect rowBounds(int index) {
        int x = list.x() + 3;
        int right = scrollBar.getX() - ScrollBarStyle.CONTENT_GAP;
        return new UiRect(x, list.y() + 3 + index * ROW_H, right - x, ROW_H - ROW_GAP);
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
        PlanUiDraw.card(graphics, x, y, rowW, rowH, fill, border, stripe);

        int slotX = x + 5;
        int slotY = y + 2;
        PlanUiDraw.slot(graphics, slotX, slotY, 18, 18);
        graphics.renderItem(entry.material(), slotX + 1, slotY + 1);

        String name = Component.translatable("rsi.apotheosis.spawner.stat." + entry.statId()).getString();
        int detailX = view == View.UPGRADES ? sliderX : x + Math.min(165, rowW / 2);
        int nameMaxW = detailX - (x + 28) - 8;
        graphics.drawString(font, PlanWorkspaceChrome.fitText(font, name, nameMaxW),
                x + 28, y + 3, Color.TEXT.value(), false);

        if (view == View.UPGRADES) {
            int previewTarget = entry.applications() == 0 ? entry.currentValue()
                    : entry.currentValue() + (int) Math.round((entry.targetValue() - entry.currentValue())
                    * (chosen / (double) entry.applications()));
            String value = entry.complete()
                    ? Component.translatable("rsi.apotheosis.spawner.complete").getString()
                    : entry.currentValue() + " -> " + previewTarget;
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, value, nameMaxW), x + 28, y + 13,
                    entry.complete() ? Color.READY.value() : Color.MUTED.value(), false);

            if (selectable(entry)) {
                int sy = y + 11;
                int filled = (int) Math.round(sliderW * chosen / (double) entry.applications());
                graphics.fill(sliderX, sy, sliderX + sliderW, sy + 2, Color.BORDER.value());
                if (filled > 0) {
                    graphics.fill(sliderX, sy, sliderX + filled, sy + 2, Color.ACCENT.value());
                }
                int knobX = sliderX + filled;
                graphics.fill(knobX - 2, sy - 3, knobX + 2, sy + 5, Color.TEXT.value());
                graphics.renderOutline(knobX - 2, sy - 3, 4, 8, Color.ACCENT.value());
                graphics.drawString(font, chosen + "/" + entry.applications(),
                        sliderX + sliderW + 8, PlanUiDraw.textCenterY(font, y, rowH),
                        chosen > 0 ? Color.ACCENT.value() : Color.MUTED.value(), false);
            }
        } else {
            Component stock = chosen == 0 ? Component.translatable("rsi.apotheosis.spawner.not_selected")
                    : Component.translatable("rsi.apotheosis.spawner.stock", entry.available(), chosen);
            Color stockColor = chosen == 0 ? Color.MUTED : chosen <= entry.available() ? Color.READY : Color.ERROR;
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, stock.getString(), row.right() - detailX - 4),
                    detailX, PlanUiDraw.textCenterY(font, y, rowH), stockColor.value(), false);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (themeButton.isWheelOpen()) {
            return themeButton.mouseClicked(mouseX, mouseY, button);
        }
        // 先让按钮控件消费点击，避免底部完成按钮被当作隐藏列表行拦截。
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (view != View.UPGRADES || button != 0) return false;
        int local = (int) ((mouseY - list.y() - 3) / ROW_H);
        if (local < 0 || local >= visibleRows || !rowBounds(local).contains(mouseX, mouseY)) return false;
        int index = scroll.offset() + local;
        if (index >= entries.size()) return false;
        Entry entry = entries.get(index);
        if (!selectable(entry)) return false;

        if (entry.applications() == 1) {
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
