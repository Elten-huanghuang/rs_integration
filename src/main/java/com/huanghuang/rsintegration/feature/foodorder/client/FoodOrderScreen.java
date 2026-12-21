package com.huanghuang.rsintegration.feature.foodorder.client;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.autoeat.client.AutoEatScreen;
import com.huanghuang.rsintegration.feature.autoeat.client.ClientState;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderEntry;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderListPacket;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderSnapshot;
import com.huanghuang.rsintegration.feature.foodorder.network.FoodOrderRequestListPacket;
import com.huanghuang.rsintegration.feature.foodorder.network.FoodOrderSubmitPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.gui.GuiGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Food-order terminal screen backed by UiRect / UiScroll. */
@OnlyIn(Dist.CLIENT)
public final class FoodOrderScreen extends Screen {
    private static final int PANEL_W = 710, PANEL_H = 398, HEADER_H = 28, SLOT = 18, GAP = 4;
    private static final long TIMEOUT_MS = 8_000L;

    private final Set<Item> submitted = new HashSet<>();
    private final List<FoodOrderEntry> entries = new ArrayList<>();
    private final List<FoodOrderEntry> shown = new ArrayList<>();
    private final Map<Item, FoodOrderSearchIndex> searchIndex = new IdentityHashMap<>();
    private final FoodOrderListAccumulator listAccumulator = new FoodOrderListAccumulator();
    private final FoodOrderFavorites favorites = new FoodOrderFavorites();
    private final UiScroll listScroll = new UiScroll();
    private final UiScroll detailScroll = new UiScroll();

    private PlanGraphics graphics;
    private PlanFlatEditBox searchBox;
    private int detailColor, detailMuted;
    private FoodOrderButton orderOneButton, orderAllButton;
    private FoodOrderDropdown filterDropdown;
    private FoodOrderBookmarkButton bookmarkButton;
    private Path favoritesPath;

    private Component sources = Component.empty();
    private int totalUneaten, totalOrderable, selected = -1, lastClicked = -1, detailLineWidth, detailModifiers;
    private boolean indexing, partial, loading = true;
    private long epoch, receivedAt = System.currentTimeMillis(), lastClickAt, detailUpdatedAt;
    private FoodOrderViewMode viewMode = FoodOrderViewMode.ALL;
    private FoodOrderEntry detailEntry;
    private List<ClientTooltipComponent> detailLines = List.of();

    private UiRect searchRect = UiRect.EMPTY;
    private UiRect panel = UiRect.EMPTY, listRect = UiRect.EMPTY, detailRect = UiRect.EMPTY;
    private int buttonY, rowHeight = 24;

    public FoodOrderScreen() { super(Component.translatable("rsi.food_order.title")); }

