package com.huanghuang.rsintegration.feature.autoeat.client;

import com.huanghuang.rsintegration.client.ui.CloseToGame;
import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.feature.autoeat.network.AutoEatPacket;
import com.huanghuang.rsintegration.feature.autoeat.network.AutoEatStopPacket;
import org.lwjgl.glfw.GLFW;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ThemedPopupScreen;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiTextMatch;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.feature.autoeat.model.AutoEatMode;
import com.huanghuang.rsintegration.feature.autoeat.network.UpdateBlacklistPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 自动进食食物选择与黑名单管理弹窗，使用独立主题与控制中心控件。 */
@OnlyIn(Dist.CLIENT)
public final class AutoEatScreen extends ThemedPopupScreen {
    private static final int COLS = 9, ROWS = 5, SLOT_SIZE = 18;
    private static final int EFFECT_COLS = 2, EFFECT_ROWS = 4, EFFECT_W = 114, EFFECT_H = 21, EFFECT_GAP = 4;

    private enum Tab { FOOD, EFFECT }

    private final net.minecraft.client.gui.screens.Screen parent;
    private AutoEatMode mode;
    private UiRect sidebar = UiRect.EMPTY;
    private boolean onlyMarked;
    private final java.util.Map<ResourceLocation, ItemStack> icons = new java.util.HashMap<>();
    private final Set<ResourceLocation> itemBlacklist, originalItemBlacklist, effectBlacklist, originalEffectBlacklist;
    private final Set<Integer> toggledThisDrag = new HashSet<>();

    private Tab tab = Tab.FOOD;
    private List<ResourceLocation> filteredEntries = new ArrayList<>();
    private int page, totalPages = 1;
    private UiRect search = UiRect.EMPTY;
    private UiRect grid = UiRect.EMPTY;
    private int columns, rows, gap;
    private PlanFlatEditBox searchBox;
    private FlatButton foodTabBtn, effectTabBtn, prevBtn, nextBtn;
    private String lastFilterText = "";
    private boolean dragging, dragAdd;

    private static List<ResourceLocation> cachedFoods, cachedEffects;

    public AutoEatScreen(AutoEatMode mode) {
        this(mode, null);
    }

    public AutoEatScreen(AutoEatMode mode, net.minecraft.client.gui.screens.Screen parent) {
        super(Component.translatable("rsi.autoeat.btn.blacklist"), UiBackgroundTarget.AUTO_EAT, 550, 314);
        this.mode = mode;
        this.parent = parent;
        originalItemBlacklist = new HashSet<>(ClientState.blacklistedItems);
        itemBlacklist = new HashSet<>(originalItemBlacklist);
        originalEffectBlacklist = new HashSet<>(ClientState.blacklistedEffects);
        effectBlacklist = new HashSet<>(originalEffectBlacklist);
    }

    private static List<ResourceLocation> allEntries(Tab tab) {
        if (tab == Tab.FOOD) {
            if (cachedFoods == null) {
                List<ResourceLocation> list = new ArrayList<>();
                for (Item item : ForgeRegistries.ITEMS) {
                    ResourceLocation k = ForgeRegistries.ITEMS.getKey(item);
                    if (item.isEdible() && k != null) list.add(k);
                }
                cachedFoods = list;
            }
            return cachedFoods;
        }
        if (cachedEffects == null) {
            List<ResourceLocation> list = new ArrayList<>();
            for (MobEffect e : ForgeRegistries.MOB_EFFECTS) {
                ResourceLocation k = ForgeRegistries.MOB_EFFECTS.getKey(e);
                if (k != null) list.add(k);
            }
            cachedEffects = list;
        }
        return cachedEffects;
    }

