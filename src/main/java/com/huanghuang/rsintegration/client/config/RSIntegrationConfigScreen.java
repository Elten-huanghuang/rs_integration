package com.huanghuang.rsintegration.client.config;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.config.ConfigEditorModel;
import com.huanghuang.rsintegration.config.ConfigEditorModel.ConfigFile;
import com.huanghuang.rsintegration.config.ConfigEditorModel.Option;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.huanghuang.rsintegration.client.config.ConfigTheme.*;

public final class RSIntegrationConfigScreen extends Screen {
    private final Screen parent;
    private final ConfigEditorModel model = new ConfigEditorModel(ConfigEditorModel.defaultFiles());
    private final List<ConfigButton> tabs = new ArrayList<>();
    private ConfigFile selectedFile = model.files().get(0);
    private String selectedCategory = "", query = "";
    private Component status = Component.empty();
    private boolean failed, saving;
    private UiRect panel = UiRect.EMPTY;
    private int sidebarWidth;
    private ConfigList configList;
    private CategoryList categoryList;
    private EditBox search;
    private ConfigButton apply, defaults;

    public RSIntegrationConfigScreen(Screen parent) {
        super(tr("title"));
        this.parent = parent;
    }

    static Component tr(String key, Object... args) {
        return Component.translatable(switch (key) {
            case "enabled" -> "options.on";
            case "disabled" -> "options.off";
            default -> "config.rs_integration." + key;
        }, args);
    }

    private static Component name(Option entry) { return Component.literal(entry.displayName()); }

    private static String summary(Option entry) {
        String desc = entry.description().replace('\n', ' ').strip();
        return desc.isEmpty() ? "路径：" + entry.path() : desc;
    }

    private static void drawWindowFrame(GuiGraphics g, UiRect rect) {
        ConfigTheme.frame(g, rect.x(), rect.y(), rect.w(), rect.h(), WHITE);
        g.fill(rect.x() + 2, rect.y() + 2, rect.right() - 2, rect.y() + 26, PINK);
        g.hLine(rect.x() + 2, rect.right() - 3, rect.y() + 26, ACCENT);
    }

    @Override
    protected void init() {
        panel = UiRect.centered(width, height, Math.min(580, width - 20), Math.min(386, height - 20));
        sidebarWidth = panel.w() < 420 ? 76 : 104;
        tabs.clear();
        int tabW = (panel.w() - 24) / 4;
        for (int i = 0; i < model.files().size(); i++) {
            ConfigFile file = model.files().get(i);
            ConfigButton tab = addRenderableWidget(new ConfigButton(
                    panel.x() + 12 + i * tabW, panel.y() + 31, tabW - 3, 20, tr("file." + file.id()),
                    button -> selectFile(file)));
            tab.setTooltip(Tooltip.create(Component.literal(file.fileName())));
            tabs.add(tab);
        }
        search = addRenderableWidget(new EditBox(font, panel.x() + sidebarWidth + 14, panel.y() + 61,
                panel.w() - sidebarWidth - 29, 18, tr("search")));
        search.setTextColor(TEXT);
        search.setTextColorUneditable(MUTED);
        search.setBordered(false);
        search.setMaxLength(128);
        search.setValue(query);
        search.setResponder(v -> { query = v; refreshEntries(); });
        categoryList = addRenderableWidget(new CategoryList());
        configList = addRenderableWidget(new ConfigList());
        int btnY = panel.bottom() - 30;
        defaults = addRenderableWidget(new ConfigButton(panel.x() + 12, btnY, 94, 20, tr("defaults"), button -> {
            visibleEntries().forEach(Option::resetDefault);
            refreshEntries();
            status = Component.empty();
        }));
        apply = addRenderableWidget(new ConfigButton(panel.right() - 151, btnY, 66, 20, tr("apply"), button -> save()));
        addRenderableWidget(new ConfigButton(panel.right() - 77, btnY, 65, 20,
                Component.translatable("gui.done"), button -> onClose()));
        refreshCategories();
        refreshEntries();
        updateControls();
    }

