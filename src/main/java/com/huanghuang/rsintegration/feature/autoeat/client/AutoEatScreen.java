package com.huanghuang.rsintegration.feature.autoeat.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiTextMatch;
import com.huanghuang.rsintegration.feature.autoeat.model.AutoEatMode;
import com.huanghuang.rsintegration.feature.autoeat.network.UpdateBlacklistPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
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

@OnlyIn(Dist.CLIENT)
public final class AutoEatScreen extends Screen {
    private static final int COLS = 9, ROWS = 5, SLOT_SIZE = 18;
    private static final int EFFECT_COLS = 2, EFFECT_ROWS = 4, EFFECT_W = 110, EFFECT_H = 21, EFFECT_GAP = 4;
    private static final int PANEL_W = 252, PANEL_H = 210;

    private enum Tab { FOOD, EFFECT }

    private final AutoEatMode mode;
    private final Set<ResourceLocation> itemBlacklist, originalItemBlacklist, effectBlacklist, originalEffectBlacklist;
    private final Set<Integer> toggledThisDrag = new HashSet<>();

    private Tab tab = Tab.FOOD;
    private List<ResourceLocation> filteredEntries = new ArrayList<>();
    private int page, totalPages = 1, leftPos, topPos;
    private UiRect panel = UiRect.EMPTY;
    private EditBox searchBox;
    private FlatButton foodTabBtn, effectTabBtn, prevBtn, nextBtn;
    private String lastFilterText = "";
    private boolean dragging, dragAdd;

    private static List<ResourceLocation> cachedFoods, cachedEffects;