    @Override
    protected void initPopup() {
        int first = page * entriesPerPage();
        boolean initial = searchBox == null;
        dragging = false;
        toggledThisDrag.clear();
        boolean wide = panel.w() >= 406 && panel.h() >= 222;
        sidebar = wide ? new UiRect(panel.right() - 154, panel.y() + HEADER_H + 6, 142,
                panel.h() - HEADER_H - FOOTER_H - 12) : UiRect.EMPTY;
        int contentWidth = panel.w() - (wide ? 152 : 0);
        int contentTop = panel.y() + HEADER_H + 6;
        if (mode != AutoEatMode.STACK) {
            int tabW = (contentWidth - 28) / 2;
            foodTabBtn = addRenderableWidget(new FlatButton(panel.x() + 12, contentTop, tabW, 18,
                    Component.translatable("rsi.autoeat.tab.food"), b -> switchTab(Tab.FOOD)));
            effectTabBtn = addRenderableWidget(new FlatButton(panel.x() + contentWidth - 12 - tabW, contentTop, tabW, 18,
                    Component.translatable("rsi.autoeat.tab.effects"), b -> switchTab(Tab.EFFECT)));
            contentTop += 23;
        } else {
            foodTabBtn = null;
            effectTabBtn = null;
        }

        search = new UiRect(panel.x() + 12, contentTop, contentWidth - 24, 18);
        int gridY = search.bottom() + 5;
        grid = new UiRect(search.x(), gridY, search.w(), panel.bottom() - FOOTER_H - 6 - gridY);
        layoutGrid();
        if (!wide && onlyMarked) { onlyMarked = false; initial = true; }
        if (initial) applyFilter();
        else paginate(first);

        searchBox = new PlanFlatEditBox(font, search.x() + 6, search.y() + 5, Math.max(1, search.w() - 12), 10,
                Component.empty());
        searchBox.setHint(SharedText.SEARCH_HINT.text());
        searchBox.setMaxLength(80);
        searchBox.setValue(lastFilterText);
        searchBox.setResponder(t -> {
            if (!t.equals(lastFilterText)) {
                lastFilterText = t;
                applyFilter();
            }
        });
        addRenderableWidget(searchBox);

        if (wide) {
            int x = sidebar.x() + 7;
            int y = sidebar.y() + 22;
            int w = sidebar.w() - 14;
            for (AutoEatMode choice : AutoEatMode.values()) {
                addRenderableWidget(new FlatButton(x, y, w, 17, choice.displayName(),
                        b -> chooseMode(choice)).style(mode == choice ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL));
                y += 20;
            }
            addRenderableWidget(new FlatButton(x, y + 3, w, 17, Component.translatable(
                    onlyMarked ? "rsi.autoeat.show_all" : "rsi.autoeat.only_marked"),
                    b -> {
                        onlyMarked = !onlyMarked;
                        applyFilter();
                        rebuildWidgets();
                    }).style(onlyMarked ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL));
            addRenderableWidget(new FlatButton(x, sidebar.bottom() - 25, w - 47, 18,
                    Component.translatable("rsi.autoeat.btn.eat"), b -> {
                saveBlacklist();
                NetworkHandler.CHANNEL.sendToServer(new AutoEatPacket(mode, ClientState.selectedItems));
            }).style(FlatButton.Style.SELECTED));
            addRenderableWidget(new FlatButton(x + w - 43, sidebar.bottom() - 25, 43, 18,
                    Component.translatable("rsi.autoeat.btn.stop"),
                    b -> NetworkHandler.CHANNEL.sendToServer(new AutoEatStopPacket())));
        }

        int btnY = panel.bottom() - FOOTER_H + 6;
        int actionW = Math.min(50, (panel.w() - 140) / 2);
        int prevX = panel.x() + 22 + 2 * actionW;
        addRenderableWidget(new FlatButton(panel.x() + 12, btnY, actionW, 20,
                Component.translatable("rsi.autoeat.btn.select_all"), b -> modifyVisible(true)));
        addRenderableWidget(new FlatButton(panel.x() + 16 + actionW, btnY, actionW, 20,
                Component.translatable("rsi.autoeat.btn.deselect"), b -> modifyVisible(false)));
        prevBtn = addRenderableWidget(new FlatButton(prevX, btnY, 22, 20,
                Component.translatable("rsi.autoeat.btn.prev_page"), b -> turnPage(-1)));
        nextBtn = addRenderableWidget(new FlatButton(prevX + 26, btnY, 22, 20,
                Component.translatable("rsi.autoeat.btn.next_page"), b -> turnPage(1)));
        addRenderableWidget(new FlatButton(panel.right() - 66, btnY, 54, 20,
                Component.translatable("gui.done"), b -> onClose())
                .style(FlatButton.Style.SELECTED));
        updateButtonStates();
    }

