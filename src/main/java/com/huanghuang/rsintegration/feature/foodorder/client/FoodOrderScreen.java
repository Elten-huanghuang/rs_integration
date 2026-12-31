package com.huanghuang.rsintegration.feature.foodorder.client;

import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderEntry;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderKind;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderListPacket;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderSnapshot;
import com.huanghuang.rsintegration.feature.foodorder.network.FoodOrderRequestListPacket;
import com.huanghuang.rsintegration.feature.foodorder.network.FoodOrderSubmitPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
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
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Food-order terminal screen backed by UiRect / UiScroll. */
@OnlyIn(Dist.CLIENT)
public final class FoodOrderScreen extends Screen {
    private static final int ROW_H = 20, PANEL_W = 460, PANEL_H = 250, HEADER_H = 22, SLOT = 18;
    private static final long TIMEOUT_MS = 8_000L;

    private final List<FoodOrderEntry> entries = new ArrayList<>();
    private final List<FoodOrderEntry> shown = new ArrayList<>();
    private final Map<Item, FoodOrderSearchIndex> searchIndex = new IdentityHashMap<>();
    private final FoodOrderListAccumulator listAccumulator = new FoodOrderListAccumulator();
    private final FoodOrderFavorites favorites = new FoodOrderFavorites();
    private final UiScroll listScroll = new UiScroll();
    private final UiScroll detailScroll = new UiScroll();

    private EditBox searchBox;
    private FoodOrderButton orderOneButton, orderAllButton;
    private FoodOrderDropdown filterDropdown;
    private FoodOrderBookmarkButton bookmarkButton;
    private final Path favoritesPath;

    private Component sources = Component.empty();
    private Component notice = Component.empty();
    private long noticeUntil;

    void showResult(Component result) {
        notice = result;
        noticeUntil = System.currentTimeMillis() + 4000;
    }
    private int totalUneaten, totalOrderable, selected = -1, lastClicked = -1, detailLineWidth, detailModifiers;
    private boolean indexing, partial, loading = true;
    private long epoch, receivedAt = System.currentTimeMillis(), lastClickAt, detailUpdatedAt;
    private final Map<Item, List<Component>> effects = new IdentityHashMap<>();
    private FoodOrderViewMode viewMode = FoodOrderViewMode.ALL;
    private FoodOrderEntry detailEntry;
    private List<ClientTooltipComponent> detailLines = List.of();

    private UiRect panel = UiRect.EMPTY, listRect = UiRect.EMPTY, detailRect = UiRect.EMPTY;
    private int buttonY;

    public FoodOrderScreen() {
        this(FMLPaths.CONFIGDIR.get().resolve("rs_integration").resolve("food-order-favorites.json"));
    }

    FoodOrderScreen(Path favoritesPath) {
        super(Component.translatable("rsi.food_order.title"));
        this.favoritesPath = favoritesPath;
    }

    @Override
    protected void init() {
        listScroll.endDrag(); detailScroll.endDrag();
        super.init();
        panel = UiRect.centered(width, height, Math.min(PANEL_W, width - 16), Math.min(PANEL_H, height - 16));
        int lw = Math.max(40, Math.min(190, (panel.w() - 26) * 45 / 100));
        listRect = new UiRect(panel.x() + 8, panel.y() + 64, lw, Math.max(ROW_H * 3, panel.h() - 104));
        buttonY = panel.bottom() - 22;
        int dy = panel.y() + 42;
        detailRect = new UiRect(listRect.right() + 10, dy, Math.max(40, panel.w() - lw - 26), Math.max(30, buttonY - 12 - dy));
        if (searchBox == null && !favorites.load(favoritesPath)) {
            RsiCore.LOGGER.warn("[RSI-FoodOrder] Cannot load favorites: {}", favoritesPath);
        }

        String query = searchBox == null ? "" : searchBox.getValue();
        searchBox = new EditBox(font, listRect.x() + 13, panel.y() + 46, Math.max(30, listRect.w() - 87), 14,
                Component.translatable("rsi.food_order.search"));
        searchBox.setBordered(false);
        searchBox.setTextColor(FoodOrderTheme.TEXT);
        searchBox.setMaxLength(60);
        searchBox.setHint(Component.translatable("rsi.food_order.search"));
        searchBox.setTooltip(Tooltip.create(Component.translatable("rsi.food_order.search_hint")));
        searchBox.setValue(query);
        searchBox.setResponder(t -> rebuild(false));
        addRenderableWidget(searchBox);

        filterDropdown = addRenderableWidget(new FoodOrderDropdown(font, listRect.right() - 68, panel.y() + 42, 68, 16,
                viewMode, m -> { viewMode = m; rebuild(false); }));
        addRenderableWidget(new FoodOrderButton(panel.right() - 54, panel.y() + 3, 46, 16, SharedText.REFRESH.text(),
                b -> requestRefresh()));
        orderAllButton = addRenderableWidget(new FoodOrderButton(listRect.x(), buttonY, listRect.w(), 16,
                Component.translatable("rsi.food_order.order_all"),
                b -> NetworkHandler.CHANNEL.sendToServer(new FoodOrderSubmitPacket(ItemStack.EMPTY, true, null, epoch))));
        orderOneButton = addRenderableWidget(new FoodOrderButton(detailRect.x(), buttonY, Math.min(96, Math.max(40, detailRect.w())), 16,
                Component.translatable("rsi.food_order.order_one"), b -> orderSelected()));
        int bw = Math.min(56, Math.max(24, detailRect.w() - 12));
        bookmarkButton = addRenderableWidget(new FoodOrderBookmarkButton(detailRect.right() - bw + 4, detailRect.bottom() - 34,
                bw, 16, b -> toggleFavorite()));

        requestList();
        rebuild(false);
    }