    @Override
    protected void init() {
        super.init();
        panel = UiRect.centered(width, height, Math.min(PANEL_W, width - 16), Math.min(PANEL_H, height - 16));
        int control = panel.h() >= 240 ? 20 : 18;
        int lw = Math.max(40, (panel.w() - 26) * 55 / 100);
        int toolbarY = panel.y() + HEADER_H + 6;
        int dropdownWidth = Math.min(Math.max(64, lw / 3), 98);
        searchRect = new UiRect(panel.x() + 8, toolbarY, lw - dropdownWidth - GAP, control);
        boolean showFilters = panel.h() >= 214 && lw >= 180;
        int listTop = toolbarY + (control + GAP) * (showFilters ? 2 : 1);
        buttonY = panel.bottom() - control - 7;
        int contentBottom = buttonY - 5;
        listRect = new UiRect(searchRect.x(), listTop, lw, Math.max(20, contentBottom - listTop));
        rowHeight = control + GAP;
        detailRect = new UiRect(listRect.right() + 10, toolbarY, Math.max(40, panel.w() - lw - 26),
                Math.max(30, contentBottom - toolbarY));
        if (favoritesPath == null) {
            favoritesPath = FMLPaths.CONFIGDIR.get().resolve("rs_integration").resolve("food-order-favorites.json");
            if (!favorites.load(favoritesPath)) RsiCore.LOGGER.warn("[RSI-FoodOrder] Cannot load favorites: {}", favoritesPath);
        }

        String query = searchBox == null ? "" : searchBox.getValue();
        searchBox = new PlanFlatEditBox(font, searchRect.x() + 18, toolbarY + (control - 8) / 2,
                Math.max(16, searchRect.w() - 24), 10,
                Component.translatable("rsi.food_order.search"));
        searchBox.setBordered(false);
        searchBox.setMaxLength(60);
        searchBox.setHint(Component.translatable("rsi.food_order.search"));
        searchBox.setTooltip(Tooltip.create(Component.translatable("rsi.food_order.search_hint")));
        searchBox.setValue(query);
        searchBox.setResponder(t -> rebuild(false));
        addRenderableWidget(searchBox);

        filterDropdown = addRenderableWidget(new FoodOrderDropdown(font, searchRect.right() + GAP, toolbarY, dropdownWidth, control,
                viewMode, m -> { viewMode = m; rebuild(false); }));
        if (showFilters) {
            var quickFilters = List.of(FoodOrderViewMode.ALL, FoodOrderViewMode.ORDERABLE,
                    FoodOrderViewMode.FAVORITES, FoodOrderViewMode.SUBMITTED);
            for (int i = 0; i < quickFilters.size(); i++) {
                var option = quickFilters.get(i);
                int left = i * (lw + GAP) / quickFilters.size();
                int right = (i + 1) * (lw + GAP) / quickFilters.size() - GAP;
                addRenderableWidget(new FoodOrderButton(listRect.x() + left, searchRect.bottom() + GAP, right - left, control,
                        option.label(), b -> { viewMode = option; rebuild(false); })
                        .selected(() -> viewMode == option));
            }
        }
        addRenderableWidget(new FoodOrderButton(panel.right() - 148, panel.y() + (HEADER_H - control) / 2, 66, control,
                Component.translatable("rsi.autoeat.title"),
                b -> minecraft.setScreen(new AutoEatScreen(
                        ClientState.currentMode, this))));
        addRenderableWidget(new FoodOrderButton(panel.right() - 78, panel.y() + (HEADER_H - control) / 2, 46, control, SharedText.REFRESH.text(),
                b -> requestRefresh()));
        addRenderableWidget(new FoodOrderButton(panel.right() - 28, panel.y() + (HEADER_H - control) / 2, 20, control,
                Component.literal("×"), b -> onClose()));
        orderAllButton = addRenderableWidget(new FoodOrderButton(listRect.x(), buttonY, listRect.w(), control,
                Component.translatable("rsi.food_order.order_all"),
                b -> {
                    NetworkHandler.CHANNEL.sendToServer(new FoodOrderSubmitPacket(ItemStack.EMPTY, true, null, epoch));
                    for (FoodOrderEntry entry : entries) if (entry.orderable()) submitted.add(entry.stack().getItem());
                    if (viewMode == FoodOrderViewMode.SUBMITTED) rebuild(true);
                }));
        orderAllButton.setTooltip(Tooltip.create(Component.translatable("rsi.food_order.summary", totalUneaten, totalOrderable)));
        orderOneButton = addRenderableWidget(new FoodOrderButton(detailRect.x(), buttonY, detailRect.w(), control,
                Component.translatable("rsi.food_order.order_one"), b -> orderSelected()).primary());
        bookmarkButton = addRenderableWidget(new FoodOrderBookmarkButton(detailRect.right() - 21, detailRect.y() + 1,
                18, 18, b -> toggleFavorite()));

        NetworkHandler.CHANNEL.sendToServer(new FoodOrderRequestListPacket());
        rebuild(false);
    }

    private void requestRefresh() {
        loading = true; receivedAt = System.currentTimeMillis();
        NetworkHandler.CHANNEL.sendToServer(new FoodOrderRequestListPacket());
    }

    public void setData(FoodOrderListPacket packet) {
        FoodOrderSnapshot snap = listAccumulator.accept(packet);
        if (snap == null) return;
        entries.clear(); entries.addAll(snap.entries());
        for (FoodOrderEntry e : entries) {
            Item item = e.stack().getItem();
            searchIndex.computeIfAbsent(item, ignored -> {
                var key = ForgeRegistries.ITEMS.getKey(item);
                return new FoodOrderSearchIndex(e.stack().getHoverName().getString(), key == null ? "" : key.toString());
            });
        }
        sources = snap.sources(); totalUneaten = snap.totalUneaten(); totalOrderable = snap.totalOrderable();
        if (orderAllButton != null) orderAllButton.setTooltip(Tooltip.create(Component.translatable(
                "rsi.food_order.summary", totalUneaten, totalOrderable)));
        indexing = snap.indexing(); partial = snap.partial(); epoch = snap.epoch();
        receivedAt = System.currentTimeMillis(); loading = false;
        rebuild(true);
    }