    private void selectFile(ConfigFile file) {
        if (saving) return;
        selectedFile = file;
        selectedCategory = "";
        status = Component.empty();
        refreshCategories();
        refreshEntries();
    }

    private List<Option> visibleEntries() {
        String filter = query.trim().toLowerCase(Locale.ROOT);
        return model.entries().stream()
                .filter(e -> e.file().equals(selectedFile))
                .filter(e -> selectedCategory.isEmpty() || e.category().equals(selectedCategory))
                .filter(e -> filter.isEmpty() || (e.path() + " " + e.displayName() + " "
                        + selectedFile.categoryName(e.category()) + " " + e.description())
                        .toLowerCase(Locale.ROOT).contains(filter))
                .toList();
    }

    private void refreshCategories() {
        categoryList.clear();
        categoryList.append("");
        model.entries().stream().filter(e -> e.file().equals(selectedFile))
                .map(Option::category).distinct().forEach(categoryList::append);
    }

    private void refreshEntries() {
        if (configList == null) return;
        configList.clear();
        visibleEntries().forEach(configList::append);
        configList.setScrollAmount(0);
        updateControls();
    }

    private void updateControls() {
        if (apply == null) return;
        apply.active = !saving && model.isDirty() && model.isValid();
        defaults.active = !saving && ConfigScreenSave.isEditable(selectedFile) && !visibleEntries().isEmpty();
        tabs.forEach(tab -> tab.active = !saving);
        search.setEditable(!saving);
    }

    private void save() {
        if (saving || !model.isValid() || !model.isDirty()) return;
        boolean restart = model.changes().stream().anyMatch(Option::requiresRestart);
        saving = true;
        failed = false;
        status = tr("saving");
        updateControls();
        ConfigScreenSave.save(model, failure -> {
            saving = false;
            failed = failure != null;
            status = tr(failed ? "save_failed" : restart ? "saved_restart" : "saved");
            if (failed) RsiCore.LOGGER.error("[RSI-Config] 配置界面保存失败", failure);
            refreshEntries();
        });
    }

    @Override
    public void tick() {
        search.tick();
        for (ConfigRow row : configList.children()) row.tick();
        updateControls();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        drawWindowFrame(g, panel);
        g.drawString(font, title, panel.x() + 12, panel.y() + 10, TEXT, false);
        g.fill(panel.x() + 2, panel.y() + 57, panel.x() + sidebarWidth + 4, panel.bottom() - 61, SURFACE);
        g.vLine(panel.x() + sidebarWidth + 4, panel.y() + 56, panel.bottom() - 62, BORDER);
        g.fill(search.getX() - 3, search.getY() - 3, search.getX() + search.getWidth() + 3,
                search.getY() + search.getHeight() + 3, SURFACE);
        int selectedIndex = model.files().indexOf(selectedFile), tabW = (panel.w() - 24) / 4;
        super.render(g, mouseX, mouseY, partialTick);
        if (search.getValue().isEmpty() && !search.isFocused()) {
            g.drawString(font, tr("search"), search.getX() + 4, search.getY() + 5, MUTED, false);
        }
        g.hLine(search.getX(), search.getX() + search.getWidth(), search.getY() + search.getHeight(),
                search.isFocused() ? ACCENT : BORDER);
        g.hLine(panel.x() + 13 + selectedIndex * tabW, panel.x() + 9 + (selectedIndex + 1) * tabW, panel.y() + 50, ACCENT);
        Component footer = status;
        if (footer.getString().isEmpty()) {
            footer = !ConfigScreenSave.isEditable(selectedFile)
                    ? tr(selectedFile.spec().isLoaded() ? "read_only" : "not_loaded")
                    : !model.isValid() ? tr("invalid")
                    : model.isDirty() ? tr("unsaved", model.changes().size())
                    : tr("file." + selectedFile.id() + ".description");
        }
        g.drawString(font, font.plainSubstrByWidth(footer.getString(), panel.w() - 24),
                panel.x() + 12, panel.bottom() - 49, failed || !model.isValid() ? ERROR : MUTED, false);
        configList.drawHoveredTooltip(g, mouseX, mouseY);
        if (configList.children().isEmpty()) {
            Component empty = tr("empty");
            g.drawString(font, empty.getVisualOrderText(),
                    panel.x() + sidebarWidth + (panel.w() - sidebarWidth - font.width(empty)) / 2,
                    panel.y() + 110, MUTED, false);
        }
    }

