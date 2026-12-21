package com.huanghuang.rsintegration.mods.apotheosis.client;


import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.client.ui.UiTextMatch;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.mods.apotheosis.model.ApotheosisLibraryModels.EnchantmentInfo;
import com.huanghuang.rsintegration.mods.apotheosis.model.ApotheosisLibraryModels.Entry;
import com.huanghuang.rsintegration.mods.apotheosis.model.ApotheosisLibraryModels.EntryStatus;
import com.huanghuang.rsintegration.mods.apotheosis.network.ApotheosisLibraryImportRequestPacket;
import com.huanghuang.rsintegration.mods.apotheosis.network.ApotheosisLibraryImportResultPacket;
import com.huanghuang.rsintegration.mods.apotheosis.network.ApotheosisLibraryScanRequestPacket;
import com.huanghuang.rsintegration.mods.apotheosis.network.ApotheosisLibraryScanResponsePacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.client.event.ScreenEvent;

import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/** Controller for the import panel attached to an Apotheosis library screen. */
public final class ApotheosisLibraryImportScreen {
    private static final int ROW_H = 28;
    private int panelWidth, panelHeight, visibleRows, listWidth;
    private boolean focusShortcut;
    private final List<Entry> chosen = new ArrayList<>();
    private final List<Button> buttons = new ArrayList<>();
    private PlanGraphics canvas;
    private boolean validOnly;
    private int availableCount, selectedCount;
    private PanelButton readyButton, allButton;
    private final ItemStack shelf =
            new ItemStack(Items.BOOKSHELF);

    private final AbstractContainerScreen<?> owner;
    private final AtomicBoolean pending = new AtomicBoolean(false);
    private final List<Entry> allEntries = new ArrayList<>();
    private final List<Entry> displayEntries = new ArrayList<>();
    private final Set<Integer> selectedIds = new HashSet<>();
    private PlanFlatEditBox search;
    private Button importFiltered;
    private Button importAll;
    private int panelLeft;
    private int panelTop;
    private final UiScroll entriesScroll = new UiScroll();
    private final UiScroll summaryScroll = new UiScroll();
    private boolean open;
    // Forge 会把输入监听器也注册为宿主控件，统一留到后置阶段绘制。
    private boolean paintingPanel;

    private final class PanelButton extends FlatButton {
        PanelButton(int x, int width, Component text, OnPress press) {
            super(x, panelTop + panelHeight - 26, width, 20, text, press);
            buttons.add(this);
        }