    private void chooseMode(AutoEatMode choice) {
        if (mode == choice) return;
        saveBlacklist();
        ClientState.currentMode = choice;
        NetworkHandler.CHANNEL.sendToServer(
                new com.huanghuang.rsintegration.feature.autoeat.network.UpdateAutoEatPreferencesPacket(choice, ClientState.selectedItems));
        mode = choice;
        tab = Tab.FOOD;
        onlyMarked = false;
        lastFilterText = "";
        searchBox = null;
        rebuildWidgets();
    }

    private void turnPage(int step) {
        int next = page + step;
        if (next < 0 || next >= totalPages || next == page) return;
        page = next;
        dragging = false;
        toggledThisDrag.clear();
        updateButtonStates();
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        // A compact popup can reach the window edge. Only page over its content and footer,
        // never over the title bar, the frame or the independent mode controls.
        if (themeButton.isWheelOpen() || !panel.contains(mx, my) || my < panel.y() + HEADER_H
                || sidebar.contains(mx, my) || delta == 0) {
            return super.mouseScrolled(mx, my, delta);
        }
        turnPage(delta > 0 ? -1 : 1);
        return true;
    }

    private void switchTab(Tab next) {
        if (mode == AutoEatMode.STACK || tab == next) return;
        tab = next;
        onlyMarked = false;
        layoutGrid();
        lastFilterText = "";
        searchBox.setValue("");
        applyFilter();
        if (!sidebar.isEmpty()) rebuildWidgets();
    }

