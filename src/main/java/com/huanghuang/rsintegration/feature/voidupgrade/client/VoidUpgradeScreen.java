package com.huanghuang.rsintegration.feature.voidupgrade.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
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
    private static final int PANEL_WIDTH = 440, PANEL_HEIGHT = 268, ROW_HEIGHT = 20;
    private static final int TEXT = 0x414151, MUTED = 0x777586, ACCENT = 0x786294, CYAN = 0x468581;
    private static final VoidUpgradeRule.Type[] TAB_TYPES = {
            VoidUpgradeRule.Type.ITEM, VoidUpgradeRule.Type.TAG, VoidUpgradeRule.Type.MOD, VoidUpgradeRule.Type.NAME
    };
    private static final ResourceLocation NEBULA = new ResourceLocation("rs_integration",
            "textures/gui/disk_tooltip/resonance_nebula.png");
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
        candidateScroll.endDrag(); ruleScroll.endDrag();
        panel = UiRect.centered(width, height, Math.min(PANEL_WIDTH, width - 16), Math.min(PANEL_HEIGHT, height - 16));
        typeButtons.clear();

        String query = search == null ? "" : search.getValue();
        search = new EditBox(font, panel.x() + 49, panel.y() + 43, panel.w() - 68, 10, text("search"));
        search.setBordered(false);
        search.setTextColor(TEXT);
        search.setHint(text("search"));
        search.setMaxLength(128);
        search.setValue(query);
        search.setResponder(unused -> { filterCatalog(); updateTypeControls(); });
        addRenderableWidget(search);

        int tabY = panel.y() + 64, tabW = (panel.w() - 24) / 4;
        for (int i = 0; i < TAB_TYPES.length; i++) {
            VoidUpgradeRule.Type type = TAB_TYPES[i];
            int w = i == TAB_TYPES.length - 1 ? panel.w() - 24 - tabW * 3 : tabW;
            var tab = new VoidButton(panel.x() + 12 + tabW * i, tabY, w, 22, typeLabel(type), button -> {
                selectedType = type;
                candidateScroll.reset();
                updateTypeControls();
                rebuildCatalog();
            }, false);
            tab.setTooltip(Tooltip.create(typeLabel(type)));
            typeButtons.put(type, addRenderableWidget(tab));
        }

        nameAddButton = addRenderableWidget(new VoidButton(panel.right() - 34, panel.y() + 36, 22, 22,
                text("name.add"), button -> addNameRule(), true));
        nameAddButton.setTooltip(Tooltip.create(text("name.add")));

        int optionW = (panel.w() - 108) / 3;
        addRenderableWidget(new MatchCheckbox(panel.x() + 12, optionW, "nbt", matchNbt, v -> matchNbt = v));
        addRenderableWidget(new MatchCheckbox(panel.x() + 12 + optionW, optionW, "damage", matchDamage, v -> matchDamage = v));
        addRenderableWidget(new MatchCheckbox(panel.x() + 12 + optionW * 2, optionW, "enchantments", matchEnchantments, v -> matchEnchantments = v));

        var done = new VoidButton(panel.right() - 76, panel.bottom() - 28, 64, 20,
                Component.translatable("gui.done"), button -> onClose(), false);
        done.selected = true;
        addRenderableWidget(done);
        addRenderableWidget(new VoidButton(panel.right() - 30, panel.y() + 5, 18, 18,
                Component.translatable("gui.done"), button -> onClose(), true))
                .setTooltip(Tooltip.create(Component.translatable("gui.done")));

        updateTypeControls();
        rebuildCatalog();
        syncScroll(ruleScroll, rules.size());
    }

    private void rebuildCatalog() {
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
        search.setWidth(panel.w() - (nameMode ? 96 : 68));
        search.setHint(text(nameMode ? "name.hint" : "search"));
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

    public Rect2i getGhostIngredientArea() { return new Rect2i(panel.x() + 12, panel.y() + 36, 22, 22); }
    public int getPanelLeft() { return panel.x(); }
    public int getPanelTop() { return panel.y(); }
    public int getPanelWidth() { return panel.w(); }
    public int getPanelHeight() { return panel.h(); }

    public void acceptGhostIngredient(ItemStack stack) {
        if (selectedType == VoidUpgradeRule.Type.TAG) {
            buildTagCatalogFor(stack);
            return;
        }
        addRule(VoidUpgradeRule.item(stack));
        selectedType = VoidUpgradeRule.Type.ITEM;
        updateTypeControls();
        rebuildCatalog();
    }

    private void buildTagCatalogFor(ItemStack stack) {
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
            rules.add(rule);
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

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        hoveredTooltip = List.of();
        renderBackground(g);
        g.fill(panel.x() + 3, panel.y() + 4, panel.right() + 3, panel.bottom() + 4, 0x60000000);
        UiDraw.box(g, new UiRect(panel.x() - 1, panel.y() - 1, panel.w() + 2, panel.h() + 2), 0xFFE4E2E9, 0xFF8D859A);
        // 星空只使用图集首帧，作为静态标题底纹。
        g.blit(NEBULA, panel.x(), panel.y(), panel.w(), 28, 0, 0, 512, 256, 2048, 1536);
        g.fill(panel.x(), panel.y(), panel.right(), panel.y() + 28, 0x80252330);
        g.fill(panel.x() + 1, panel.y(), panel.right() - 1, panel.y() + 1, 0xFFB6A3CB);
        g.fill(panel.x(), panel.y() + 27, panel.right(), panel.y() + 28, 0xFFB5A3CA);
        g.renderItem(new ItemStack(Items.ENDER_PEARL), panel.x() + 12, panel.y() + 6);
        g.drawString(font, UiDraw.ellipsize(font, title.getString(), panel.w() - 72), panel.x() + 35, panel.y() + 10, 0xF2EDF8, false);

        UiRect ghost = ghostRect();
        boolean ghostHovered = ghost.contains(mouseX, mouseY);
        UiDraw.box(g, ghost, 0xFFF2EFF6, 0xFFCFC9DB);
        drawPlus(g, ghost.x() + 7, ghost.y() + 7, ghostHovered ? ACCENT : MUTED);
        UiDraw.box(g, searchFrame(), 0xFFF7F6FA, search.isFocused() ? 0xFF786294 : 0xFFA9A2B5);

        int split = panel.x() + panel.w() / 2;
        g.fill(split, panel.y() + 94, split + 1, panel.bottom() - 37, 0xFFC2BDCE);
        g.drawString(font, typeLabel(selectedType), panel.x() + 12, panel.y() + 94, MUTED, false);
        g.drawString(font, UiDraw.ellipsize(font, text("rules_title", rules.size(), VoidUpgradeConfig.MAX_RULES).getString(),
                panel.w() / 2 - 20), split + 9, panel.y() + 94, MUTED, false);

        int rowsTop = panel.y() + 106, rows = visibleRows(), rowW = panel.w() / 2 - 22;
        int candFirst = candidateScroll.offset() / ROW_HEIGHT, ruleFirst = ruleScroll.offset() / ROW_HEIGHT;
        for (int row = 0; row < rows && candFirst + row < visible.size(); row++) {
            renderCandidate(g, visible.get(candFirst + row), panel.x() + 12, rowsTop + row * ROW_HEIGHT, rowW, mouseX, mouseY);
        }
        for (int row = 0; row < rows && ruleFirst + row < rules.size(); row++) {
            renderRule(g, rules.get(ruleFirst + row), split + 9, rowsTop + row * ROW_HEIGHT,
                    panel.w() - panel.w() / 2 - 21, mouseX, mouseY);
        }
        if (visible.isEmpty()) {
            Component empty = text(selectedType == VoidUpgradeRule.Type.NAME ? "name.empty" : "empty_candidates");
            g.drawString(font, UiDraw.ellipsize(font, empty.getString(), rowW - 8), panel.x() + 16, rowsTop + 12, MUTED, false);
        }
        if (rules.isEmpty()) {
            g.drawString(font, UiDraw.ellipsize(font, text("empty_rules").getString(), rowW - 8), split + 13, rowsTop + 12, MUTED, false);
        }
        int trackH = rows * ROW_HEIGHT - 2;
        UiDraw.scrollbar(g, candidateScroll, split - 6, rowsTop, trackH, 2, 12, 0xFFCDC6D8, 0xFF8C78A5);
        UiDraw.scrollbar(g, ruleScroll, panel.right() - 6, rowsTop, trackH, 2, 12, 0xFFCDC6D8, 0xFF8C78A5);

        int footerY = panel.bottom() - 33;
        g.fill(panel.x(), footerY, panel.right(), panel.bottom(), 0xFFD6D2DF);
        g.fill(panel.x() + 12, footerY, panel.right() - 12, footerY + 1, 0xFFBEB6CA);
        super.render(g, mouseX, mouseY, partialTick);

        if (ghostHovered) {
            hoveredTooltip = List.of(text("jei_drop"), text("jei_container_warning").copy().withStyle(ChatFormatting.GOLD));
        }
        if (!hoveredTooltip.isEmpty()) {
            g.renderTooltip(font, hoveredTooltip.stream().map(Component::getVisualOrderText).toList(), mouseX, mouseY);
        }
    }

    private void renderCandidate(GuiGraphics g, Candidate candidate, int x, int y, int width, int mouseX, int mouseY) {
        boolean hovered = new UiRect(x, y, width, 18).contains(mouseX, mouseY);
        g.fill(x, y, x + width, y + 18, hovered ? 0xFFD5E5E2 : 0xFFF0EEF4);
        if (hovered) g.fill(x, y + 2, x + 2, y + 16, 0xFF468581);
        drawRowContent(g, candidate.icon, candidate.name, x, y, width, 18);
        if (rules.contains(candidate.rule)) {
            int cx = x + width - 11;
            g.fill(cx, y + 9, cx + 3, y + 10, 0xFF468581);
            g.fill(cx + 2, y + 8, cx + 5, y + 9, 0xFF468581);
            g.fill(cx + 4, y + 6, cx + 6, y + 8, 0xFF468581);
        } else {
            drawPlus(g, x + width - 12, y + 5, hovered ? CYAN : 0xA6A2B0);
        }
        if (hovered) hoveredTooltip = candidateTooltip(candidate);
    }

    private void renderRule(GuiGraphics g, VoidUpgradeRule rule, int x, int y, int width, int mouseX, int mouseY) {
        boolean hovered = new UiRect(x, y, width, 18).contains(mouseX, mouseY);
        boolean removeHovered = new UiRect(x + width - 17, y, 17, 18).contains(mouseX, mouseY);
        g.fill(x, y, x + width, y + 18, hovered ? 0xFFE3DDEC : 0xFFF0EEF4);
        Component label = ruleName(rule);
        drawRowContent(g, iconFor(rule), label, x, y, width, 20);
        if (removeHovered) g.fill(x + width - 17, y, x + width, y + 18, 0xFFE6C9CD);
        drawCross(g, x + width - 12, y + 6, removeHovered ? 0xA54050 : 0x9D819C);
        if (hovered) {
            List<Component> lines = new ArrayList<>(3);
            lines.add(label);
            lines.add(typeLabel(rule.type()).copy().withStyle(ChatFormatting.GRAY));
            if (removeHovered) lines.add(text("remove").copy().withStyle(ChatFormatting.RED));
            hoveredTooltip = lines;
        }
    }

    private void drawRowContent(GuiGraphics g, ItemStack icon, Component label, int x, int y, int width, int rightReserve) {
        int textX = x + 4;
        if (!icon.isEmpty()) {
            g.renderItem(icon, x + 1, y + 1);
            textX = x + 20;
        }
        g.drawString(font, UiDraw.ellipsize(font, label.getString(), width - (textX - x) - rightReserve),
                textX, y + 5, TEXT, false);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            int trackHeight = visibleRows() * ROW_HEIGHT - 2;
            int top = panel.y() + 106;
            int split = panel.x() + panel.w() / 2;
            if (candidateScroll.beginDrag(new UiRect(split - 9, top, 8, trackHeight),
                    candidateScroll.thumbHeight(trackHeight, 12), mouseX, mouseY)
                    || ruleScroll.beginDrag(new UiRect(panel.right() - 9, top, 8, trackHeight),
                    ruleScroll.thumbHeight(trackHeight, 12), mouseX, mouseY)) return true;
        }
        if (button == 0 && searchFrame().contains(mouseX, mouseY)) {
            setFocused(search);
            return search.mouseClicked(Math.max(search.getX(), Math.min(mouseX, search.getX() + search.getWidth() - 1)),
                    search.getY() + 2, button);
        }
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (button != 0) return false;
        int rowsTop = panel.y() + 106;
        if (mouseY < rowsTop || mouseY >= rowsTop + visibleRows() * ROW_HEIGHT) return false;
        int row = (int) ((mouseY - rowsTop) / ROW_HEIGHT);
        if ((mouseY - rowsTop) % ROW_HEIGHT >= 18) return false;
        int split = panel.x() + panel.w() / 2;
        if (mouseX >= panel.x() + 12 && mouseX < split - 10) {
            int index = candidateScroll.offset() / ROW_HEIGHT + row;
            if (index < visible.size()) addRule(visible.get(index).rule);
            return true;
        }
        if (mouseX >= panel.right() - 29 && mouseX < panel.right() - 12) {
            int index = ruleScroll.offset() / ROW_HEIGHT + row;
            if (index < rules.size()) {
                rules.remove(index);
                syncScroll(ruleScroll, rules.size());
                updateTypeControls();
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (selectedType == VoidUpgradeRule.Type.NAME && search != null && search.isFocused()
                && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            addNameRule();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if (button == 0 && (candidateScroll.drag(mouseY) || ruleScroll.drag(mouseY))) return true;
        return super.mouseDragged(mouseX, mouseY, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        boolean released = false;
        if (button == 0) { released = candidateScroll.endDrag(); released |= ruleScroll.endDrag(); }
        return super.mouseReleased(mouseX, mouseY, button) || released;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        UiRect listArea = new UiRect(panel.x() + 12, panel.y() + 106, panel.w() - 24, visibleRows() * ROW_HEIGHT);
        if (!listArea.contains(mouseX, mouseY) || delta == 0) return super.mouseScrolled(mouseX, mouseY, delta);
        UiScroll targetScroll = mouseX < panel.x() + panel.w() / 2 ? candidateScroll : ruleScroll;
        targetScroll.wheel(Math.signum(delta), ROW_HEIGHT);
        return true;
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override
    public void onClose() {
        saveConfigOnce();
        Minecraft.getInstance().setScreen(parent);
    }

    private int visibleRows() { return Math.max(1, (panel.h() - 143) / ROW_HEIGHT); }
    private void syncScroll(UiScroll scroll, int total) { scroll.setExtent(total * ROW_HEIGHT, visibleRows() * ROW_HEIGHT); }
    private UiRect ghostRect() { return new UiRect(panel.x() + 12, panel.y() + 36, 22, 22); }
    private UiRect searchFrame() { return new UiRect(search.getX() - 7, search.getY() - 7, search.getWidth() + 14, 22); }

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
        int ink = 0xFF000000 | color;
        g.fill(x, y + 3, x + 7, y + 4, ink);
        g.fill(x + 3, y, x + 4, y + 7, ink);
    }

    private static void drawCross(GuiGraphics g, int x, int y, int color) {
        int ink = 0xFF000000 | color;
        for (int i = 0; i < 7; i++) {
            g.fill(x + i, y + i, x + i + 1, y + i + 1, ink);
            g.fill(x + 6 - i, y + i, x + 7 - i, y + i + 1, ink);
        }
    }

    private static Component text(String key, Object... arguments) {
        return Component.translatable("screen.rs_integration.void_upgrade." + key, arguments);
    }

    private final class MatchCheckbox extends Checkbox {
        private final String option;
        private final Consumer<Boolean> setter;

        private MatchCheckbox(int x, int width, String option, boolean selected, Consumer<Boolean> setter) {
            super(x, panel.bottom() - 28, width, 20, text("option." + option + "_label"), selected);
            this.option = option;
            this.setter = setter;
            setTooltip(Tooltip.create(optionLabel(option, selected)));
        }

        @Override
        public void onPress() {
            super.onPress();
            setter.accept(selected());
            setTooltip(Tooltip.create(optionLabel(option, selected())));
        }

        @Override
        public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY() + 4;
            int edge = selected() || isHoveredOrFocused() ? ACCENT : 0xA49AAD;
            UiDraw.box(g, new UiRect(x, y, 12, 12), selected() ? 0xFF786294 : 0xFFF1EEF5, 0xFF000000 | edge);
            if (selected()) {
                g.fill(x + 3, y + 6, x + 6, y + 8, 0xFFF5EFFB);
                g.fill(x + 5, y + 4, x + 8, y + 7, 0xFFF5EFFB);
            }
            g.drawString(font, UiDraw.ellipsize(font, getMessage().getString(), getWidth() - 18),
                    x + 17, getY() + 6, TEXT, false);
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
            boolean hovered = active && isHoveredOrFocused();
            int x = getX(), y = getY(), w = getWidth(), h = getHeight();
            int ink = !active ? 0xA29BAA : header || selected ? 0xF5EEFC : TEXT;
            if (!header || hovered) {
                int edge = selected || hovered ? ACCENT : 0xB3A9BF;
                int fill = !active ? 0xD8D2DF : selected ? ACCENT : hovered ? 0xFAF7FF : 0xEEEAF3;
                UiDraw.box(g, new UiRect(x, y, w, h), 0xFF000000 | fill, 0xFF000000 | edge);
                if (selected) g.fill(x + 3, y + h - 3, x + w - 3, y + h - 2, 0xFFCCC1E3);
            }
            if (iconOnly) {
                if (header) drawCross(g, x + 6, y + 6, ink);
                else drawPlus(g, x + 8, y + 8, ink);
            } else {
                String label = UiDraw.ellipsize(font, getMessage().getString(), w - 12);
                g.drawString(font, label, x + (w - font.width(label)) / 2, y + (h - 8) / 2, ink, false);
            }
            if (isFocused()) g.fill(x + 2, y + h - 2, x + w - 2, y + h - 1, 0xFF000000 | ink);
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