    /** 只有本界面仍实际打开时才订阅，后台结果不能重新打开订阅。 */
    void requestList() {
        if (minecraft != null && minecraft.screen == this && minecraft.getConnection() != null) {
            NetworkHandler.CHANNEL.sendToServer(new FoodOrderRequestListPacket());
        }
    }

    private void requestRefresh() {
        loading = true; receivedAt = System.currentTimeMillis();
        requestList();
    }

    public void setData(FoodOrderListPacket packet) {
        FoodOrderSnapshot snap = listAccumulator.accept(packet);
        if (snap == null) return;
        effects.clear();
        entries.clear(); entries.addAll(snap.entries());
        for (FoodOrderEntry e : entries) {
            Item item = e.stack().getItem();
            effects.computeIfAbsent(item, ignored -> FoodOrderFoodInfo.effects(e.stack(), minecraft.player));
            searchIndex.computeIfAbsent(item, ignored -> {
                var key = ForgeRegistries.ITEMS.getKey(item);
                return new FoodOrderSearchIndex(e.stack().getHoverName().getString(), key == null ? "" : key.toString());
            });
        }
        sources = snap.sources(); totalUneaten = snap.totalUneaten(); totalOrderable = snap.totalOrderable();
        indexing = snap.indexing(); partial = snap.partial(); epoch = snap.epoch();
        receivedAt = System.currentTimeMillis(); loading = false;
        rebuild(true);
    }

