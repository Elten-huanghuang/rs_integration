package com.huanghuang.rsintegration.feature.voidupgrade.client;

import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.client.ui.CloseToGame;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import java.util.ArrayDeque;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.voidupgrade.VoidUpgradeConfig;
import com.huanghuang.rsintegration.feature.voidupgrade.VoidUpgradeRule;
import com.huanghuang.rsintegration.feature.voidupgrade.network.SaveVoidUpgradeConfigPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.PinyinUtil;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fml.ModList;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class VoidUpgradeScreen extends Screen {
    private final ArrayDeque<VoidUpgradeConfig> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private final ItemStack logo = new ItemStack(RsiItems.RS_VOID_UPGRADE.get());
    private ItemStack probe = new ItemStack(Items.COBBLESTONE);
    private Candidate pressed;
    private double pressX, pressY;
    private boolean draggingItem, filtered, confirming, matched;
    private PlanGraphics canvas;
    private float scale;
    private int split, cols, stride, cellWidth, rightWidth, leftTop, rightTop, logicalWidth, logicalHeight;
    private UiRect preview, drop;
    private VoidButton back, forward, clear;
    private final List<ItemStack> rack = new ArrayList<>();
    private final List<Candidate> cachedRules = new ArrayList<>();
    private static final VoidUpgradeRule.Type[] TAB_TYPES = {
            VoidUpgradeRule.Type.ITEM, VoidUpgradeRule.Type.TAG, VoidUpgradeRule.Type.MOD, VoidUpgradeRule.Type.NAME
    };
    private static final ExecutorService PINYIN_INDEXER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "RSI-Void-Upgrade-Pinyin");
        thread.setDaemon(true);
        return thread;
    });

    private final SaveVoidUpgradeConfigPacket.Target target;
    private final int targetSlot;
    private final Screen parent;
    private final List<VoidUpgradeRule> rules;
    private final List<Candidate> catalog = new ArrayList<>();
    private final List<Candidate> visible = new ArrayList<>();
    private final EnumMap<VoidUpgradeRule.Type, VoidButton> typeButtons = new EnumMap<>(VoidUpgradeRule.Type.class);
    private final UiScroll candidateScroll = new UiScroll(), ruleScroll = new UiScroll();
    private final AtomicInteger catalogGeneration = new AtomicInteger();

    private List<Component> hoveredTooltip = List.of();
    private VoidUpgradeRule.Type selectedType = VoidUpgradeRule.Type.ITEM;
    private boolean matchNbt, matchDamage, matchEnchantments, configSaved;
    private EditBox search;
    private Button nameAddButton;
    private UiRect panel = UiRect.EMPTY;

    public VoidUpgradeScreen(SaveVoidUpgradeConfigPacket.Target target, int targetSlot,
                             VoidUpgradeConfig config, Screen parent) {
        super(RsiItems.RS_VOID_UPGRADE.get().getDescription());
        this.target = target;
        this.targetSlot = targetSlot;
        this.parent = parent;
        this.matchNbt = config.matchNbt();
        this.matchDamage = config.matchDamage();
        this.matchEnchantments = config.matchEnchantments();
        this.rules = new ArrayList<>(config.rules());
    }

    @Override
    protected void init() {
        scale = PlanGraphics.screenScale(width, height);
        logicalWidth = (int)(width / scale);
        logicalHeight = (int)(height / scale);
        int margin = logicalWidth >= 650 ? 64 : logicalWidth >= 470 ? 42 : 12;
        panel = UiRect.centered(logicalWidth, logicalHeight, Math.min(800, logicalWidth - margin * 2),
                Math.min(532, logicalHeight - 14));
        split = panel.x() + Math.min(panel.w() - 148, panel.w() * 57 / 100);
        rightWidth = panel.right() - split - 18;
        cols = split - panel.x() >= 242 ? 2 : 1;
        stride = panel.h() >= 312 ? 32 : 23;
        cellWidth = (split - panel.x() - 16) / cols;
        leftTop = panel.y() + 100;
        rightTop = panel.y() + 51;
        preview = new UiRect(split + 8, panel.bottom() - 91, rightWidth, 33);
        pressed = null;
        draggingItem = false;
        rack.clear();
        var player = Minecraft.getInstance().player;
        if (player != null) {
            for (var stack : player.getInventory().items) {
                if (stack.isEmpty() || stack.is(logo.getItem())) continue;
                rack.add(stack.copyWithCount(1));
                if (rack.size() >= Math.min(6, (split - panel.x() - 92) / 20)) break;
            }
        }
        drop = new UiRect(panel.x() + 9 + rack.size() * 20, panel.bottom() - 51,
                split - panel.x() - 18 - rack.size() * 20, 20);
        typeButtons.clear();

        String query = search == null ? "" : search.getValue();
        search = new EditBox(font, panel.x() + 16, panel.y() + 63, split - panel.x() - 40, 10, text("search"));
        search.setBordered(false);
        search.setTextColor(Color.TEXT.value());
        search.setMaxLength(128);
        search.setValue(query);
        search.setResponder(unused -> { candidateScroll.reset(); filterCatalog(); updateTypeControls(); });
        addRenderableWidget(search);

        int tabY = panel.y() + 31, tabW = (split - panel.x() - 16) / 4;
        for (int i = 0; i < TAB_TYPES.length; i++) {
            VoidUpgradeRule.Type type = TAB_TYPES[i];
            int w = tabW - 2;
            var tab = new VoidButton(panel.x() + 9 + tabW * i, tabY, w, 22, typeLabel(type), button -> {
                selectedType = type;
                candidateScroll.reset();
                updateTypeControls();
                rebuildCatalog();
            }, false);
            typeButtons.put(type, addRenderableWidget(tab));
        }

        nameAddButton = addRenderableWidget(new VoidButton(split - 31, panel.y() + 56, 22, 22,
                text("name.add"), button -> addNameRule(), true));
        nameAddButton.setTooltip(Tooltip.create(text("name.add")));

        int optionW = rightWidth / 3;
        addRenderableWidget(new MatchCheckbox(split + 8, optionW, "nbt", matchNbt, v -> matchNbt = v));
        addRenderableWidget(new MatchCheckbox(split + 8 + optionW, optionW, "damage", matchDamage, v -> matchDamage = v));
        addRenderableWidget(new MatchCheckbox(split + 8 + optionW * 2, optionW, "enchantments", matchEnchantments, v -> matchEnchantments = v));
        back = addRenderableWidget(new VoidButton(panel.right() - 74, panel.y() + 5, 18, 18,
                Component.literal("↶"), b -> restore(undo, redo), false));
        forward = addRenderableWidget(new VoidButton(panel.right() - 52, panel.y() + 5, 18, 18,
                Component.literal("↷"), b -> restore(redo, undo), false));
        back.setTooltip(Tooltip.create(Component.literal("Ctrl + Z")));
        forward.setTooltip(Tooltip.create(Component.literal("Ctrl + Y")));
        clear = addRenderableWidget(new VoidButton(panel.right() - 50, panel.y() + 30, 40, 18,
                text("clear"), b -> { confirming = true; setFocused(null); }, false));
        rebuildRules();

        var done = new VoidButton(panel.right() - 76, panel.bottom() - 23, 64, 20,
                Component.translatable("gui.done"), button -> onClose(), false);
        done.selected = true;
        addRenderableWidget(done);
        addRenderableWidget(new VoidButton(panel.right() - 30, panel.y() + 5, 18, 18,
                Component.translatable("rsi.control_center.close.title"), button -> {
                    if (confirming) return;
                    saveConfigOnce();
                    CloseToGame.close(minecraft);
                }, true));

        updateTypeControls();
        if (!filtered) rebuildCatalog(); else filterCatalog();
        syncScroll(ruleScroll, rules.size());
    }

    private void rebuildCatalog() {
        filtered = false;
        catalog.clear();
        switch (selectedType) {
            case ITEM -> buildItemCatalog();
            case TAG -> BuiltInRegistries.ITEM.getTagNames()
                    .map(tag -> tag.location())
                    .sorted(Comparator.comparing(ResourceLocation::toString))
                    .forEach(id -> catalog.add(new Candidate(Component.literal("#" + id),
                            id.toString(), VoidUpgradeRule.tag(id), ItemStack.EMPTY)));
            case MOD -> ModList.get().getMods().stream()
                    .sorted(Comparator.comparing(info -> info.getDisplayName().toLowerCase(Locale.ROOT)))
                    .forEach(info -> catalog.add(new Candidate(Component.literal(info.getDisplayName()),
                            info.getModId(), VoidUpgradeRule.mod(info.getModId()), ItemStack.EMPTY)));
            case NAME, EQUIPMENT -> { }
        }
        filterCatalog();
        indexPinyinAsync();
    }

    private void buildItemCatalog() {
        Set<String> seen = new HashSet<>();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            for (ItemStack stack : mc.player.getInventory().items) addItemCandidate(stack, seen);
            addItemCandidate(mc.player.getOffhandItem(), seen);
        }
        BuiltInRegistries.ITEM.stream()
                .filter(item -> item != Items.AIR)
                .sorted(Comparator.comparing(item -> {
                    ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                    return id == null ? "" : id.toString();
                }))
                .forEach(item -> addItemCandidate(item.getDefaultInstance(), seen));
    }

    private void addItemCandidate(ItemStack stack, Set<String> seen) {
        if (stack.isEmpty()) return;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null || ("rs_integration".equals(id.getNamespace()) && "rs_void_upgrade".equals(id.getPath()))) return;
        if (!seen.add(id + "|" + (stack.hasTag() ? stack.getTag().toString() : ""))) return;
        ItemStack icon = stack.copyWithCount(1);
        catalog.add(new Candidate(icon.getHoverName(), id.toString(), VoidUpgradeRule.item(icon), icon));
    }

    private void updateTypeControls() {
        if (search == null || nameAddButton == null) return;
        boolean nameMode = selectedType == VoidUpgradeRule.Type.NAME;
        nameAddButton.visible = nameMode;
        nameAddButton.active = nameMode && !search.getValue().isBlank()
                && rules.size() < VoidUpgradeConfig.MAX_RULES
                && !rules.contains(VoidUpgradeRule.name(search.getValue().strip()));
        search.setWidth(split - panel.x() - (nameMode ? 70 : 46));
        typeButtons.forEach((type, button) -> button.selected = type == selectedType);
    }

    private void addNameRule() {
        if (search == null) return;
        String value = search.getValue().strip();
        if (value.isEmpty()) return;
        addRule(VoidUpgradeRule.name(value));
        search.setValue("");
    }

    private void filterCatalog() {
        visible.clear();
        if (search == null) return;
        String stripped = search.getValue().strip();
        String query = stripped.toLowerCase(Locale.ROOT);
        if (selectedType == VoidUpgradeRule.Type.NAME) {
            if (!query.isEmpty()) {
                visible.add(new Candidate(Component.literal(stripped), stripped,
                        VoidUpgradeRule.name(stripped), ItemStack.EMPTY));
            }
            candidateScroll.reset();
            syncScroll(candidateScroll, visible.size());
            return;
        }
        for (Candidate candidate : catalog) {
            if (query.isEmpty() || candidate.matches(query)) visible.add(candidate);
        }
        syncScroll(candidateScroll, visible.size());
    }

    private Rect2i physical(UiRect rect) {
        return new Rect2i(Math.round(rect.x() * scale), Math.round(rect.y() * scale),
                Math.round(rect.w() * scale), Math.round(rect.h() * scale));
    }

    public Rect2i getGhostIngredientArea() { return physical(confirming ? UiRect.EMPTY : drop); }
    public Rect2i getProbeArea() { return physical(confirming ? UiRect.EMPTY : preview); }
    public Rect2i getRuleArea() { return physical(confirming ? UiRect.EMPTY : new UiRect(split + 8, rightTop, rightWidth, preview.y() - rightTop)); }
    public int getPanelLeft() { return Math.round(panel.x() * scale); }
    public int getPanelTop() { return Math.round(panel.y() * scale); }
    public int getPanelWidth() { return Math.round(panel.w() * scale); }
    public int getPanelHeight() { return Math.round(panel.h() * scale); }

    public void testStack(ItemStack stack) {
        probe = stack.copyWithCount(1);
        match();
    }

    public void addStack(ItemStack stack) { addRule(VoidUpgradeRule.item(stack)); }

    public void acceptGhostIngredient(ItemStack stack) {
        testStack(stack);
        if (selectedType == VoidUpgradeRule.Type.TAG) {
            buildTagCatalogFor(stack);
            return;
        }
        addStack(stack);
        if (selectedType == VoidUpgradeRule.Type.ITEM) return;
        selectedType = VoidUpgradeRule.Type.ITEM;
        updateTypeControls();
        rebuildCatalog();
    }

    private void buildTagCatalogFor(ItemStack stack) {
        filtered = true;
        catalog.clear();
        search.setValue("");
        ItemStack icon = stack.copyWithCount(1);
        stack.getTags().map(tag -> tag.location())
                .sorted(Comparator.comparing(ResourceLocation::toString))
                .forEach(id -> catalog.add(new Candidate(Component.literal("#" + id),
                        icon.getHoverName().getString(), VoidUpgradeRule.tag(id), icon)));
        candidateScroll.reset();
        filterCatalog();
        indexPinyinAsync();
    }

    private void addRule(VoidUpgradeRule rule) {
        if (rule != null && rules.size() < VoidUpgradeConfig.MAX_RULES && !rules.contains(rule)) {
            checkpoint();
            rules.add(rule);
            rebuildRules();
            syncScroll(ruleScroll, rules.size());
            ruleScroll.setOffset(Integer.MAX_VALUE);
            updateTypeControls();
        }
    }

    private void saveConfigOnce() {
        if (configSaved) return;
        configSaved = true;
        VoidUpgradeConfig config = new VoidUpgradeConfig(matchNbt, matchDamage, matchEnchantments, rules);
        NetworkHandler.CHANNEL.sendToServer(target == SaveVoidUpgradeConfigPacket.Target.MENU_SLOT
                ? SaveVoidUpgradeConfigPacket.menuSlot(targetSlot, config)
                : SaveVoidUpgradeConfigPacket.hand(target == SaveVoidUpgradeConfigPacket.Target.MAIN_HAND
                        ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND, config));
    }

    private VoidUpgradeConfig snapshot() {
        return new VoidUpgradeConfig(matchNbt, matchDamage, matchEnchantments, rules);
    }

    private void checkpoint() {
        if (undo.size() >= 64) undo.removeLast();
        undo.push(snapshot());
        redo.clear();
    }

    private void restore(ArrayDeque<VoidUpgradeConfig> from, ArrayDeque<VoidUpgradeConfig> to) {
        if (from.isEmpty()) return;
        to.push(snapshot());
        var state = from.pop();
        matchNbt = state.matchNbt();
        matchDamage = state.matchDamage();
        matchEnchantments = state.matchEnchantments();
        rules.clear();
        rules.addAll(state.rules());
        for (var widget : children()) if (widget instanceof MatchCheckbox check) {
            boolean enabled = switch (check.option) {
                case "nbt" -> matchNbt;
                case "damage" -> matchDamage;
                default -> matchEnchantments;
            };
            check.sync(enabled);
        }
        rebuildRules();
    }

    private void match() {
        matched = rules.stream().anyMatch(r -> r.matches(probe, matchNbt, matchDamage, matchEnchantments));
    }

    private void rebuildRules() {
        cachedRules.clear();
        for (var rule : rules) cachedRules.add(new Candidate(ruleName(rule), rule.value(), rule, iconFor(rule)));
        match();
        syncScroll(ruleScroll, rules.size());
        updateTypeControls();
    }

    @Override
    public void render(GuiGraphics source, int mx, int my, float partial) {
        renderBackground(source);
        if (canvas == null || !canvas.matches(source, scale, logicalWidth, logicalHeight))
            canvas = new PlanGraphics(source, scale, logicalWidth, logicalHeight);
        canvas.draw(source, g -> draw(g, canvas.hover(mx, true), canvas.hover(my, false), partial));
    }

    private void label(GuiGraphics g, String value, int x, int y, int max, int ink) {
        g.drawString(font, UiDraw.ellipsize(font, value, max), x, y, ink, false);
    }

    private void draw(GuiGraphics g, int mx, int my, float partial) {
        hoveredTooltip = List.of();
        int x = panel.x(), y = panel.y(), bottom = panel.bottom(), right = panel.right();
        int leftWidth = split - x;
        PlanSurface.frame(g, x, y, panel.w(), panel.h(), Color.PANEL.value(), Color.BORDER.value());
        int rim = PlanSurface.frameInset();
        g.fill(x + rim, y + 27, split, bottom - 27, Color.BACKGROUND.value());
        PlanSurface.line(g, split, y + 27, split, bottom - 27, Color.BORDER.value());
        PlanSurface.line(g, x + rim, y + 27, right - rim, y + 27, Color.BORDER.value());
        PlanSurface.line(g, x + rim, bottom - 27, right - rim, bottom - 27, Color.BORDER.value());
        g.renderItem(logo, x + 9, y + 6);
        PlanSurface.strong(g, font, title.getString(), x + 30, y + 10, Color.TEXT.value());
        UiRect frame = searchFrame();
        PlanSurface.button(g, frame.x(), frame.y(), frame.w(), frame.h(), Color.SURFACE.value(), search.isFocused() ? Color.ACCENT.value() : Color.BORDER.value());
        search.setTextColor(Color.TEXT.value());
        if (search.getValue().isEmpty()) {
            if (!search.isFocused()) label(g, text(nameAddButton.visible ? "name.hint" : "search").getString(),
                    search.getX(), search.getY(), search.getWidth(), Color.MUTED.value());
            label(g, "/", frame.right() - 12, frame.y() + 7, 10, Color.MUTED.value());
        }
        else drawCross(g, frame.right() - 13, frame.y() + 7, Color.MUTED.value());
        label(g, typeLabel(selectedType).getString() + "   " + visible.size(), x + 9, leftTop - 15, leftWidth - 60, Color.TEXT.value());
        if (filtered) label(g, text("all").getString(), split - 49, leftTop - 15, 40, Color.ACCENT.value());
        label(g, text("rules_title", rules.size(), VoidUpgradeConfig.MAX_RULES).getString(),
                split + 8, y + 36, rightWidth - 44, Color.TEXT.value());
        int hoverX = confirming || draggingItem ? -999 : mx;
        drawList(g, true, hoverX, my);
        drawList(g, false, hoverX, my);
        for (int i = 0; i < rack.size(); i++) {
            int sx = panel.x() + 9 + i * 20;
            PlanSurface.button(g, sx, drop.y() + 1, 18, 18, Color.SURFACE.value(), Color.BORDER.value());
            g.renderItem(rack.get(i), sx + 1, drop.y() + 2);
            if (rackIndex(hoverX, my) == i) hoveredTooltip = List.of(rack.get(i).getHoverName(), text("jei_drop"));
        }
        PlanSurface.button(g, drop.x(), drop.y(), drop.w(), drop.h(), Color.BACKGROUND.value(), drop.contains(mx, my) ? Color.ACCENT.value() : Color.BORDER.value());
        UiDraw.centeredText(g, font, UiDraw.ellipsize(font, text("drop").getString(), drop.w() - 4), drop, Color.ACCENT.value());
        if (drop.contains(hoverX, my)) hoveredTooltip = List.of(text("jei_drop"), text("jei_container_warning").copy().withStyle(ChatFormatting.GOLD));
        int px = preview.x(), py = preview.y();
        PlanSurface.button(g, px, py, rightWidth, preview.h(), Color.SURFACE.value(), preview.contains(mx, my) ? Color.ACCENT.value() : Color.BORDER.value());
        label(g, text("probe").getString(), px + 5, py + 4, rightWidth - 10, Color.MUTED.value());
        g.renderItem(probe, px + 4, py + 15);
        label(g, probe.getHoverName().getString(), px + 23, py + 19, rightWidth - 68, Color.TEXT.value());
        label(g, text(matched ? "destroy" : "keep").getString(), preview.right() - 42, py + 19, 39, matched ? Color.ERROR.value() : Color.READY.value());
        if (preview.contains(hoverX, my)) hoveredTooltip = List.of(probe.getHoverName(), text("probe.help"));
        label(g, Component.translatable("item.rs_integration.rs_void_upgrade.guide.detail_4").getString(),
                x + 10, bottom - 17, panel.w() - 100, Color.ERROR.value());
        back.active = !undo.isEmpty();
        forward.active = !redo.isEmpty();
        clear.active = !rules.isEmpty();
        super.render(g, hoverX, my, partial);
        if (confirming) {
            PlanGraphics.renderLayer(g, 350, () -> {
                g.fill(0, 0, logicalWidth, logicalHeight, Color.SHADOW.value());
                UiRect box = confirmation();
                PlanSurface.frame(g, box.x(), box.y(), box.w(), box.h(), Color.PANEL.value(), Color.BORDER.value());
                UiDraw.centeredText(g, font, text("confirm", rules.size()).getString(), box.top(36), Color.TEXT.value());
                for (int i = 0; i < 2; i++) {
                    UiRect btn = confirmButton(i);
                    PlanSurface.button(g, btn.x(), btn.y(), btn.w(), btn.h(), i == 0 ? Color.SURFACE.value() : Color.ERROR_SURFACE.value(), btn.contains(mx, my) ? Color.ACCENT.value() : Color.BORDER.value());
                    UiDraw.centeredText(g, font, (i == 0 ? Component.translatable("gui.cancel") : text("clear")).getString(), btn, Color.TEXT.value());
                }
            });
        } else if (draggingItem) PlanGraphics.renderLayer(g, 300, () -> g.renderItem(pressed.icon, mx - 8, my - 8));
        else if (!hoveredTooltip.isEmpty())
            g.renderTooltip(font, hoveredTooltip.stream().map(Component::getVisualOrderText).toList(), mx, my);
    }

    private UiRect confirmation() { return UiRect.centered(logicalWidth, logicalHeight, 216, 67); }
    private UiRect confirmButton(int i) { return new UiRect(confirmation().x() + 14 + i * 98, confirmation().y() + 36, 90, 21); }

    private void drawList(GuiGraphics g, boolean left, int mx, int my) {
        var list = left ? visible : cachedRules;
        var scroll = left ? candidateScroll : ruleScroll;
        int columns = left ? cols : 1, top = left ? leftTop : rightTop;
        int start = left ? panel.x() + 9 : split + 8;
        int rows = rows(left), first = scroll.offset() / stride * columns;
        if (list.isEmpty()) {
            String key = left ? selectedType == VoidUpgradeRule.Type.NAME ? "name.empty" : "empty_candidates" : "empty_rules";
            label(g, text(key).getString(), start, top + 6, left ? cellWidth * cols : rightWidth, Color.MUTED.value());
        }
        for (int j = 0; j < rows * columns && first + j < list.size(); j++) {
            Candidate entry = list.get(first + j);
            int x = start + j % columns * cellWidth, y = top + j / columns * stride;
            int w = left ? cellWidth - 4 : rightWidth;
            boolean hover = new UiRect(x, y, w, stride - 3).contains(mx, my);
            boolean has = left && rules.contains(entry.rule);
            PlanSurface.button(g, x, y, w, stride - 3, has ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.SURFACE.value(), hover || has ? Color.ACCENT.value() : Color.BORDER.value());
            int middle = y + (stride - 3) / 2;
            if (!entry.icon.isEmpty()) g.renderItem(entry.icon, x + 4, middle - 8);
            else label(g, switch (entry.rule.type()) { case TAG -> "#"; case MOD -> "@"; default -> "T"; }, x + 8, middle - 4, 12, Color.ACCENT.value());
            int badge = !left && w > 145 ? 37 : 0;
            int max = w - 42 - badge;
            label(g, entry.displayName, x + 23, stride >= 30 ? y + 5 : middle - 4, max, Color.TEXT.value());
            if (stride >= 30) label(g, entry.detail, x + 23, y + 16, max, Color.MUTED.value());
            if (badge > 0) label(g, typeLabel(entry.rule.type()).getString(), x + w - 51, middle - 4, 32, Color.ACCENT.value());
            if (!left) drawCross(g, x + w - 13, middle - 3, hover && mx >= x + w - 18 ? Color.ERROR.value() : Color.MUTED.value());
            else if (!has) drawPlus(g, x + w - 13, middle - 3, hover ? Color.READY.value() : Color.MUTED.value());
            else PlanControlIcon.CHECK.paint(g, x + w - 10, middle, 10, Color.READY.value());
            if (hover) hoveredTooltip = left ? candidateTooltip(entry) : List.of(entry.name, typeLabel(entry.rule.type()), text("remove"));
        }
        UiDraw.scrollbar(g, scroll, (left ? split : panel.right()) - 6, top, rows * stride - 3, 2, 12, Color.BORDER.value(), Color.ACCENT.value());
    }

    private int rackIndex(double x, double y) {
        int first = panel.x() + 9;
        return x >= first && x < drop.x() && y >= drop.y() && y < drop.bottom() ? (int)(x - first) / 20 : -1;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        double x = mx / scale, y = my / scale;
        if (confirming) {
            if (button == 0 && confirmButton(1).contains(x, y)) {
                checkpoint();
                rules.clear();
                rebuildRules();
                confirming = false;
            } else if (confirmButton(0).contains(x, y)) confirming = false;
            return true;
        }
        if (button == 0 && searchFrame().contains(x, y)) {
            setFocused(search);
            if (x >= searchFrame().right() - 17) search.setValue("");
            return search.mouseClicked(Math.max(search.getX(), Math.min(x, search.getX() + search.getWidth() - 1)), search.getY() + 2, button);
        }
        if (super.mouseClicked(x, y, button)) return true;
        if (button != 0) return false;
        setFocused(null);
        if (preview.contains(x, y)) {
            var pool = selectedType == VoidUpgradeRule.Type.ITEM ? catalog : List.<Candidate>of();
            int i = 0;
            while (i < pool.size() && !ItemStack.isSameItemSameTags(pool.get(i).icon, probe)) i++;
            if (!pool.isEmpty()) testStack(pool.get(i + 1 >= pool.size() ? 0 : i + 1).icon);
            else if (!rack.isEmpty()) {
                int index = 0;
                while (index < rack.size() && !ItemStack.isSameItemSameTags(rack.get(index), probe)) index++;
                testStack(rack.get(index + 1 >= rack.size() ? 0 : index + 1));
            }
            return true;
        }
        if (filtered && new UiRect(split - 49, leftTop - 18, 44, 16).contains(x, y)) { rebuildCatalog(); return true; }
        pressX = x;
        pressY = y;
        int rackSlot = rackIndex(x, y);
        if (rackSlot >= 0) {
            ItemStack stack = rack.get(rackSlot);
            pressed = new Candidate(stack.getHoverName(), "", VoidUpgradeRule.item(stack), stack);
            return true;
        }
        boolean left = x < split;
        int top = left ? leftTop : rightTop;
        if (y < top || y >= top + rows(left) * stride || (y - top) % stride >= stride - 3) return false;
        int row = (int)((y - top) / stride);
        if (left && x >= panel.x() + 9 && x < panel.x() + 9 + cols * cellWidth) {
            int dx = (int)x - panel.x() - 9;
            if (dx % cellWidth >= cellWidth - 4) return false;
            int index = (candidateScroll.offset() / stride + row) * cols + dx / cellWidth;
            if (index < visible.size()) {
                Candidate item = visible.get(index);
                if (item.rule.type() == VoidUpgradeRule.Type.ITEM) pressed = item;
                else if (selectedType == VoidUpgradeRule.Type.NAME) addNameRule();
                else addRule(item.rule);
            }
            return true;
        }
        if (x >= panel.right() - 28 && x < panel.right() - 10) {
            int index = ruleScroll.offset() / stride + row;
            if (index < rules.size()) {
                checkpoint();
                rules.remove(index);
                rebuildRules();
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (confirming) return true;
        if (pressed != null && button == 0) {
            if (Math.abs(x / scale - pressX) + Math.abs(y / scale - pressY) > 3) draggingItem = true;
            return true;
        }
        return super.mouseDragged(x / scale, y / scale, button, dx / scale, dy / scale);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (confirming) return true;
        if (pressed != null && button == 0) {
            var entry = pressed;
            pressed = null;
            x /= scale;
            y /= scale;
            if (preview.contains(x, y)) testStack(entry.icon);
            else if (drop.contains(x, y) || !draggingItem && entry.detail.isEmpty()) acceptGhostIngredient(entry.icon);
            else if (!draggingItem || x >= split && x < panel.right() && y >= rightTop && y < preview.y()) addRule(entry.rule);
            draggingItem = false;
            return true;
        }
        return super.mouseReleased(x / scale, y / scale, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (confirming) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) confirming = false;
            return true;
        }
        if (search.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE && !search.getValue().isEmpty()) { search.setValue(""); return true; }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                if (selectedType == VoidUpgradeRule.Type.NAME) addNameRule();
                else if (visible.size() == 1) addRule(visible.get(0).rule);
                return true;
            }
        } else if (hasControlDown()) {
            if (keyCode == GLFW.GLFW_KEY_Z) { restore(undo, redo); return true; }
            if (keyCode == GLFW.GLFW_KEY_Y) { restore(redo, undo); return true; }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override public boolean charTyped(char ch, int modifiers) {
        if (confirming) return true;
        if (ch == '/' && !search.isFocused()) { setFocused(search); return true; }
        return super.charTyped(ch, modifiers);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        if (confirming) return true;
        double x = mx / scale, y = my / scale;
        boolean left = x < split;
        int top = left ? leftTop : rightTop;
        if (panel.contains(x, y) && y >= top && y < top + rows(left) * stride && delta != 0) {
            (left ? candidateScroll : ruleScroll).wheel(Math.signum(delta), stride);
            return true;
        }
        return super.mouseScrolled(x, y, delta);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override
    public void onClose() {
        if (confirming) { confirming = false; return; }
        saveConfigOnce();
        Minecraft.getInstance().setScreen(parent);
    }

    private int rows(boolean left) {
        return Math.max(1, (left ? drop.y() - leftTop - 2 : preview.y() - rightTop - 2) / stride);
    }

    private void syncScroll(UiScroll scroll, int total) {
        boolean left = scroll == candidateScroll;
        int columns = left ? cols : 1;
        scroll.setExtent((total + columns - 1) / columns * stride, rows(left) * stride);
    }

    private UiRect searchFrame() {
        return new UiRect(search.getX() - 7, search.getY() - 7, search.getWidth() + 28, 22);
    }

    private static Component optionLabel(String option, boolean enabled) {
        return text("option." + option, text("option." + (enabled ? "match" : "ignore")));
    }

    private static Component typeLabel(VoidUpgradeRule.Type type) {
        return type == VoidUpgradeRule.Type.ITEM ? SharedText.ITEMS.text()
                : text("type." + type.name().toLowerCase(Locale.ROOT));
    }

    private static Component ruleName(VoidUpgradeRule rule) {
        return switch (rule.type()) {
            case ITEM -> {
                ItemStack icon = iconFor(rule);
                yield icon.isEmpty() ? Component.literal(rule.value()) : icon.getHoverName();
            }
            case TAG -> Component.literal("#" + rule.value());
            case MOD -> ModList.get().getModContainerById(rule.value())
                    .map(c -> Component.literal(c.getModInfo().getDisplayName()))
                    .orElse(Component.literal(rule.value()));
            case NAME -> Component.literal(rule.value());
            case EQUIPMENT -> text("equipment." + rule.value());
        };
    }

    private static ItemStack iconFor(VoidUpgradeRule rule) {
        if (rule.type() != VoidUpgradeRule.Type.ITEM) return ItemStack.EMPTY;
        ResourceLocation id = ResourceLocation.tryParse(rule.value());
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null || item == Items.AIR) return ItemStack.EMPTY;
        ItemStack stack = item.getDefaultInstance();
        if (rule.itemNbt() != null) stack.setTag(rule.itemNbt().copy());
        return stack;
    }

    private static List<Component> candidateTooltip(Candidate candidate) {
        List<Component> tooltip = new ArrayList<>(3);
        tooltip.add(candidate.name);
        tooltip.add(Component.literal(candidate.detail).withStyle(ChatFormatting.DARK_GRAY));
        if (candidate.rule.itemNbt() != null) {
            tooltip.add(text("has_nbt").copy().withStyle(ChatFormatting.GOLD));
        }
        return tooltip;
    }

    private static void drawPlus(GuiGraphics g, int x, int y, int color) {
        PlanControlIcon.PLUS.paint(g, x + 3, y + 3, 10, color);
    }

    private static void drawCross(GuiGraphics g, int x, int y, int color) {
        PlanControlIcon.CLOSE.paint(g, x + 3, y + 3, 10, color);
    }

    private static Component text(String key, Object... arguments) {
        return Component.translatable("screen.rs_integration.void_upgrade." + key, arguments);
    }

    private final class MatchCheckbox extends Checkbox {
        private final String option;
        private final Consumer<Boolean> setter;

        private MatchCheckbox(int x, int width, String option, boolean selected, Consumer<Boolean> setter) {
            super(x, panel.bottom() - 53, width - 2, 20, text("option." + option + "_label"), selected);
            this.option = option;
            this.setter = setter;
            setTooltip(Tooltip.create(optionLabel(option, selected)));
        }

        @Override
        public void onPress() {
            checkpoint();
            super.onPress();
            setter.accept(selected());
            match();
            setTooltip(Tooltip.create(optionLabel(option, selected())));
        }

        private void sync(boolean enabled) {
            if (enabled != selected()) super.onPress();
            setTooltip(Tooltip.create(optionLabel(option, selected())));
        }

        @Override
        public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY();
            PlanSurface.button(g, x, y, getWidth(), 20, selected() ? Color.SELECTED.value() : Color.SURFACE.value(), WidgetHighlight.visible(this) ? Color.ACCENT.value() : Color.BORDER.value());
            PlanSurface.button(g, x + 4, y + 6, 14, 8, selected() ? Color.PRIMARY.value() : Color.BORDER.value(), 0);
            PlanSurface.button(g, x + (selected() ? 11 : 5), y + 7, 6, 6, selected() ? PlanUiConfig.primaryText() : Color.MUTED.value(), 0);
            label(g, getMessage().getString(), x + 21, y + 6, getWidth() - 22, selected() ? Color.TEXT.value() : Color.MUTED.value());
        }
    }

    private final class VoidButton extends Button {
        private final boolean iconOnly;
        private boolean selected;

        private VoidButton(int x, int y, int width, int height, Component label, OnPress press, boolean iconOnly) {
            super(x, y, width, height, label, press, DEFAULT_NARRATION);
            this.iconOnly = iconOnly;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            boolean header = getY() == panel.y() + 5;
            boolean hovered = active && WidgetHighlight.visible(this);
            int x = getX(), y = getY(), w = getWidth(), h = getHeight();
            boolean primary = selected && y > panel.bottom() - 28;
            int ink = !active ? Color.DISABLED.value() : primary ? PlanUiConfig.primaryText() : selected ? Color.ACCENT.value() : Color.TEXT.value();
            if (!header || hovered) PlanSurface.button(g, x, y, w, h, primary ? Color.PRIMARY.value() : selected || hovered ? Color.SELECTED.value() : Color.SURFACE.value(),
                    primary ? Color.PRIMARY_BORDER.value() : selected || hovered ? Color.ACCENT.value() : Color.BORDER.value());
            if (this == back || this == forward) {
                (this == back ? PlanControlIcon.UNDO : PlanControlIcon.REDO).paint(g, x + w / 2, y + h / 2, 11, ink);
            } else if (iconOnly) {
                if (header) drawCross(g, x + 6, y + 6, ink);
                else drawPlus(g, x + 8, y + 8, ink);
            } else {
                String label = UiDraw.ellipsize(font, getMessage().getString(), w - 12);
                g.drawString(font, label, x + (w - font.width(label)) / 2, y + (h - 8) / 2, ink, false);
            }
            if (isFocused()) g.fill(x + 2, y + h - 2, x + w - 2, y + h - 1, ink);
        }
    }

    private void indexPinyinAsync() {
        int generation = catalogGeneration.incrementAndGet();
        List<Candidate> snapshot = List.copyOf(catalog);
        CompletableFuture.runAsync(() -> snapshot.forEach(Candidate::indexPinyin), PINYIN_INDEXER)
                .thenRun(() -> Minecraft.getInstance().execute(() -> {
                    if (catalogGeneration.get() == generation && Minecraft.getInstance().screen == this) filterCatalog();
                }));
    }

    private static final class Candidate {
        private final Component name;
        private final String detail, displayName;
        private final VoidUpgradeRule rule;
        private final ItemStack icon;
        private volatile String searchText;

        private Candidate(Component name, String detail, VoidUpgradeRule rule, ItemStack icon) {
            this.name = name;
            this.detail = detail;
            this.rule = rule;
            this.icon = icon;
            this.displayName = name.getString();
            this.searchText = (displayName + "\n" + detail).toLowerCase(Locale.ROOT);
        }

        private void indexPinyin() {
            PinyinUtil.SearchForms forms = PinyinUtil.searchForms(displayName);
            searchText = searchText + "\n" + forms.full() + "\n" + forms.initials();
        }

        private boolean matches(String query) { return searchText.contains(query); }
    }
}