    @Override
    public void onClose() {
        if (saving) return;
        if (!model.isDirty()) { minecraft.setScreen(parent); return; }
        minecraft.setScreen(new ConfirmScreen(discard -> minecraft.setScreen(discard ? parent : this),
                tr("discard.title"), tr("discard.message"), tr("discard.confirm"), Component.translatable("gui.cancel")));
    }

    @Override public boolean isPauseScreen() { return false; }

    private final class CategoryList extends ObjectSelectionList<CategoryRow> {
        private CategoryList() {
            super(Minecraft.getInstance(), sidebarWidth - 2, RSIntegrationConfigScreen.this.height,
                    panel.y() + 61, panel.bottom() - 62, 20);
            setLeftPos(panel.x() + 4);
            setRenderBackground(false);
            setRenderTopAndBottom(false);
            setRenderSelection(false);
        }

        void clear() { clearEntries(); }
        void append(String category) { addEntry(new CategoryRow(category)); }
        @Override public int getRowWidth() { return sidebarWidth - 12; }
        @Override protected int getScrollbarPosition() { return getRight() - 4; }
    }

    private final class CategoryRow extends ObjectSelectionList.Entry<CategoryRow> {
        private final String category;

        private CategoryRow(String category) { this.category = category; }
        @Override public Component getNarration() {
            return category.isEmpty() ? SharedText.ALL.text() : Component.literal(selectedFile.categoryName(category));
        }