    private void rebuild(boolean preservePosition) {
        List<String> terms = FoodOrderSearchIndex.queryTerms(searchBox == null ? "" : searchBox.getValue());
        FoodOrderEntry prev = selectedEntry();
        shown.clear();
        for (FoodOrderEntry e : entries) {
            if (viewMode == FoodOrderViewMode.SUBMITTED && !submitted.contains(e.stack().getItem())) continue;
            if (viewMode == FoodOrderViewMode.ORDERABLE && !e.orderable()) continue;
            if (viewMode == FoodOrderViewMode.FAVORITES && !isFavorite(e)) continue;
            if (!terms.isEmpty() && !searchIndex.get(e.stack().getItem()).matches(terms)) continue;
            shown.add(e);
        }
        Comparator<FoodOrderEntry> favFirst = Comparator.comparing(e -> !isFavorite(e));
        if (viewMode == FoodOrderViewMode.NUTRITION) {
            Map<FoodOrderEntry, Integer> nut = new IdentityHashMap<>();
            for (FoodOrderEntry e : shown) {
                var info = FoodOrderFoodInfo.from(e.stack(), minecraft == null ? null : minecraft.player);
                nut.put(e, info == null ? -1 : info.nutrition());
            }
            shown.sort(Comparator.comparingInt((FoodOrderEntry e) -> nut.get(e)).reversed().thenComparing(favFirst));
        } else {
            shown.sort(favFirst);
        }
        selected = -1;
        if (prev != null) {
            for (int i = 0; i < shown.size(); i++) if (shown.get(i).stack().getItem() == prev.stack().getItem()) { selected = i; break; }
        }
        if (selected < 0 && !shown.isEmpty()) selected = 0;
        listScroll.setMaxOffset(Math.max(0, shown.size() - visibleRows()));
        if (!preservePosition) listScroll.reset();
        lastClicked = -1; lastClickAt = 0L; detailEntry = null; detailScroll.reset();
        if (filterDropdown != null) filterDropdown.setMode(viewMode);
        updateButtons();
    }

    private boolean isFavorite(FoodOrderEntry e) { return favorites.contains(ForgeRegistries.ITEMS.getKey(e.stack().getItem())); }

    private void toggleFavorite() {
        FoodOrderEntry e = selectedEntry();
        if (e == null) return;
        var key = ForgeRegistries.ITEMS.getKey(e.stack().getItem());
        if (!favorites.toggle(key)) return;
        try { if (favoritesPath != null) favorites.save(favoritesPath); }
        catch (IOException ex) {
            favorites.toggle(key);
            RsiCore.LOGGER.warn("[RSI-FoodOrder] 保存食物收藏失败，路径 {}", favoritesPath, ex);
            if (minecraft != null && minecraft.player != null) {
                minecraft.player.displayClientMessage(Component.translatable("rsi.food_order.favorite.save_failed"), true);
            }
        }
        rebuild(false);
    }

    private void updateButtons() {
        FoodOrderEntry cur = selectedEntry();
        if (orderOneButton != null) orderOneButton.active = cur != null && cur.orderable();
        if (orderAllButton != null) {
            orderAllButton.active = totalOrderable > 0 && !loading;
            orderAllButton.setMessage(Component.translatable("rsi.food_order.order_all").append(" (" + totalOrderable + ")"));
        }
        if (bookmarkButton != null) {
            bookmarkButton.visible = bookmarkButton.active = cur != null;
            bookmarkButton.setFavorite(cur != null && isFavorite(cur));
        }
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        renderBackground(g);
        if (graphics == null || !graphics.matches(g, 1, width, height)) {
            graphics = new PlanGraphics(g, 1, width, height);
        }
        graphics.draw(g, surface -> renderContent(surface, mx, my, pt));
    }