    private void updateButtonStates() {
        if (foodTabBtn != null) {
            foodTabBtn.style(tab == Tab.FOOD ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        }
        if (effectTabBtn != null) {
            effectTabBtn.style(tab == Tab.EFFECT ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        }
        if (prevBtn != null) prevBtn.active = page > 0;
        if (nextBtn != null) nextBtn.active = page < totalPages - 1;
    }

    private void applyFilter() {
        String query = lastFilterText.trim().toLowerCase(Locale.ROOT);
        filteredEntries = new ArrayList<>();
        for (ResourceLocation k : allEntries(tab)) {
            if (onlyMarked && !marks().contains(k)) continue;
            if (query.isEmpty() || UiTextMatch.matchesTerm(k.toString(), query)
                    || UiTextMatch.matchesTerm(displayName(k), query)) {
                filteredEntries.add(k);
            }
        }
        Set<ResourceLocation> bl = marks();
        filteredEntries.sort((a, b) -> {
            int cmp = Boolean.compare(bl.contains(b), bl.contains(a));
            return cmp != 0 ? cmp : displayName(a).compareToIgnoreCase(displayName(b));
        });
        paginate(0);
    }

    private void paginate(int first) {
        int capacity = Math.max(1, entriesPerPage());
        totalPages = rows == 0 ? 1 : Math.max(1, (filteredEntries.size() + capacity - 1) / capacity);
        page = Math.min(first / capacity, totalPages - 1);
        updateButtonStates();
    }

    private String displayName(ResourceLocation key) {
        if (tab == Tab.FOOD) {
            Item item = ForgeRegistries.ITEMS.getValue(key);
            return item == null ? key.toString() : item.getDescription().getString();
        }
        MobEffect effect = ForgeRegistries.MOB_EFFECTS.getValue(key);
        return effect == null ? key.toString() : effect.getDisplayName().getString();
    }

    private Set<ResourceLocation> marks() {
        return mode == AutoEatMode.STACK ? ClientState.selectedItems : activeBlacklist();
    }

    private Set<ResourceLocation> activeBlacklist() {
        return tab == Tab.FOOD ? itemBlacklist : effectBlacklist;
    }

    private void modifyVisible(boolean select) {
        int start = page * entriesPerPage();
        List<ResourceLocation> visible = filteredEntries.subList(
                start, Math.min(start + entriesPerPage(), filteredEntries.size()));
        if (mode == AutoEatMode.STACK) {
            if (select) ClientState.selectItems(visible);
            else ClientState.deselectItems(visible);
        } else {
            if (select) activeBlacklist().addAll(visible);
            else activeBlacklist().removeAll(visible);
        }
        if (onlyMarked) applyFilter();
    }

    @Override
    public void tick() {
        if (searchBox != null) searchBox.tick();
    }

    @Override
    protected void renderPopup(GuiGraphics g, int mx, int my, float partialTick) {
        renderHeader(g, titleText(), (page + 1) + " / " + totalPages);
        searchBox.setTextColor(Color.TEXT.value());
        PlanSurface.button(g, search.x(), search.y(), search.w(), search.h(), Color.SURFACE.value(),
                searchBox.isFocused() ? Color.ACTIVE_BORDER.value() : Color.BORDER.value());
        if (!sidebar.isEmpty()) {
            PlanSurface.button(g, sidebar.x(), sidebar.y(), sidebar.w(), sidebar.h(),
                    Color.SURFACE.value(), Color.BORDER.value());
            PlanControlIcon.SLIDERS.paint(g, sidebar.x() + 12, sidebar.y() + 11, 11, Color.ACCENT.value());
            g.drawString(font, Component.translatable("rsi.autoeat.btn.mode", mode.displayName()),
                    sidebar.x() + 23, sidebar.y() + 7, Color.TEXT.value(), false);
            if (sidebar.h() >= 150) {
                String count = marks().size() + " / " + allEntries(tab).size();
                g.drawString(font, count, sidebar.x() + 8, sidebar.y() + 109, Color.MUTED.value(), false);
                int bar = (sidebar.w() - 16) * Math.min(marks().size(), allEntries(tab).size())
                        / Math.max(1, allEntries(tab).size());
                g.fill(sidebar.x() + 8, sidebar.y() + 121, sidebar.right() - 8, sidebar.y() + 123, Color.BORDER.value());
                if (bar > 0) g.fill(sidebar.x() + 8, sidebar.y() + 121, sidebar.x() + 8 + bar, sidebar.y() + 123, Color.ACCENT.value());
            }
        }
        renderWidgets(g, mx, my, partialTick);

        int start = page * entriesPerPage();
        int end = Math.min(start + entriesPerPage(), filteredEntries.size());
        Component hoveredTip = null;
        for (int i = start; i < end; i++) {
            UiRect cell = cellAt(i - start);
            int sx = cell.x(), sy = cell.y(), ew = cell.w(), eh = cell.h();
            ResourceLocation key = filteredEntries.get(i);
            boolean bl = activeBlacklist().contains(key);
            boolean sel = mode == AutoEatMode.STACK && ClientState.selectedItems.contains(key);
            boolean hov = cell.contains(mx, my);
            if (tab == Tab.FOOD) {
                int rim = sel ? Color.ACCENT.value()
                        : bl ? Color.ERROR.value()
                        : hov ? Color.ACTIVE_BORDER.value() : 0;
                int fill = sel ? Color.ACTIVE_BORDER.value() : bl ? Color.ERROR_SURFACE.value()
                        : hov ? Color.HOVER.value() : Color.SURFACE.value();
                PlanSurface.button(g, sx, sy, ew, eh, fill, rim == 0 ? Color.BORDER.value() : rim);
                ItemStack icon = icons.computeIfAbsent(key, k -> {
                    Item item = ForgeRegistries.ITEMS.getValue(k);
                    return item == null ? ItemStack.EMPTY : new ItemStack(item);
                });
                g.renderItem(icon, sx + (ew - 16) / 2, sy + (eh - 16) / 2);
                if (bl && mode != AutoEatMode.STACK) {
                    g.fill(sx + 1, sy + 1, sx + ew - 1, sy + eh - 1, UiDepth.ABOVE_ITEMS,
                            PlanUiDraw.withAlpha(Color.ERROR.value(), 0x3A));
                }
            } else {
                int fill = bl ? Color.ERROR_SURFACE.value()
                        : hov ? Color.HOVER.value() : Color.SURFACE.value();
                int border = bl ? Color.ERROR.value()
                        : hov ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
                PlanSurface.button(g, sx, sy, ew, eh, fill, border);
                MobEffect e = ForgeRegistries.MOB_EFFECTS.getValue(key);
                if (e != null) g.blit(sx + 4, sy + 2, 0, 17, 17, minecraft.getMobEffectTextures().get(e));
                int textY = PlanUiDraw.textCenterY(font, sy, eh);
                g.drawString(font, font.plainSubstrByWidth(displayName(key), ew - 34),
                        sx + 24, textY, bl ? Color.ERROR.value() : Color.TEXT.value(), false);
                if (bl) g.drawString(font, "×", sx + ew - 10, textY, Color.ERROR.value(), false);
            }
            if (hov) hoveredTip = Component.literal(displayName(key) + " (" + key + ")");
        }

        if (filteredEntries.isEmpty()) {
            g.drawCenteredString(font, Component.translatable("rsi.autoeat.empty_search"),
                    grid.x() + grid.w() / 2, grid.y() + grid.h() / 2 - 4, Color.MUTED.value());
        }
        if (hoveredTip != null) {
            g.renderTooltip(font, hoveredTip, mx, my);
        }
    }

    private String titleText() {
        if (mode == AutoEatMode.STACK) {
            if (ClientState.selectedItems.size() == 1) {
                ResourceLocation id = ClientState.selectedItems.iterator().next();
                Item sel = ForgeRegistries.ITEMS.getValue(id);
                return Component.translatable("rsi.autoeat.title.select",
                        sel == null ? id.toString() : sel.getDescription().getString()).getString();
            }
            return Component.translatable(ClientState.selectedItems.isEmpty()
                            ? "rsi.autoeat.btn.select" : "rsi.autoeat.title.select_count",
                    ClientState.selectedItems.size()).getString();
        }
        return Component.translatable(tab == Tab.FOOD
                ? "rsi.autoeat.title.food_blacklist" : "rsi.autoeat.title.effect_blacklist").getString();
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (themeButton.isWheelOpen()) {
            return themeButton.mouseClicked(mx, my, button);
        }
        if (button != 0) return super.mouseClicked(mx, my, button);
        if (search.contains(mx, my)) return focusInput(searchBox, mx, my);
        setFocused(null);
        if (super.mouseClicked(mx, my, button)) return true;
        int idx = slotAt(mx, my);
        if (idx < 0) return false;
        ResourceLocation key = filteredEntries.get(idx);
        if (mode == AutoEatMode.STACK) {
            ClientState.toggleSelectedItem(key);
            if (onlyMarked) applyFilter();
        } else {
            Set<ResourceLocation> bl = activeBlacklist();
            dragAdd = !bl.remove(key);
            if (dragAdd) bl.add(key);
            dragging = true;
            toggledThisDrag.clear();
            toggledThisDrag.add(idx);
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (themeButton.isWheelOpen()) return super.mouseDragged(mx, my, button, dx, dy);
        if (button == 0 && dragging && mode != AutoEatMode.STACK) {
            int idx = slotAt(mx, my);
            if (idx >= 0 && toggledThisDrag.add(idx)) {
                if (dragAdd) activeBlacklist().add(filteredEntries.get(idx));
                else activeBlacklist().remove(filteredEntries.get(idx));
            }
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (themeButton.isWheelOpen()) return super.mouseReleased(mx, my, button);
        if (button == 0 && dragging) {
            dragging = false;
            toggledThisDrag.clear();
            if (onlyMarked) applyFilter();
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (!themeButton.isWheelOpen()) {
            if (key == GLFW.GLFW_KEY_SLASH && !searchBox.isFocused()) {
                setFocused(searchBox);
                skipSlash = true;
                return true;
            }
            if (key == GLFW.GLFW_KEY_ESCAPE && !searchBox.getValue().isEmpty()) {
                searchBox.setValue("");
                return true;
            }
        }
        return super.keyPressed(key, scan, mods);
    }

    private boolean skipSlash;

    @Override
    public boolean charTyped(char chr, int modifiers) {
        boolean skip = skipSlash;
        skipSlash = false;
        return skip && chr == '/' || super.charTyped(chr, modifiers);
    }

    @Override
    protected void closeWindow() {
        saveBlacklist();
        CloseToGame.close(minecraft);
    }

    @Override
    public void onClose() {
        saveBlacklist();
        if (parent == null) super.onClose();
        else minecraft.setScreen(parent);
    }

    private void saveBlacklist() {
        if (mode != AutoEatMode.STACK) {
            ClientState.blacklistedItems.clear();
            ClientState.blacklistedItems.addAll(itemBlacklist);
            ClientState.blacklistedEffects.clear();
            ClientState.blacklistedEffects.addAll(effectBlacklist);
            if (!itemBlacklist.equals(originalItemBlacklist)
                    || !effectBlacklist.equals(originalEffectBlacklist)) {
                NetworkHandler.CHANNEL.sendToServer(new UpdateBlacklistPacket(itemBlacklist, effectBlacklist));
                originalItemBlacklist.clear();
                originalItemBlacklist.addAll(itemBlacklist);
                originalEffectBlacklist.clear();
                originalEffectBlacklist.addAll(effectBlacklist);
            }
        }
    }

    private void layoutGrid() {
        boolean food = tab == Tab.FOOD;
        boolean spacious = grid.w() >= 240 && grid.h() >= 112;
        gap = food ? (spacious ? 3 : 0) : EFFECT_GAP;
        int pitch = food ? (spacious ? 27 : SLOT_SIZE) : 118;
        columns = spacious ? Math.max(food ? 1 : 2, (grid.w() + gap) / pitch)
                : food ? Math.max(1, Math.min(COLS, grid.w() / SLOT_SIZE)) : EFFECT_COLS;
        int height = food ? (spacious ? Math.min(28, (grid.w() + gap) / columns - gap) : SLOT_SIZE) : EFFECT_H;
        int fits = (grid.h() + gap) / (height + gap);
        rows = Math.max(0, spacious ? fits : Math.min(food ? ROWS : EFFECT_ROWS, fits));
    }

    private UiRect cellAt(int local) {
        // Share the integer remainder between cells so both edges line up with the search field.
        int col = local % columns, row = local / columns;
        int w = grid.w() + gap, h = grid.h() + gap;
        int x = col * w / columns, y = row * h / rows;
        return new UiRect(grid.x() + x, grid.y() + y,
                (col + 1) * w / columns - gap - x, (row + 1) * h / rows - gap - y);
    }

    private int slotAt(double mx, double my) {
        if (!grid.contains(mx, my)) return -1;
        int start = page * entriesPerPage();
        int count = Math.min(entriesPerPage(), filteredEntries.size() - start);
        for (int local = 0; local < count; local++) {
            if (cellAt(local).contains(mx, my)) return start + local;
        }
        return -1;
    }

    private int entriesPerPage() {
        return columns * rows;
    }
}