    public AutoEatScreen(AutoEatMode mode) {
        super(Component.translatable("rsi.autoeat.btn.blacklist"));
        this.mode = mode;
        originalItemBlacklist = new HashSet<>(ClientState.blacklistedItems);
        itemBlacklist = new HashSet<>(originalItemBlacklist);
        originalEffectBlacklist = new HashSet<>(ClientState.blacklistedEffects);
        effectBlacklist = new HashSet<>(originalEffectBlacklist);
        applyFilter();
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
    protected void init() {
        super.init();
        panel = UiRect.centered(width, height, PANEL_W, PANEL_H);
        leftPos = panel.x() + (PANEL_W - COLS * SLOT_SIZE) / 2;
        topPos = panel.y() + 75;

        if (mode != AutoEatMode.STACK) {
            foodTabBtn = addRenderableWidget(new FlatButton(panel.x() + 12, panel.y() + 28, 104, 18,
                    Component.translatable("rsi.autoeat.tab.food"), () -> switchTab(Tab.FOOD), false));
            effectTabBtn = addRenderableWidget(new FlatButton(panel.right() - 116, panel.y() + 28, 104, 18,
                    Component.translatable("rsi.autoeat.tab.effects"), () -> switchTab(Tab.EFFECT), false));
        }

        searchBox = new EditBox(font, panel.x() + 12, panel.y() + 52, PANEL_W - 24, 16, Component.empty());
        searchBox.setHint(SharedText.SEARCH_HINT.text());
        searchBox.setBordered(false);
        searchBox.setMaxLength(80);
        searchBox.setValue(lastFilterText);
        searchBox.setResponder(t -> { if (!t.equals(lastFilterText)) { lastFilterText = t; applyFilter(); } });
        addRenderableWidget(searchBox);

        int btnY = panel.bottom() - 27;
        addRenderableWidget(new FlatButton(panel.x() + 12, btnY, 48, 20, Component.translatable("rsi.autoeat.btn.select_all"), () -> modifyVisible(true), false));
        addRenderableWidget(new FlatButton(panel.x() + 64, btnY, 48, 20, Component.translatable("rsi.autoeat.btn.deselect"), () -> modifyVisible(false), false));
        addRenderableWidget(new FlatButton(panel.right() - 62, btnY, 50, 20, Component.translatable("gui.done"), this::onClose, true));
        prevBtn = addRenderableWidget(new FlatButton(panel.x() + 118, btnY, 20, 20, Component.translatable("rsi.autoeat.btn.prev_page"),
                () -> { if (page > 0) page--; updateButtonStates(); }, false));
        nextBtn = addRenderableWidget(new FlatButton(panel.x() + 142, btnY, 20, 20, Component.translatable("rsi.autoeat.btn.next_page"),
                () -> { if (page < totalPages - 1) page++; updateButtonStates(); }, false));
        updateButtonStates();
    }

    private void switchTab(Tab next) {
        if (mode == AutoEatMode.STACK || tab == next) return;
        tab = next; lastFilterText = ""; searchBox.setValue(""); applyFilter();
    }

    private void updateButtonStates() {
        if (foodTabBtn != null) foodTabBtn.selected = tab == Tab.FOOD;
        if (effectTabBtn != null) effectTabBtn.selected = tab == Tab.EFFECT;
        if (prevBtn != null) prevBtn.active = page > 0;
        if (nextBtn != null) nextBtn.active = page < totalPages - 1;
    }

    private void applyFilter() {
        String query = lastFilterText.trim().toLowerCase(Locale.ROOT);
        filteredEntries = new ArrayList<>();
        for (ResourceLocation k : allEntries(tab)) {
            if (query.isEmpty() || UiTextMatch.matchesTerm(k.toString(), query) || UiTextMatch.matchesTerm(displayName(k), query)) {
                filteredEntries.add(k);
            }
        }
        Set<ResourceLocation> bl = activeBlacklist();
        filteredEntries.sort((a, b) -> {
            int cmp = Boolean.compare(bl.contains(b), bl.contains(a));
            return cmp != 0 ? cmp : displayName(a).compareToIgnoreCase(displayName(b));
        });
        page = 0;
        totalPages = Math.max(1, (filteredEntries.size() + entriesPerPage() - 1) / entriesPerPage());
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

    private Set<ResourceLocation> activeBlacklist() { return tab == Tab.FOOD ? itemBlacklist : effectBlacklist; }

    private void modifyVisible(boolean select) {
        int start = page * entriesPerPage();
        List<ResourceLocation> visible = filteredEntries.subList(start, Math.min(start + entriesPerPage(), filteredEntries.size()));
        if (mode == AutoEatMode.STACK) {
            if (select) ClientState.selectItems(visible); else ClientState.deselectItems(visible);
        } else {
            if (select) activeBlacklist().addAll(visible); else activeBlacklist().removeAll(visible);
        }
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        renderBackground(g);
        g.fill(panel.x() - 1, panel.y() - 1, panel.right() + 1, panel.bottom() + 1, 0xFF11151A);
        g.fill(panel.x(), panel.y(), panel.right(), panel.bottom(), 0xF020252B);
        g.fill(panel.x(), panel.y(), panel.right(), panel.y() + 3, 0xFF4E9BD6);
        g.fill(panel.x() + 8, panel.y() + 72, panel.right() - 8, panel.y() + 170, 0x7012171C);
        UiDraw.box(g, new UiRect(panel.x() + 11, panel.y() + 51, PANEL_W - 22, 18), 0xFF171C21,
                searchBox != null && searchBox.isFocused() ? 0xFF62B5E5 : 0xFF46535F);
        if (mode != AutoEatMode.STACK) {
            int ux = tab == Tab.FOOD ? panel.x() + 12 : panel.right() - 116;
            g.fill(ux, panel.y() + 45, ux + 104, panel.y() + 47, 0xFF62B5E5);
        }
        super.render(g, mx, my, partialTick);

        int start = page * entriesPerPage(), end = Math.min(start + entriesPerPage(), filteredEntries.size());
        int ew = entryW(), eh = entryH();
        for (int i = start; i < end; i++) {
            int local = i - start, sx = entryX(local), sy = entryY(local);
            ResourceLocation key = filteredEntries.get(i);
            boolean bl = activeBlacklist().contains(key);
            boolean sel = mode == AutoEatMode.STACK && ClientState.selectedItems.contains(key);
            boolean hov = mx >= sx && mx < sx + ew && my >= sy && my < sy + eh;
            int bg = sel ? (hov ? 0xA03388FF : 0x803366FF) : bl ? (hov ? 0xA0FF3333 : 0x80CC2222) : (hov ? 0x80FFFFFF : 0x40FFFFFF);
            g.fill(sx, sy, sx + ew, sy + eh, bg);
            UiDraw.outline(g, sx, sy, ew, eh, hov ? 0xFF9AA7B5 : 0xFF4B5560);
            if (tab == Tab.FOOD) {
                Item item = ForgeRegistries.ITEMS.getValue(key);
                if (item != null) g.renderItem(new ItemStack(item), sx + 1, sy + 1);
            } else {
                MobEffect e = ForgeRegistries.MOB_EFFECTS.getValue(key);
                if (e != null) g.blit(sx + 2, sy + 2, 0, 18, 18, minecraft.getMobEffectTextures().get(e));
            }
            if (bl && mode != AutoEatMode.STACK) g.fill(sx + 1, sy + 1, sx + ew - 1, sy + eh - 1, 0x48D83A3A);
            if (tab == Tab.EFFECT) {
                g.drawString(font, font.plainSubstrByWidth(displayName(key), EFFECT_W - 31), sx + 23, sy + 7, bl ? 0xFFFFB3B3 : 0xFFE7EDF3, false);
                if (bl) g.drawString(font, "x", sx + EFFECT_W - 9, sy + 7, 0xFFFF6868, true);
            }
            if (hov) g.renderTooltip(font, Component.literal(displayName(key) + " (" + key + ")"), mx, my);
        }

        String pageText = (page + 1) + " / " + totalPages;
        int pw = font.width(pageText), maxTitleW = PANEL_W - pw - 32;
        String title = titleText();
        if (maxTitleW > 0 && font.width(title) > maxTitleW) title = font.plainSubstrByWidth(title, maxTitleW);
        g.drawString(font, title, panel.x() + 12, panel.y() + 10, 0xFFF1F5F9, true);
        g.drawString(font, pageText, panel.right() - 12 - pw, panel.y() + 10, 0xFFB8C2CC, false);
        if (filteredEntries.isEmpty()) {
            g.drawCenteredString(font, Component.translatable("rsi.autoeat.empty_search"), panel.x() + PANEL_W / 2, topPos + 38, 0xFF9AA4AF);
        }
    }

    private String titleText() {
        if (mode == AutoEatMode.STACK) {
            if (ClientState.selectedItems.size() == 1) {
                ResourceLocation id = ClientState.selectedItems.iterator().next();
                Item sel = ForgeRegistries.ITEMS.getValue(id);
                return Component.translatable("rsi.autoeat.title.select", sel == null ? id.toString() : sel.getDescription().getString()).getString();
            }
            return Component.translatable(ClientState.selectedItems.isEmpty() ? "rsi.autoeat.btn.select" : "rsi.autoeat.title.select_count",
                    ClientState.selectedItems.size()).getString();
        }
        return Component.translatable(tab == Tab.FOOD ? "rsi.autoeat.title.food_blacklist" : "rsi.autoeat.title.effect_blacklist").getString();
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (searchBox.mouseClicked(mx, my, button)) { setFocused(searchBox); return true; }
        if (searchBox.isFocused()) searchBox.setFocused(false);
        if (button == 0) {
            int idx = slotAt(mx, my);
            if (idx >= 0) {
                ResourceLocation key = filteredEntries.get(idx);
                if (mode == AutoEatMode.STACK) ClientState.toggleSelectedItem(key);
                else {
                    Set<ResourceLocation> bl = activeBlacklist();
                    boolean added = !bl.remove(key);
                    if (added) bl.add(key);
                    dragging = true; dragAdd = added; toggledThisDrag.clear(); toggledThisDrag.add(idx);
                }
                return true;
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (dragging && mode != AutoEatMode.STACK) {
            int idx = slotAt(mx, my);
            if (idx >= 0 && toggledThisDrag.add(idx)) {
                if (dragAdd) activeBlacklist().add(filteredEntries.get(idx)); else activeBlacklist().remove(filteredEntries.get(idx));
            }
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (dragging) { dragging = false; toggledThisDrag.clear(); return true; }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public void onClose() {
        if (mode != AutoEatMode.STACK) {
            ClientState.blacklistedItems.clear(); ClientState.blacklistedItems.addAll(itemBlacklist);
            ClientState.blacklistedEffects.clear(); ClientState.blacklistedEffects.addAll(effectBlacklist);
            if (!itemBlacklist.equals(originalItemBlacklist) || !effectBlacklist.equals(originalEffectBlacklist)) {
                NetworkHandler.CHANNEL.sendToServer(new UpdateBlacklistPacket(itemBlacklist, effectBlacklist));
            }
        }
        super.onClose();
    }

    private int slotAt(double mx, double my) {
        int count = Math.min(entriesPerPage(), filteredEntries.size() - page * entriesPerPage());
        int ew = entryW(), eh = entryH();
        for (int local = 0; local < count; local++) {
            int x = entryX(local), y = entryY(local);
            if (mx >= x && mx < x + ew && my >= y && my < y + eh) return page * entriesPerPage() + local;
        }
        return -1;
    }

    private int entriesPerPage() { return tab == Tab.FOOD ? COLS * ROWS : EFFECT_COLS * EFFECT_ROWS; }
    private int entryW() { return tab == Tab.FOOD ? SLOT_SIZE : EFFECT_W; }
    private int entryH() { return tab == Tab.FOOD ? SLOT_SIZE : EFFECT_H; }
    private int entryX(int local) {
        if (tab == Tab.FOOD) return leftPos + (local % COLS) * SLOT_SIZE;
        return panel.x() + (PANEL_W - (EFFECT_COLS * EFFECT_W + (EFFECT_COLS - 1) * EFFECT_GAP)) / 2
                + (local % EFFECT_COLS) * (EFFECT_W + EFFECT_GAP);
    }
    private int entryY(int local) {
        return topPos + (tab == Tab.FOOD ? (local / COLS) * SLOT_SIZE : (local / EFFECT_COLS) * (EFFECT_H + EFFECT_GAP));
    }

    @Override public boolean isPauseScreen() { return false; }

    private static final class FlatButton extends AbstractButton {
        private final Runnable action;
        private final boolean primary;
        boolean selected;

        FlatButton(int x, int y, int w, int h, Component msg, Runnable action, boolean primary) {
            super(x, y, w, h, msg);
            this.action = action; this.primary = primary;
        }

        @Override public void onPress() { action.run(); }
        @Override protected void updateWidgetNarration(NarrationElementOutput out) { defaultButtonNarrationText(out); }

        @Override
        protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
            boolean hl = isHoveredOrFocused();
            int border = !active ? 0xFF343B42 : hl ? 0xFF70C4F0 : selected ? 0xFF62B5E5 : 0xFF46535F;
            int fill = !active ? 0xFF1C2227 : primary ? (hl ? 0xFF347EAA : 0xFF28698F)
                    : selected ? 0xFF244C66 : hl ? 0xFF333D46 : 0xFF252D34;
            UiDraw.box(g, new UiRect(getX(), getY(), width, height), fill, border);
            g.drawCenteredString(Minecraft.getInstance().font, getMessage(), getX() + width / 2, getY() + (height - 8) / 2,
                    active ? 0xFFF2F6FA : 0xFF68727B);
        }
    }
}