    private void renderContent(GuiGraphics g, int mx, int my, float pt) {
        FoodOrderTheme.panel(g, panel.x(), panel.y(), panel.w(), panel.h());
        FoodOrderTheme.header(g, font, title, panel.x(), panel.y(), panel.w(), HEADER_H);
        // 刷新期间仍可选择原有结果，状态提示不得遮住食物图标。
        boolean refreshing = loading && !shown.isEmpty();
        boolean timedOut = loading && System.currentTimeMillis() - receivedAt > TIMEOUT_MS;
        String src = refreshing ? Component.translatable(timedOut ? "rsi.food_order.timeout" : "rsi.food_order.loading").getString()
                : sources.getString();
        int statusX = panel.x() + 36 + font.width(title);
        int available = panel.right() - 156 - statusX;
        if (available > 0 && !src.isBlank()) {
            g.drawString(font, font.plainSubstrByWidth(src, available), statusX, panel.y() + (HEADER_H - 8) / 2,
                    refreshing && timedOut ? Color.ERROR.value() : Color.MUTED.value(), false);
        }
        searchBox.setTextColor(Color.TEXT.value());
        renderSearchRow(g);
        renderList(g, mx, my);
        renderDetail(g);
        if (loading && shown.isEmpty()) {
            g.drawString(font, Component.translatable("rsi.food_order.loading"), listRect.x() + 6, listRect.y() + 6, Color.MUTED.value(), false);
            if (timedOut) {
                g.drawString(font, Component.translatable("rsi.food_order.timeout"), listRect.x() + 6, listRect.y() + 18, Color.ERROR.value(), false);
            }
        }
        super.render(g, mx, my, pt);
        if (filterDropdown != null && filterDropdown.isExpanded()) { filterDropdown.renderPopup(g, mx, my); return; }
        int hovered = indexAt(mx, my);
        if (hovered >= 0 && mx >= listRect.right() - 19 && mx < listRect.right()) {
            g.renderTooltip(font, Component.translatable(isFavorite(shown.get(hovered))
                    ? "rsi.food_order.favorite.remove" : "rsi.food_order.favorite.add"), mx, my);
        } else if (hovered >= 0) g.renderTooltip(font, shown.get(hovered).stack(), mx, my);
        else renderDetailTooltip(g, mx, my);
    }

    private void renderSearchRow(GuiGraphics g) {
        PlanSurface.button(g, searchRect.x(), searchRect.y(), searchRect.w(), searchRect.h(), Color.BACKGROUND.value(),
                searchBox.isFocused() ? Color.ACCENT.value() : Color.BORDER.value());
        PlanControlIcon.SEARCH.paint(g, searchRect.x() + 9, searchRect.y() + searchRect.h() / 2, 10, Color.MUTED.value());
    }

    private void renderList(GuiGraphics g, int mx, int my) {
        int rows = visibleRows();
        listScroll.setMaxOffset(Math.max(0, shown.size() - rows));
        g.enableScissor(listRect.x(), listRect.y(), listRect.right(), listRect.bottom());
        for (int row = 0; row < rows; row++) {
            int idx = listScroll.offset() + row;
            if (idx >= shown.size()) break;
            FoodOrderEntry e = shown.get(idx);
            int ry = listRect.y() + row * rowHeight;
            boolean hov = mx >= listRect.x() && mx < listRect.right() && my >= ry && my < ry + rowHeight - GAP;
            int mid = ry + (rowHeight - GAP) / 2;
            PlanSurface.button(g, listRect.x(), ry, listRect.w(), rowHeight - GAP,
                    idx == selected ? Color.SELECTED.value() : hov ? Color.HOVER.value() : Color.SURFACE.value(),
                    idx == selected ? Color.ACCENT.value() : Color.BORDER.value());
            g.renderItem(e.stack(), listRect.x() + 5, mid - 8);
            FoodOrderTheme.bookmark(g, font, Component.empty(), listRect.right() - 19, mid - 9, 18, 18,
                    hov && mx >= listRect.right() - 19, isFavorite(e));
            String st = Component.translatable(e.kind().statusKey()).getString();
            int sw = Math.min(listRect.w() / 3, font.width(st));
            g.drawString(font, font.plainSubstrByWidth(st, sw), listRect.right() - 22 - sw,
                    mid - 4, FoodOrderTheme.statusColor(e.kind()), false);
            g.drawString(font, font.plainSubstrByWidth(e.stack().getHoverName().getString(), Math.max(0, listRect.w() - 54 - sw)),
                    listRect.x() + 25, mid - 4, Color.TEXT.value(), false);
        }
        if (shown.isEmpty() && !loading) {
            FoodOrderTheme.emptyArt(g, listRect.x() + listRect.w() / 2, listRect.y() + listRect.h() / 2 - 10);
            Component empty = Component.translatable("rsi.food_order.empty");
            g.drawString(font, empty, listRect.x() + (listRect.w() - font.width(empty)) / 2, listRect.y() + listRect.h() / 2 + 8, Color.MUTED.value(), false);
        }
        g.disableScissor();
        FoodOrderTheme.scrollbar(g, listRect.right() + 3, listRect.y() + 1, listRect.h() - 2, listScroll.offset(), shown.size(), rows);
    }

