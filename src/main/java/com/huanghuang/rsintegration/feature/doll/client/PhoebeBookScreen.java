package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiTextMatch;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.PhoebeState;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;

import java.util.Comparator;
import java.util.List;

import static com.huanghuang.rsintegration.feature.doll.client.PhoebeClient.text;

final class PhoebeBookScreen extends DollGalleryScreen {
    private record Entry(String name, String mod, String id) {}
    private final ListScrollState scroll = new ListScrollState();
    private final Row[] rows = new Row[8];
    private PlanFlatEditBox search;
    private boolean structures;
    private PhoebeState state = PhoebeClient.state;
    private List<Entry> entries = List.of();
    private List<Component> rewards;
    private Component counts;

    PhoebeBookScreen() { super(text("book"), 24, false); }

    @Override protected int galleryY() { return 76; }
    @Override protected int galleryH() { return 143; }
    @Override protected boolean listKeyboardActive() { return !search.isFocused(); }

    @Override protected void init() {
        initViewport();
        search = addRenderableWidget(new PlanFlatEditBox(font, left + PAD + 4, top + 40, 212, 16, text("search")));
        search.setHint(text("search"));
        search.setTextColor(Color.TEXT.value());
        search.setMaxLength(128);
        search.setResponder(value -> { scroll.offset(0); refresh(); });
        button(PAD + 229, 39, 135, 18, text("biomes"), () -> page(false), () -> !structures);
        button(PAD + 370, 39, 135, 18, text("structures"), () -> page(true), () -> structures);
        for (int i = 0; i < rows.length; i++) rows[i] = addRenderableWidget(new Row(i));
        initListScroll(scroll, rows, 76, 28, 31, this::bind);
        button(W - PAD - 68, H - 22, 68, 17, CommonComponents.GUI_BACK, this::onClose, null);
        refresh();
    }

    private void page(boolean next) {
        structures = next;
        scroll.offset(0);
        refresh();
    }

    private Entry entry(ResourceLocation id) {
        String key = id.toLanguageKey(structures ? "structure" : "biome");
        String name = I18n.exists(key) ? I18n.get(key) : id.getPath().replace('_', ' ');
        String mod = ModList.get().getModContainerById(id.getNamespace())
                .map(m -> m.getModInfo().getDisplayName()).orElse(id.getNamespace());
        return new Entry(name, mod, id.toString());
    }

    private void refresh() {
        var known = structures ? state.knownStructures() : state.knownBiomes();
        int total = structures ? state.structures() : state.biomes();
        var terms = UiTextMatch.splitTerms(search.getValue());
        entries = known.stream().map(this::entry)
                .filter(e -> UiTextMatch.matchesAllTerms(terms, e.name(), e.mod(), e.id()))
                .sorted(Comparator.comparing(Entry::name)).toList();
        rewards = PhoebeClient.rewards(state);
        counts = text("summary", total, total - known.size(), entries.size());
        scroll.range(entries.size(), rows.length);
        bar.visible = scroll.maximum() > 0;
        bind();
    }

    private void bind() {
        for (int i = 0; i < rows.length; i++) {
            int index = i + scroll.offset();
            rows[i].bind(index < entries.size() ? entries.get(index) : null);
        }
    }

    @Override public void tick() {
        search.tick();
        if (!PhoebeClient.wearing()) onClose();
        else if (state != PhoebeClient.state) {
            state = PhoebeClient.state;
            refresh();
        }
    }

    @Override protected void drawPanel(GuiGraphics g, int mx, int my, float partial) {
        drawFrameShell(g);
        int x = left + PAD, gx = left + GALLERY_X;
        drawControlSurface(g, x, top + 38, 220, 20, Color.SURFACE.value(), Color.BORDER.value(), search.isFocused());
        g.drawString(font, counts, x, top + 63, Color.MUTED.value(), false);
        if (entries.isEmpty()) g.drawString(font, text("empty"), x, top + 87, Color.MUTED.value(), false);
        LovinTitleArt.stage(g, gx, top + galleryY(), GALLERY_W, galleryH());
        g.drawString(font, text("rewards"), gx, top + 230, Color.ACCENT.value(), false);
        for (int i = 0; i < rewards.size(); i++) {
            g.drawString(font, UiDraw.ellipsize(font, rewards.get(i).getString(), GALLERY_W),
                    gx, top + 247 + i * 18, Color.TEXT.value(), false);
        }
        g.drawString(font, text("counts", state.biomes(), state.structures()), x, top + H - 18, Color.TEXT.value(), false);
        renderWidgets(g, mx, my, partial);
        LovinTitleArt.doll(g, gx + GALLERY_W / 2, top + galleryY() + galleryH() / 2, galleryH(),
                yaw, DollDisplayStyle.NORMAL, DollBlockEntityRenderer.PHOEBE_SKIN);
    }

    private final class Row extends Button {
        private String title, id;
        Row(int index) {
            super(left + PAD, top + 76 + index * 31, LIST_W - ScrollBarStyle.COMPACT_WIDTH - 2, 28,
                    Component.empty(), button -> {}, DEFAULT_NARRATION);
        }

        void bind(Entry e) {
            visible = e != null;
            if (!visible) return;
            String label = e.name() + "  ·  " + e.mod();
            title = UiDraw.ellipsize(font, label, width - 12);
            id = UiDraw.ellipsize(font, e.id(), width - 12);
            setMessage(Component.literal(label));
            setTooltip(Tooltip.create(Component.literal(label + "\n" + e.id())));
        }

        @Override protected void renderWidget(GuiGraphics g, int mx, int my, float partial) {
            drawControlSurface(g, getX(), getY(), width, height, isHovered() ? Color.HOVER.value() : Color.SURFACE.value(),
                    Color.BORDER.value(), false);
            g.drawString(font, title, getX() + 6, getY() + 4, Color.TEXT.value(), false);
            g.drawString(font, id, getX() + 6, getY() + 16, Color.MUTED.value(), false);
        }
    }
}