        @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
            if (!paintingPanel) return;
            style(this == importFiltered ? Style.PRIMARY
                    : this == (validOnly ? readyButton : allButton) ? Style.SELECTED : Style.NORMAL);
            super.renderWidget(g, mx, my, pt);
        }
    }

    private String errorKey = "";
    private ScanContext scanContext;

    public ApotheosisLibraryImportScreen(AbstractContainerScreen<?> owner) {
        this.owner = owner;
        updateBounds();
    }

    private void updateBounds() {
        panelWidth = Math.min(578, owner.width - 12);
        panelHeight = Math.min(396, owner.height - 12);
        visibleRows = Math.max(1, (panelHeight - 93) / ROW_H);
        listWidth = panelWidth < 404 ? panelWidth : panelWidth * 2 / 3;
        panelLeft = (owner.width - panelWidth) / 2;
        panelTop = (owner.height - panelHeight) / 2;
    }

    public void init(ScreenEvent.Init.Post event) {
        String query = search == null ? "" : search.getValue();
        int row = entriesScroll.offset();
        buttons.clear();
        buildWidgets();
        search.setValue(query);
        entriesScroll.setOffset(row);
        event.addListener(search);
        buttons.forEach(event::addListener);
    }

    private void buildWidgets() {
        updateBounds();
        Font font = Minecraft.getInstance().font;
        search = new PlanFlatEditBox(font, panelLeft + 12, panelTop + 33, listWidth - 132, 12,
                Component.translatable("rsi.apotheosis.library.search")) {
            @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                if (!paintingPanel) return;
                setTextColor(Color.TEXT.value());
                super.renderWidget(g, mx, my, pt);
            }
        };
        search.setHint(search.getMessage());
        search.setMaxLength(64);
        search.setResponder(ignored -> refreshDisplay());
        allButton = new PanelButton(panelLeft + listWidth - 112, 43, Component.translatable("rsi.common.all"),
                b -> { validOnly = false; refreshDisplay(); });
        readyButton = new PanelButton(panelLeft + listWidth - 66, 58, Component.translatable("rsi.apotheosis.library.entry.ready"),
                b -> { validOnly = true; refreshDisplay(); });
        allButton.setY(panelTop + 27);
        readyButton.setY(panelTop + 27);
        new PanelButton(panelLeft + 8, 53, Component.translatable("rsi.autoeat.btn.select_all"),
                b -> { selectedIds.addAll(importableIds(displayEntries)); updateWidgetState(); });
        new PanelButton(panelLeft + 65, 42, Component.translatable("rsi.bg.btn.clear"),
                b -> { selectedIds.clear(); updateWidgetState(); });
        var close = new PanelButton(panelLeft + panelWidth - 26, 18, Component.literal("×"), b -> close());
        close.setY(panelTop + 4);
        new PanelButton(panelLeft + panelWidth - 88, 58,
                SharedText.REFRESH.text(), b -> requestScan()).setY(panelTop + 4);
        importFiltered = new PanelButton(panelLeft + panelWidth - 100, 92,
                Component.translatable("rsi.apotheosis.library.import_selected"),
                button -> doImport(selectedIdsFor(displayEntries)));
        importAll = new PanelButton(panelLeft + panelWidth - 190, 86,
                Component.translatable("rsi.apotheosis.library.import_all"),
                button -> doImport(importableIds(displayEntries)));

        updateWidgetState();
    }

    public void toggle() {
        open = !open;
        if (open && (scanContext == null || !errorKey.isEmpty())) requestScan();
        updateWidgetState();
    }

    boolean keyPressed(int key, int scan, int modifiers) {
        if (!open) return false;
        focusShortcut = false;
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            close();
            return true;
        }
        if (key == GLFW.GLFW_KEY_SLASH && !search.isFocused()) {
            owner.setFocused(search);
            search.setFocused(true);
            focusShortcut = true;
            return true;
        }
        if (search.isFocused() && key != GLFW.GLFW_KEY_TAB) {
            search.keyPressed(key, scan, modifiers);
            return true;
        }
        return false;
    }

    boolean type(char character, int modifiers) {
        if (!open || !search.isFocused()) return false;
        if (!focusShortcut || character != '/') search.charTyped(character, modifiers);
        focusShortcut = false;
        return true;
    }

    public void close() {
        open = false;
        updateWidgetState();
    }

    public boolean owns(AbstractContainerScreen<?> screen) {
        return owner == screen && Minecraft.getInstance().screen == owner;
    }

    public Optional<Rect2i> jeiExtraArea(AbstractContainerScreen<?> screen) {
        if (!open || !owns(screen)) return Optional.empty();
        updateBounds();
        return Optional.of(new Rect2i(panelLeft, panelTop, panelWidth, panelHeight));
    }

    public void acceptScan(ApotheosisLibraryScanResponsePacket packet) {
        if (!matches(packet.dimension(), packet.pos())) return;
        pending.set(false);
        errorKey = packet.errorKey() == null ? "" : packet.errorKey();
        scanContext = new ScanContext(packet.dimension(), packet.pos(), packet.snapshotId());
        allEntries.clear();
        allEntries.addAll(packet.entries());
        selectedIds.clear();
        refreshDisplay();
        updateWidgetState();
    }

    public void acceptImportResult(ApotheosisLibraryImportResultPacket packet) {
        if (!matches(packet.dimension(), packet.pos())) return;
        pending.set(false);
        errorKey = packet.errorKey() == null ? "" : packet.errorKey();
        if (!errorKey.isEmpty()) {
            updateWidgetState();
            return;
        }
        ApotheosisLibraryScanResponsePacket refreshed = packet.scan();
        scanContext = new ScanContext(refreshed.dimension(), refreshed.pos(), refreshed.snapshotId());
        allEntries.clear();
        allEntries.addAll(refreshed.entries());
        selectedIds.clear();
        refreshDisplay();
        updateWidgetState();
        if (Minecraft.getInstance().player != null) {
            var stats = packet.stats();
            Minecraft.getInstance().player.displayClientMessage(Component.translatable(
                    "rsi.apotheosis.library.import.done", stats.imported(), stats.skipped(),
                    stats.refunded(), stats.dropped()), true);
        }
    }

    public void render(GuiGraphics graphics, int mouseX, int mouseY) {
        if (!open || !owns(owner)) return;
        updateBounds();
        var pose = graphics.pose();
        pose.pushPose();
        try {
            pose.translate(0, 0, 500);
            paintingPanel = true;
            if (canvas == null || !canvas.matches(graphics, 1, owner.width, owner.height))
                canvas = new PlanGraphics(graphics, 1, owner.width, owner.height);
            canvas.draw(graphics, g -> renderPanel(g, mouseX, mouseY));
        } finally {
            paintingPanel = false;
            pose.popPose();
        }
    }

    private void renderPanel(GuiGraphics graphics, int mouseX, int mouseY) {
        int right = panelLeft + panelWidth;
        int bottom = panelTop + panelHeight;
        Font font = Minecraft.getInstance().font;
        PlanSurface.frame(graphics, panelLeft, panelTop, panelWidth, panelHeight, Color.FRAME.value(), Color.BORDER.value());
        PlanSurface.strong(graphics, font, Component.translatable("rsi.apotheosis.library.import.title").getString(),
                panelLeft + 9, panelTop + 9, Color.TEXT.value());
        PlanSurface.button(graphics, panelLeft + 8, panelTop + 27, listWidth - 124, 20,
                Color.SURFACE.value(), search.isFocused() ? Color.ACCENT.value() : Color.BORDER.value());
        int listTop = panelTop + 54;
        if (!errorKey.isEmpty()) {
            graphics.drawString(Minecraft.getInstance().font, Component.translatable(errorKey),
                    panelLeft + 8, listTop, Color.ERROR.value(), false);
            listTop += 12;
        } else if (pending.get()) {
            graphics.drawString(Minecraft.getInstance().font,
                    Component.translatable("rsi.apotheosis.library.scanning"),
                    panelLeft + 8, listTop, Color.MUTED.value(), false);
            listTop += 12;
        }

        graphics.enableScissor(panelLeft + 4, listTop, right - 5,
                Math.min(bottom - 30, listTop + visibleRows * ROW_H));
        try {
            for (int row = 0; row < visibleRows; row++) {
                int index = entriesScroll.offset() + row;
                if (index >= displayEntries.size()) break;
                drawEntry(graphics, displayEntries.get(index), panelLeft + 8, listTop + row * ROW_H);
            }
        } finally {
            graphics.disableScissor();
        }
        float partialTick = Minecraft.getInstance().getFrameTime();
        search.render(graphics, mouseX, mouseY, partialTick);
        for (var b : buttons) b.render(graphics, mouseX, mouseY, partialTick);
        if (listWidth < panelWidth) renderSummary(graphics, font);
        if (displayEntries.size() > visibleRows) {
            int h = visibleRows * ROW_H - 3, thumb = Math.max(10, h * visibleRows / displayEntries.size());
            int y = entriesScroll.thumbY(listTop, h, thumb);
            graphics.fill(panelLeft + listWidth - 4, y, panelLeft + listWidth - 2, y + thumb, Color.ACCENT.value());
        }
        renderEntryTooltip(graphics, mouseX, mouseY, listTop);
    }

    private int summaryRows() {
        return Math.max(1, (panelHeight - 110) / 21);
    }

    private void renderSummary(GuiGraphics g, Font font) {
        int x = panelLeft + listWidth + 4, w = panelWidth - listWidth - 12, y = panelTop + 27;
        PlanSurface.button(g, x, y, w, 28, Color.SELECTED.value(), Color.ACTIVE_BORDER.value());
        g.renderItem(shelf, x + 5, y + 6);
        String text = Component.translatable("rsi.apotheosis.library.import_selected").getString() + " · " + selectedCount;
        g.drawString(font, UiDraw.ellipsize(font, text, w - 30), x + 25, y + 10, Color.TEXT.value(), false);
        for (int i = 0; i < summaryRows() && i + summaryScroll.offset() < chosen.size(); i++) {
            Entry e = chosen.get(i + summaryScroll.offset());
            int ry = panelTop + 60 + i * 21;
            g.renderItem(e.stack(), x + 1, ry + 1);
            String count = "×" + e.count() + "  ×";
            int right = x + w - 3 - font.width(count);
            g.drawString(font, UiDraw.ellipsize(font, entryTitle(e).getString(), right - x - 22),
                    x + 19, ry + 5, Color.TEXT.value(), false);
            g.drawString(font, count, right, ry + 5, Color.ACCENT.value(), false);
        }
        g.drawString(font, Component.translatable("rsi.apotheosis.library.entry.ready").getString() + "  " + availableCount,
                x + 3, panelTop + panelHeight - 45, Color.READY.value(), false);
    }

    private void drawEntry(GuiGraphics graphics, Entry entry, int x, int y) {
        Font font = Minecraft.getInstance().font;
        int right = panelLeft + listWidth - 8;
        boolean selected = selectedIds.contains(entry.id());
        PlanSurface.button(graphics, x, y, right - x, ROW_H - 3,
                selected ? Color.SELECTED.value() : entry.status() == EntryStatus.IMPORTABLE ? Color.SURFACE.value() : Color.PANEL.value(),
                selected ? Color.ACCENT.value() : Color.BORDER.value());
        graphics.renderItem(entry.stack(), x + 4, y + 4);

        Component title = entryTitle(entry);
        String count = "×" + entry.count();
        int countWidth = font.width(count);
        int textX = x + 25;
        int available = Math.max(20, right - textX - countWidth - 6);
        String name = UiDraw.ellipsize(font, title.getString(), available);
        graphics.drawString(font, name, textX, y + 3,
                entry.status() == EntryStatus.IMPORTABLE ? Color.TEXT.value() : Color.MUTED.value(), false);
        graphics.drawString(font, count, right - countWidth - 3, y + 3, Color.ACCENT.value(), false);

        Component detail = entry.status() == EntryStatus.IMPORTABLE
                ? Component.translatable("rsi.apotheosis.library.entry.ready")
                : Component.translatable("rsi.apotheosis.library.status."
                + entry.status().name().toLowerCase(Locale.ROOT));
        graphics.drawString(font, UiDraw.ellipsize(font, detail.getString(), right - textX - 4),
                textX, y + 14, entry.status() == EntryStatus.IMPORTABLE ? Color.READY.value() : Color.WARNING.value(), false);
    }

    private void renderEntryTooltip(GuiGraphics graphics, int mouseX, int mouseY, int listTop) {
        if (mouseX < panelLeft + 8 || mouseX >= panelLeft + listWidth - 8
                || mouseY < listTop || mouseY >= listTop + visibleRows * ROW_H || (mouseY - listTop) % ROW_H >= ROW_H - 3) return;
        int index = entriesScroll.offset() + (mouseY - listTop) / ROW_H;
        if (index < 0 || index >= displayEntries.size()) return;
        Entry entry = displayEntries.get(index);
        List<Component> tooltip = new ArrayList<>();
        for (EnchantmentInfo info : entry.enchantments()) tooltip.add(enchantmentName(info));
        tooltip.add(Component.translatable("rsi.apotheosis.library.entry.count", entry.count())
                .withStyle(ChatFormatting.GRAY));
        if (entry.status() != EntryStatus.IMPORTABLE) {
            tooltip.add(Component.translatable("rsi.apotheosis.library.status."
                    + entry.status().name().toLowerCase(Locale.ROOT)).withStyle(ChatFormatting.YELLOW));
        }
        PlanGraphics.renderLayer(graphics, UiDepth.ABOVE_ITEMS,
                () -> graphics.renderTooltip(Minecraft.getInstance().font, tooltip, Optional.empty(), mouseX, mouseY));
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!open || !new UiRect(panelLeft, panelTop, panelWidth, panelHeight).contains(mouseX, mouseY)) return false;
        if (button != 0) return true;
        if (new UiRect(panelLeft + 8, panelTop + 27, listWidth - 124, 20).contains(mouseX, mouseY)) {
            owner.setFocused(search);
            search.setFocused(true);
            search.onClick(mouseX, mouseY);
            return true;
        }
        search.setFocused(false);
        for (var b : buttons) if (b.mouseClicked(mouseX, mouseY, button)) return true;
        if (mouseX >= panelLeft + listWidth) {
            int ry = (int) mouseY - panelTop - 60;
            int index = summaryScroll.offset() + ry / 21;
            if (ry >= 0 && ry / 21 < summaryRows() && index < chosen.size()) {
                selectedIds.remove(chosen.get(index).id());
                updateWidgetState();
            }
            return true;
        }
        int listTop = panelTop + 54 + (!errorKey.isEmpty() || pending.get() ? 12 : 0);
        if (mouseX < panelLeft + 8 || mouseX >= panelLeft + listWidth - 8
                || mouseY < listTop || mouseY >= listTop + visibleRows * ROW_H
                || (mouseY - listTop) % ROW_H >= ROW_H - 3) return true;
        int index = entriesScroll.offset() + (int) ((mouseY - listTop) / ROW_H);
        if (index < 0 || index >= displayEntries.size()) return true;
        Entry entry = displayEntries.get(index);
        if (entry.status() == EntryStatus.IMPORTABLE) {
            if (!selectedIds.add(entry.id())) selectedIds.remove(entry.id());
        }
        updateWidgetState();
        return true;
    }
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!open || !new UiRect(panelLeft, panelTop, panelWidth, panelHeight).contains(mouseX, mouseY)) return false;
        if (mouseX >= panelLeft + listWidth) {
            summaryScroll.wheel(Math.signum(delta), 1);
        } else {
            entriesScroll.wheel(Math.signum(delta), 1);
        }
        return true;
    }

    private void requestScan() {
        if (!pending.compareAndSet(false, true)) return;
        Minecraft minecraft = Minecraft.getInstance();
        BlockPos pos = menuPos(owner);
        if (minecraft.level == null || pos == null) {
            pending.set(false);
            errorKey = "rsi.apotheosis.library.context_changed";
            return;
        }
        errorKey = "";
        scanContext = new ScanContext(minecraft.level.dimension().location(), pos, 0L);
        NetworkHandler.CHANNEL.sendToServer(new ApotheosisLibraryScanRequestPacket(
                scanContext.dimension(), scanContext.pos()));
        updateWidgetState();
    }

    private void doImport(Set<Integer> ids) {
        if (pending.get() || scanContext == null || scanContext.snapshotId() <= 0 || ids.isEmpty()) return;
        errorKey = "";
        pending.set(true);
        NetworkHandler.CHANNEL.sendToServer(new ApotheosisLibraryImportRequestPacket(
                scanContext.dimension(), scanContext.pos(), scanContext.snapshotId(), new HashSet<>(ids)));
        updateWidgetState();
    }

    private void refreshDisplay() {
        if (search == null) return;
        var terms = UiTextMatch.splitTerms(search.getValue());
        displayEntries.clear();
        for (Entry entry : allEntries) {
            if (validOnly && entry.status() != EntryStatus.IMPORTABLE) continue;
            if (terms.isEmpty() || UiTextMatch.matchesAllTerms(terms, searchableText(entry))) displayEntries.add(entry);
        }
        entriesScroll.setExtent(displayEntries.size(), visibleRows);
        entriesScroll.reset();
        updateWidgetState();
    }

    static String searchableText(Entry entry) {
        StringBuilder text = new StringBuilder();
        for (EnchantmentInfo info : entry.enchantments()) {
            String localized = Component.translatable(info.translationKey()).getString().toLowerCase(Locale.ROOT);
            text.append(' ').append(localized)
                    .append(' ').append(info.id())
                    .append(' ').append(info.id().getPath())
                    .append(' ').append(info.translationKey())
                    .append(' ').append(info.level())
                    .append(' ').append(roman(info.level()).toLowerCase(Locale.ROOT));
        }
        return text.toString().toLowerCase(Locale.ROOT);
    }

    private static Component entryTitle(Entry entry) {
        if (entry.enchantments().isEmpty()) return entry.stack().getHoverName();
        Component first = enchantmentName(entry.enchantments().get(0));
        return entry.enchantments().size() == 1 ? first
                : Component.translatable("rsi.apotheosis.library.entry.multiple",
                first, entry.enchantments().size() - 1);
    }

    private static Component enchantmentName(EnchantmentInfo info) {
        return Component.translatable("rsi.apotheosis.library.entry.enchantment",
                Component.translatable(info.translationKey()), roman(info.level()));
    }

    static String roman(int level) {
        return switch (level) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            case 5 -> "V";
            case 6 -> "VI";
            case 7 -> "VII";
            case 8 -> "VIII";
            case 9 -> "IX";
            case 10 -> "X";
            default -> Integer.toString(level);
        };
    }

    private void updateWidgetState() {
        if (search == null) return;
        search.visible = open;
        if (!open) {
            search.setFocused(false);
            if (owner.getFocused() == search) owner.setFocused(null);
        }
        for (var b : buttons) b.visible = open;
        chosen.clear();
        availableCount = selectedCount = 0;
        for (var entry : displayEntries) {
            if (entry.status() != EntryStatus.IMPORTABLE) continue;
            availableCount += entry.count();
            if (!selectedIds.contains(entry.id())) continue;
            selectedCount += entry.count();
            chosen.add(entry);
        }
        summaryScroll.setExtent(chosen.size(), summaryRows());
        boolean ready = open && !pending.get() && scanContext != null && scanContext.snapshotId() > 0;
        importFiltered.active = ready && selectedCount > 0;
        importAll.active = ready && availableCount > 0;
        importFiltered.setMessage(Component.translatable("rsi.apotheosis.library.import_selected").append(" · " + selectedCount));
        importAll.setMessage(Component.translatable("rsi.apotheosis.library.import_all").append(" · " + availableCount));
    }

    private boolean matches(ResourceLocation dimension, BlockPos pos) {
        return open && owns(owner) && scanContext != null
                && scanContext.dimension().equals(dimension) && scanContext.pos().equals(pos);
    }

    private Set<Integer> selectedIdsFor(List<Entry> entries) {
        return entries.stream().map(Entry::id).filter(selectedIds::contains).collect(Collectors.toSet());
    }

    private static Set<Integer> importableIds(List<Entry> entries) {
        return entries.stream().filter(entry -> entry.status() == EntryStatus.IMPORTABLE)
                .map(Entry::id).collect(Collectors.toSet());
    }

    private static BlockPos menuPos(AbstractContainerScreen<?> screen) {
        Class<?> type = screen.getMenu().getClass();
        while (type != null) {
            try {
                var field = type.getDeclaredField("pos");
                field.setAccessible(true);
                return (BlockPos) field.get(screen.getMenu());
            } catch (ReflectiveOperationException ignored) {
                type = type.getSuperclass();
            }
        }
        return null;
    }

    private record ScanContext(ResourceLocation dimension, BlockPos pos, long snapshotId) {}
}