    private void renderDetail(GuiGraphics g) {
        FoodOrderTheme.card(g, detailRect.x(), detailRect.y(), detailRect.w(), detailRect.h());
        FoodOrderEntry e = selectedEntry();
        if (e != null) {
            g.drawString(font, font.plainSubstrByWidth(e.stack().getHoverName().getString(), detailRect.w() - 29),
                    detailRect.x() + 5, detailRect.y() + 5, Color.TEXT.value(), false);
            FoodOrderTheme.divider(g, detailRect.x() + 5, detailRect.y() + 18, detailRect.w() - 10);
            int slotY = detailRect.y() + 23;
            g.renderItem(e.stack(), detailRect.x() + 6, slotY + 1);
            g.drawString(font, font.plainSubstrByWidth(Component.translatable(e.kind().statusKey()).getString(), detailRect.w() - SLOT - 18),
                    detailRect.x() + SLOT + 11, slotY + 5, FoodOrderTheme.statusColor(e.kind()), false);

            int cw = Math.max(20, detailRect.w() - 18);
            int mods = (Screen.hasShiftDown() ? 1 : 0) | (Screen.hasControlDown() ? 2 : 0) | (Screen.hasAltDown() ? 4 : 0);
            long now = System.currentTimeMillis();
            if (e != detailEntry || cw != detailLineWidth || mods != detailModifiers
                    || detailColor != Color.TEXT.value() || detailMuted != Color.MUTED.value()
                    || now - detailUpdatedAt >= 500L) {
                boolean changed = e != detailEntry;
                detailColor = Color.TEXT.value();
                detailMuted = Color.MUTED.value();
                List<ClientTooltipComponent> lines = new ArrayList<>(FoodOrderTooltip.gather(minecraft, font, e.stack(), cw, height));
                addDetailLines(lines, Component.translatable("rsi.food_order.materials.status"), detailColor, cw);
                addDetailLines(lines, e.detail(), detailMuted, cw);
                detailLines = List.copyOf(lines); detailEntry = e; detailLineWidth = cw; detailModifiers = mods; detailUpdatedAt = now;
                if (changed) detailScroll.reset();
            }
            int contentH = FoodOrderTooltip.height(detailLines, font, cw);
            int vpH = detailContentBottom() - detailContentY();
            detailScroll.setExtent(contentH, vpH);
            FoodOrderTooltip.render(g, font, detailLines, detailRect.x() + 5, detailContentY(), cw, vpH, detailScroll.offset());
            FoodOrderTheme.scrollbar(g, detailRect.right() - 5, detailContentY(), vpH, detailScroll.offset(), contentH, vpH);
        } else {
            if (!loading && !shown.isEmpty()) FoodOrderTheme.sectionLabel(g, font, Component.translatable("rsi.food_order.detail_hint"), detailRect.x() + 1, detailRect.y() + 6, Color.MUTED.value());
            if (indexing) FoodOrderTheme.sectionLabel(g, font, Component.translatable("rsi.food_order.indexing"), detailRect.x() + 1, detailRect.y() + 20, Color.MUTED.value());
        }
        if (partial) {
            g.drawString(font, font.plainSubstrByWidth(Component.translatable("rsi.food_order.partial").getString(), detailRect.w() - 10),
                    detailRect.x() + 5, detailRect.bottom() - 12, Color.MUTED.value(), false);
        }
    }

    private void addDetailLines(List<ClientTooltipComponent> lines, Component text, int color, int width) {
        for (FormattedCharSequence seq : font.split(text.copy().withStyle(s -> s.withColor(color & 0xFFFFFF)), width)) {
            lines.add(ClientTooltipComponent.create(seq));
        }
    }