        @Override
        public void render(GuiGraphics g, int index, int y, int x, int rowWidth, int rowHeight,
                           int mouseX, int mouseY, boolean hovered, float partialTick) {
            if (selectedCategory.equals(category)) {
                g.fill(x, y, x + rowWidth, y + rowHeight, PINK);
                g.fill(x, y, x + 2, y + rowHeight, ACCENT);
            }
            g.drawString(font, font.plainSubstrByWidth(getNarration().getString(), rowWidth - 11), x + 6, y + 5, TEXT, false);
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0 || saving) return false;
            selectedCategory = category;
            refreshEntries();
            return true;
        }
    }

    private final class ConfigList extends ContainerObjectSelectionList<ConfigRow> {
        private ConfigList() {
            super(Minecraft.getInstance(), panel.w() - sidebarWidth - 16, RSIntegrationConfigScreen.this.height,
                    panel.y() + 86, panel.bottom() - 61, 62);
            setLeftPos(panel.x() + sidebarWidth + 9);
            setRenderBackground(false);
            setRenderTopAndBottom(false);
        }

        void clear() { clearEntries(); }
        void append(Option entry) { addEntry(new ConfigRow(entry)); }
        @Override public int getRowWidth() { return getWidth() - 12; }
        @Override protected int getScrollbarPosition() { return getRight() - 5; }

        void drawHoveredTooltip(GuiGraphics g, int mouseX, int mouseY) {
            if (!isMouseOver(mouseX, mouseY)) return;
            ConfigRow hovered = getHovered();
            if (hovered == null || mouseX >= getRowRight() - 110) return;
            Option entry = hovered.entry;
            MutableComponent tip = Component.literal(entry.displayName()).append("\n" + entry.path());
            if (!entry.description().isBlank()) tip.append("\n" + entry.description());
            tip.append("\n").append(tr("default_value", entry.defaultText()));
            if (!entry.range().isEmpty()) tip.append("\n").append(tr("range", entry.range()));
            if (entry.requiresRestart()) tip.append("\n").append(tr("restart"));
            g.renderTooltip(font, font.split(tip, Math.min(330, width - 30)), mouseX, mouseY);
        }
    }

    private final class ConfigRow extends ContainerObjectSelectionList.Entry<ConfigRow> {
        private final Option entry;
        private final AbstractWidget editor;
        private final ConfigButton reset;

        private ConfigRow(Option entry) {
            this.entry = entry;
            if (entry.isBoolean()) {
                editor = new ToggleButton(0, 0, 99, 18, editorLabel(), () -> Boolean.TRUE.equals(entry.parsed()), button -> {
                    entry.setText(String.valueOf(!Boolean.TRUE.equals(entry.parsed())));
                    button.setMessage(editorLabel());
                    updateControls();
                });
            } else if (entry.parsed() instanceof CraftingUiTheme) {
                editor = new ConfigButton(0, 0, 99, 18, editorLabel(), button -> {
                    entry.setText(((CraftingUiTheme) entry.parsed()).next().name());
                    button.setMessage(editorLabel());
                    updateControls();
                });
            } else if (entry.isList()) {
                editor = new ConfigButton(0, 0, 99, 18, editorLabel(),
                        button -> minecraft.setScreen(new ListEditorScreen(entry)));
            } else {
                EditBox input = new EditBox(font, 0, 0, 93, 16, name(entry));
                input.setMaxLength(1024);
                input.setBordered(false);
                input.setTextColor(TEXT);
                input.setTextColorUneditable(MUTED);
                input.setValue(entry.text());
                input.setResponder(v -> { entry.setText(v); updateControls(); });
                editor = input;
            }
            reset = new ConfigButton(0, 0, 18, 18, Component.literal("↺"), button -> {
                entry.resetDefault();
                if (editor instanceof EditBox input) input.setValue(entry.text());
                else editor.setMessage(editorLabel());
                updateControls();
            });
            reset.setTooltip(Tooltip.create(Component.translatable("controls.reset").append(" · ")
                    .append(tr("default_value", entry.defaultText()))));
        }

        private Component editorLabel() {
            if (entry.isBoolean()) return tr(Boolean.TRUE.equals(entry.parsed()) ? "enabled" : "disabled");
            if (entry.parsed() instanceof CraftingUiTheme theme) {
                return tr("crafting_theme." + theme.name().toLowerCase(Locale.ROOT));
            }
            return tr("edit_list", entry.parsed() instanceof List<?> list ? list.size() : 0);
        }

        private void tick() { if (editor instanceof EditBox input) input.tick(); }
        @Override public List<? extends GuiEventListener> children() { return List.of(editor, reset); }
        @Override public List<? extends NarratableEntry> narratables() { return List.of(editor, reset); }

        @Override
        public void render(GuiGraphics g, int index, int y, int x, int rowWidth, int rowHeight,
                           int mouseX, int mouseY, boolean hovered, float partialTick) {
            if (hovered) g.fill(x + 1, y + 1, x + rowWidth - 1, y + rowHeight - 1, SURFACE_HOVER);
            g.hLine(x, x + rowWidth, y + rowHeight - 1, 0xFFECE7EF);
            int labelColor = !entry.isValid() ? ERROR : entry.isDirty() ? ACCENT : TEXT;
            int textW = Math.max(30, rowWidth - 118);
            int titleCount = drawClampedLines(g, font.split(name(entry), textW), x + 3, y + 4, labelColor);
            drawClampedLines(g, font.split(Component.literal(summary(entry)), textW), x + 3, y + 5 + titleCount * 10, MUTED);

            boolean editable = !saving && ConfigScreenSave.isEditable(entry.file());
            editor.active = reset.active = editable;
            int controlY = y + (rowHeight - 18) / 2, editorX = x + rowWidth - 101;
            reset.setX(x + rowWidth - 19);
            reset.setY(controlY);
            if (editor instanceof EditBox input) {
                input.setX(editorX + 3);
                input.setY(controlY + 2);
                input.setEditable(editable);
                ConfigTheme.frame(g, editorX, controlY, 99, 18, 0xFFF8F6FA);
                if (!entry.isValid()) g.hLine(editorX + 1, editorX + 97, controlY + 17, ERROR);
                g.enableScissor(editorX + 2, controlY + 1, editorX + 97, controlY + 17);
                input.render(g, mouseX, mouseY, partialTick);
                g.disableScissor();
            } else {
                editor.setX(editorX);
                editor.setY(controlY);
                editor.render(g, mouseX, mouseY, partialTick);
            }
            reset.render(g, mouseX, mouseY, partialTick);
        }

        private int drawClampedLines(GuiGraphics g, List<FormattedCharSequence> lines, int x, int y, int color) {
            int count = Math.min(2, lines.size());
            for (int i = 0; i < count; i++) g.drawString(font, lines.get(i), x, y + i * 10, color, false);
            return count;
        }
    }

    private final class ListEditorScreen extends Screen {
        private final Option entry;
        private UiRect box = UiRect.EMPTY;
        private MultiLineEditBox input;
        private ConfigButton done;
        private String draft;

        private ListEditorScreen(Option entry) {
            super(name(entry));
            this.entry = entry;
            draft = entry.parsed() instanceof List<?> list
                    ? String.join("\n", list.stream().map(String::valueOf).toList()) : "";
        }

        @Override
        protected void init() {
            box = UiRect.centered(width, height, Math.min(480, width - 30), Math.min(290, height - 60));
            input = addRenderableWidget(new StyledMultiLineEditBox(font, box.x() + 12, box.y() + 46,
                    box.w() - 24, box.h() - 95, tr("list_hint"), title));
            input.setCharacterLimit(262144);
            input.setValue(draft);
            input.setValueListener(v -> { draft = v; validateDraft(); });
            done = addRenderableWidget(new ConfigButton(box.right() - 150, box.bottom() - 30,
                    64, 20, Component.translatable("gui.done"), button -> {
                        entry.setText(ConfigEditorModel.listInputToJson(draft));
                        minecraft.setScreen(RSIntegrationConfigScreen.this);
                    }));
            addRenderableWidget(new ConfigButton(box.right() - 78, box.bottom() - 30,
                    64, 20, Component.translatable("gui.cancel"), button -> onClose()));
            validateDraft();
            setInitialFocus(input);
        }

        private void validateDraft() {
            if (done != null) done.active = entry.accepts(ConfigEditorModel.listInputToJson(draft));
        }

        @Override public void tick() { input.tick(); }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            renderBackground(g);
            drawWindowFrame(g, box);
            g.drawString(font, font.plainSubstrByWidth(title.getString(), box.w() - 24), box.x() + 12, box.y() + 10, TEXT, false);
            g.drawString(font, tr("list_editor_hint"), box.x() + 12, box.y() + 32, MUTED, false);
            super.render(g, mouseX, mouseY, partialTick);
            if (!done.active) g.drawString(font, tr("invalid_list"), box.x() + 12, box.bottom() - 46, ERROR, false);
        }

        @Override public void onClose() { minecraft.setScreen(RSIntegrationConfigScreen.this); }
        @Override public boolean isPauseScreen() { return false; }
    }

    private static final class StyledMultiLineEditBox extends MultiLineEditBox {
        private StyledMultiLineEditBox(Font font, int x, int y, int width, int height,
                                       Component placeholder, Component message) {
            super(font, x, y, width, height, placeholder, message);
        }

        @Override
        protected void renderBackground(GuiGraphics g) {
            UiDraw.box(g, new UiRect(getX(), getY(), getWidth(), getHeight()), EDITOR, isFocused() ? ACCENT : EDITOR_BORDER);
        }
    }
}