    private void rebuild(boolean preservePosition) {
        List<String> terms = FoodOrderSearchIndex.queryTerms(searchBox == null ? "" : searchBox.getValue());
        FoodOrderEntry prev = selectedEntry();
        shown.clear();
        for (FoodOrderEntry e : entries) {
            if ((e.kind() == FoodOrderKind.EATEN) != (viewMode == FoodOrderViewMode.HISTORY)) continue;
            boolean hasEffects = !effects.get(e.stack().getItem()).isEmpty();
            if (viewMode == FoodOrderViewMode.ALL && hasEffects) continue;
            if (viewMode == FoodOrderViewMode.EFFECTS && !hasEffects) continue;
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
        try { favorites.save(favoritesPath); }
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
        if (orderOneButton != null) {
            orderOneButton.active = cur != null && cur.canSelectOne();
            orderOneButton.setMessage(Component.translatable(cur != null && cur.kind() == FoodOrderKind.NORECIPE
                    ? "rsi.food_order.take_one" : "rsi.food_order.order_one"));
        }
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
        FoodOrderTheme.panel(g, panel.x(), panel.y(), panel.w(), panel.h());
        FoodOrderTheme.header(g, font, title, panel.x(), panel.y(), panel.w(), HEADER_H);
        String src = (System.currentTimeMillis() < noticeUntil ? notice : sources).getString();
        src = font.plainSubstrByWidth(src.isEmpty() ? "-" : src, Math.max(0, panel.w() - 80));
        g.drawString(font, src, panel.right() - 60 - font.width(src), panel.y() + 27, FoodOrderTheme.TEXT_DIM, false);

        renderSearchRow(g);
        renderList(g, mx, my);
        renderDetail(g);
        if (loading) {
            g.drawString(font, Component.translatable("rsi.food_order.loading"), listRect.x() + 6, listRect.y() + 6, FoodOrderTheme.TEXT_DIM, false);
            if (System.currentTimeMillis() - receivedAt > TIMEOUT_MS) {
                g.drawString(font, Component.translatable("rsi.food_order.timeout"), listRect.x() + 6, listRect.y() + 18, FoodOrderTheme.BAD, false);
            }
        }
        super.render(g, mx, my, pt);
        if (filterDropdown != null && filterDropdown.isExpanded()) { filterDropdown.renderPopup(g, mx, my); return; }
        int hovered = indexAt(mx, my);
        if (hovered >= 0) g.renderTooltip(font, shown.get(hovered).stack(), mx, my);
        else renderDetailTooltip(g, mx, my);
    }

    private void renderSearchRow(GuiGraphics g) {
        int x = listRect.x(), y = panel.y() + 42, w = Math.max(30, listRect.w() - 70);
        g.fill(x - 1, y - 1, x + w + 1, y + 17, FoodOrderTheme.CARD_EDGE);
        g.fill(x, y, x + w, y + 16, FoodOrderTheme.SLOT_BG);
        g.fill(x, y, x + w, y + 1, FoodOrderTheme.CARD_EDGE);
        int ix = x + 4, iy = y + 5;
        g.fill(ix, iy, ix + 5, iy + 1, FoodOrderTheme.TEXT_DIM);
        g.fill(ix, iy + 4, ix + 5, iy + 5, FoodOrderTheme.TEXT_DIM);
        g.fill(ix, iy + 1, ix + 1, iy + 4, FoodOrderTheme.TEXT_DIM);
        g.fill(ix + 4, iy + 1, ix + 5, iy + 4, FoodOrderTheme.TEXT_DIM);
        g.fill(ix + 4, iy + 4, ix + 6, iy + 6, FoodOrderTheme.TEXT_DIM);
    }

    private void renderList(GuiGraphics g, int mx, int my) {
        FoodOrderTheme.listFrame(g, listRect.x(), listRect.y(), listRect.w(), listRect.h());
        int rows = visibleRows();
        listScroll.setMaxOffset(Math.max(0, shown.size() - rows));
        g.enableScissor(listRect.x(), listRect.y(), listRect.right(), listRect.bottom());
        for (int row = 0; row < rows; row++) {
            int idx = listScroll.offset() + row;
            if (idx >= shown.size()) break;
            FoodOrderEntry e = shown.get(idx);
            int ry = listRect.y() + row * ROW_H;
            boolean hov = mx >= listRect.x() && mx < listRect.right() && my >= ry && my < ry + ROW_H;
            if (idx == selected) {
                g.fill(listRect.x(), ry, listRect.right(), ry + ROW_H, FoodOrderTheme.ROW_SEL);
                g.fill(listRect.x(), ry, listRect.x() + 2, ry + ROW_H, FoodOrderTheme.ACCENT);
            } else if (hov) g.fill(listRect.x(), ry, listRect.right(), ry + ROW_H, FoodOrderTheme.ROW_HOVER);
            if (row > 0) g.fill(listRect.x() + 4, ry, listRect.right() - 4, ry + 1, FoodOrderTheme.LINE);
            g.renderItem(e.stack(), listRect.x() + 5, ry + 2);
            if (isFavorite(e)) {
                g.fill(listRect.x() + 22, ry + 3, listRect.x() + 25, ry + 9, FoodOrderTheme.ACCENT);
                g.fill(listRect.x() + 22, ry + 9, listRect.x() + 23, ry + 11, FoodOrderTheme.ACCENT);
                g.fill(listRect.x() + 24, ry + 9, listRect.x() + 25, ry + 11, FoodOrderTheme.ACCENT);
            }
            String st = Component.translatable(e.kind().statusKey()).getString();
            int sw = font.width(st), sx = listRect.right() - 5 - sw;
            g.fill(sx - 3, ry + 4, listRect.right() - 2, ry + 15, FoodOrderTheme.PANEL_TOP);
            g.drawString(font, st, sx, ry + 6, FoodOrderTheme.statusColor(e.kind()), false);
            g.drawString(font, font.plainSubstrByWidth(e.stack().getHoverName().getString(), Math.max(0, listRect.w() - 40 - sw)),
                    listRect.x() + 26, ry + 6, FoodOrderTheme.TEXT, false);
        }
        if (shown.isEmpty() && !loading) {
            FoodOrderTheme.emptyArt(g, listRect.x() + listRect.w() / 2, listRect.y() + listRect.h() / 2 - 10);
            Component empty = Component.translatable("rsi.food_order.empty");
            g.drawString(font, empty, listRect.x() + (listRect.w() - font.width(empty)) / 2, listRect.y() + listRect.h() / 2 + 8, FoodOrderTheme.TEXT_DIM, false);
        }
        g.disableScissor();
        FoodOrderTheme.scrollbar(g, listRect.right() - 4, listRect.y() + 1, listRect.h() - 2, listScroll.offset(), shown.size(), rows);
    }

    private void renderDetail(GuiGraphics g) {
        FoodOrderTheme.card(g, detailRect.x(), detailRect.y(), detailRect.w(), detailRect.h());
        FoodOrderEntry e = selectedEntry();
        if (e != null) {
            g.drawString(font, font.plainSubstrByWidth(e.stack().getHoverName().getString(), detailRect.w() - 12),
                    detailRect.x() + 5, detailRect.y() + 5, FoodOrderTheme.TITLE, false);
            FoodOrderTheme.divider(g, detailRect.x() + 5, detailRect.y() + 18, detailRect.w() - 10);
            int slotY = detailRect.y() + 23;
            FoodOrderTheme.slot(g, detailRect.x() + 5, slotY, SLOT, false);
            g.renderItem(e.stack(), detailRect.x() + 6, slotY + 1);
            g.drawString(font, font.plainSubstrByWidth(Component.translatable(e.kind().statusKey()).getString(), detailRect.w() - SLOT - 18),
                    detailRect.x() + SLOT + 11, slotY + 5, FoodOrderTheme.statusColor(e.kind()), false);

            int cw = Math.max(20, detailRect.w() - 18);
            int mods = (Screen.hasShiftDown() ? 1 : 0) | (Screen.hasControlDown() ? 2 : 0) | (Screen.hasAltDown() ? 4 : 0);
            long now = System.currentTimeMillis();
            if (e != detailEntry || cw != detailLineWidth || mods != detailModifiers || now - detailUpdatedAt >= 500L) {
                boolean changed = e != detailEntry;
                List<ClientTooltipComponent> lines = new ArrayList<>(FoodOrderTooltip.gather(minecraft, font, e.stack(), cw, height));
                for (var effect : effects.get(e.stack().getItem())) {
                    addDetailLines(lines, effect, FoodOrderTheme.TEXT, cw);
                }
                addDetailLines(lines, Component.translatable("rsi.food_order.materials.status"), FoodOrderTheme.TITLE, cw);
                addDetailLines(lines, e.detail(), FoodOrderTheme.TEXT_DIM, cw);
                detailLines = List.copyOf(lines); detailEntry = e; detailLineWidth = cw; detailModifiers = mods; detailUpdatedAt = now;
                if (changed) detailScroll.reset();
            }
            int contentH = FoodOrderTooltip.height(detailLines, font, cw);
            int vpH = detailContentBottom() - detailContentY();
            detailScroll.setExtent(contentH, vpH);
            FoodOrderTooltip.render(g, font, detailLines, detailRect.x() + 5, detailContentY(), cw, vpH, detailScroll.offset());
            FoodOrderTheme.scrollbar(g, detailRect.right() - 5, detailContentY(), vpH, detailScroll.offset(), contentH, vpH);
        } else {
            if (!loading && !shown.isEmpty()) FoodOrderTheme.sectionLabel(g, font, Component.translatable("rsi.food_order.detail_hint"), detailRect.x() + 1, detailRect.y() + 6, FoodOrderTheme.TEXT_DIM);
            if (indexing) FoodOrderTheme.sectionLabel(g, font, Component.translatable("rsi.food_order.indexing"), detailRect.x() + 1, detailRect.y() + 20, FoodOrderTheme.TEXT_DIM);
        }
        if (partial) {
            g.drawString(font, font.plainSubstrByWidth(Component.translatable("rsi.food_order.partial").getString(), detailRect.w() - 10),
                    detailRect.x() + 5, detailRect.bottom() - 12, FoodOrderTheme.TEXT_DIM, false);
        }
        g.drawString(font, Component.translatable("rsi.food_order.summary", totalUneaten, totalOrderable),
                panel.x() + 9, buttonY - 11, FoodOrderTheme.TEXT_DIM, false);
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
        else if (e.recipeId() != null && new UiRect(detailRect.x(), detailRect.y(), detailRect.w(), 18).contains(mx, my)) {
            g.renderTooltip(font, SharedText.RECIPE.text(e.recipeId().toString()), mx, my);
        }
    }

    private FoodOrderEntry selectedEntry() { return selected >= 0 && selected < shown.size() ? shown.get(selected) : null; }
    private int detailContentY() { return detailRect.y() + 48; }
    private int detailContentBottom() { return Math.max(detailContentY() + 10, detailRect.bottom() - 38); }
    private int visibleRows() { return Math.max(1, listRect.h() / ROW_H); }

    private int indexAt(double mx, double my) {
        if (!listRect.contains(mx, my)) return -1;
        int row = (int) ((my - listRect.y()) / ROW_H);
        int idx = listScroll.offset() + row;
        return idx >= 0 && idx < shown.size() && row < visibleRows() ? idx : -1;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (searchBox != null && !searchBox.isMouseOver(mx, my)) {
            searchBox.setFocused(false);
            if (getFocused() == searchBox) setFocused(null);
        }
        if (filterDropdown != null) {
            // 弹层优先接收点击。收起时同步释放界面焦点，列表和空白处不会自行接管焦点。
            boolean handled = filterDropdown.isExpanded() && filterDropdown.mouseClicked(mx, my, button);
            if (getFocused() == filterDropdown && !filterDropdown.isExpanded()) setFocused(null);
            if (handled) return true;
        }
        if (button == 0) {
            int height = listRect.h() - 2;
            int thumb = Math.min(height, Math.max(12, height * visibleRows() / Math.max(1, shown.size())));
            if (listScroll.beginDrag(new UiRect(listRect.right() - 7, listRect.y() + 1, 7, height), thumb, mx, my)) {
                lastClicked = -1;
                return true;
            }
            height = detailContentBottom() - detailContentY();
            if (selectedEntry() != null && detailScroll.beginDrag(
                    new UiRect(detailRect.right() - 8, detailContentY(), 8, height),
                    detailScroll.thumbHeight(height, 12), mx, my)) return true;
        }
        if (super.mouseClicked(mx, my, button)) return true;
        int idx = indexAt(mx, my);
        if (button == 0 && idx >= 0) {
            if (selected != idx) { detailEntry = null; detailScroll.reset(); }
            long now = System.currentTimeMillis();
            selected = idx;
            if (idx == lastClicked && now - lastClickAt < 250L) orderSelected();
            lastClicked = idx; lastClickAt = now;
            updateButtons();
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (button == 0 && (listScroll.drag(my) || detailScroll.drag(my))) return true;
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean released = false;
        if (button == 0) { released = listScroll.endDrag(); released |= detailScroll.endDrag(); }
        return super.mouseReleased(mx, my, button) || released;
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
        if (filterDropdown != null && (filterDropdown.isExpanded() || filterDropdown.isFocused())
                && filterDropdown.keyPressed(key, scan, mods)) {
            if (!filterDropdown.isExpanded() && getFocused() == filterDropdown) setFocused(null);
            return true;
        }
        if (searchBox != null && searchBox.isFocused()) return super.keyPressed(key, scan, mods);
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) { orderSelected(); return true; }
        if (key == GLFW.GLFW_KEY_R && Screen.hasControlDown()) { requestRefresh(); return true; }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public void removed() {
        super.removed();
        if (minecraft != null && minecraft.getConnection() != null) {
            NetworkHandler.CHANNEL.sendToServer(new FoodOrderRequestListPacket(false));
        }
    }

    @Override public boolean isPauseScreen() { return false; }

    private void orderSelected() {
        FoodOrderEntry e = selectedEntry();
        if (e != null && e.canSelectOne()) {
            NetworkHandler.CHANNEL.sendToServer(new FoodOrderSubmitPacket(e.stack().copy(), false, e.recipeId(), epoch));
        }
    }
}