    private void renderDetailTooltip(GuiGraphics g, int mx, int my) {
        FoodOrderEntry e = selectedEntry();
        if (e == null) return;
        if (new UiRect(detailRect.x() + 5, detailRect.y() + 23, SLOT, SLOT).contains(mx, my)) g.renderTooltip(font, e.stack(), mx, my);
        else if (e.recipeId() != null && new UiRect(detailRect.x(), detailRect.y(), detailRect.w() - 22, 18).contains(mx, my)) {
            g.renderTooltip(font, SharedText.RECIPE.text(e.recipeId().toString()), mx, my);
        }
    }

    private FoodOrderEntry selectedEntry() { return selected >= 0 && selected < shown.size() ? shown.get(selected) : null; }
    private int detailContentY() { return detailRect.y() + 48; }
    private int detailContentBottom() { return Math.max(detailContentY() + 10, detailRect.bottom() - (partial ? 16 : 5)); }
    private int visibleRows() { return Math.max(1, (listRect.h() + GAP) / rowHeight); }

    private int indexAt(double mx, double my) {
        if (!listRect.contains(mx, my) || mx >= listRect.right()
                || (my - listRect.y()) % rowHeight >= rowHeight - GAP) return -1;
        int row = (int) ((my - listRect.y()) / rowHeight);
        int idx = listScroll.offset() + row;
        return idx >= 0 && idx < shown.size() && row < visibleRows() ? idx : -1;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (searchBox != null && !searchBox.isMouseOver(mx, my)) {
            searchBox.setFocused(false);
            if (getFocused() == searchBox) setFocused(null);
        }
        if (filterDropdown != null && filterDropdown.isExpanded()) {
            if (filterDropdown.mouseClicked(mx, my, button)) return true;
            if (getFocused() == filterDropdown) setFocused(null);
        }
        if (button == 0 && searchRect.contains(mx, my)) {
            setFocused(searchBox);
            searchBox.onClick(mx, my);
            return true;
        }
        if (super.mouseClicked(mx, my, button)) return true;
        int idx = indexAt(mx, my);
        if (button == 0 && idx >= 0) {
            if (selected != idx) { detailEntry = null; detailScroll.reset(); }
            long now = System.currentTimeMillis();
            selected = idx;
            if (mx >= listRect.right() - 19 && mx < listRect.right()) {
                toggleFavorite();
                updateButtons();
                return true;
            }
            if (idx == lastClicked && now - lastClickAt < 250L) orderSelected();
            lastClicked = idx; lastClickAt = now;
            updateButtons();
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        if (filterDropdown != null && filterDropdown.isExpanded()) return filterDropdown.mouseScrolled(mx, my, delta);
        if (listRect.contains(mx, my)) { listScroll.wheel(delta, 2); return true; }
        if (selectedEntry() != null && mx >= detailRect.x() && mx < detailRect.right() && my >= detailContentY() && my < detailContentBottom()) {
            detailScroll.wheel(delta, 20); return true;
        }
        return super.mouseScrolled(mx, my, delta);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (filterDropdown != null && (filterDropdown.isExpanded() || filterDropdown.isFocused()) && filterDropdown.keyPressed(key, scan, mods)) return true;
        if (searchBox != null && searchBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_ESCAPE && !searchBox.getValue().isEmpty()) {
                searchBox.setValue("");
                return true;
            }
            return super.keyPressed(key, scan, mods);
        }
        if (key == GLFW.GLFW_KEY_SLASH) { setFocused(searchBox); skipSlash = true; return true; }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) { orderSelected(); return true; }
        if (key == GLFW.GLFW_KEY_R && Screen.hasControlDown()) { requestRefresh(); return true; }
        return super.keyPressed(key, scan, mods);
    }

    private boolean skipSlash;

    @Override
    public boolean charTyped(char chr, int modifiers) {
        boolean skip = skipSlash;
        skipSlash = false;
        return skip && chr == '/' || super.charTyped(chr, modifiers);
    }

    @Override public boolean isPauseScreen() { return false; }

    private void orderSelected() {
        FoodOrderEntry e = selectedEntry();
        if (e != null && e.orderable()) {
            NetworkHandler.CHANNEL.sendToServer(new FoodOrderSubmitPacket(e.stack().copy(), false, e.recipeId(), epoch));
            submitted.add(e.stack().getItem());
        }
    }
}
