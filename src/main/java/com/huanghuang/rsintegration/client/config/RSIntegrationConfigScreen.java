package com.huanghuang.rsintegration.client.config;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.client.ui.CloseToGame;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiTextMatch;
import com.huanghuang.rsintegration.config.ConfigEditorModel;
import com.huanghuang.rsintegration.config.ConfigEditorModel.ConfigFile;
import com.huanghuang.rsintegration.config.ConfigEditorModel.Option;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import org.lwjgl.glfw.GLFW;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;


import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class RSIntegrationConfigScreen extends ConfigCanvas {
    private final Screen parent;
    private final ConfigEditorModel model = new ConfigEditorModel(ConfigEditorModel.defaultFiles());
    private final List<FlatButton> tabs = new ArrayList<>();
    private ConfigFile selectedFile = model.files().get(0);
    private String selectedCategory = "", query = "";
    private Component status = Component.empty();
    private boolean failed, saving;
    private UiRect panel = UiRect.EMPTY;
    private int sidebarWidth;
    private ConfigList configList;
    private CategoryList categoryList;
    private EditBox search;
    private FlatButton apply, defaults, changed;
    private boolean changedOnly, swallowSlash;
    private int pending;
    private String groupTitle;
    private double lastScroll, lastCategoryScroll;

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
        return desc.isEmpty() ? tr("path", entry.path()).getString() : desc;
    }

    private static void drawWindowFrame(GuiGraphics g, UiRect rect) {
        PlanSurface.frame(g, rect.x(), rect.y(), rect.w(), rect.h(), Color.PANEL.value(), Color.NODE_BORDER.value());
        int inset = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC ? 3 : 1;
        PlanSurface.line(g, rect.x() + inset, rect.y() + 28, rect.right() - inset, rect.y() + 28, Color.BORDER.value());
    }

    @Override
    void layout() {
        panel = UiRect.centered(logicalWidth, logicalHeight, Math.min(790, logicalWidth - 14), Math.min(488, logicalHeight - 14));
        sidebarWidth = Math.min(144, Math.max(80, panel.w() / 5));
        tabs.clear();
        int tabW = Math.min(83, (panel.w() - 130) / 4);
        PlanControlIcon[] icons = {PlanControlIcon.MONITOR, PlanControlIcon.BOX, PlanControlIcon.STORAGE, PlanControlIcon.DISC};
        FlatButton close = addRenderableWidget(new FlatButton(panel.right()-28, panel.y()+4, 20, 20,
                Component.translatable("rsi.control_center.close.title"), b -> leave(true)));
        close.tool(PlanControlIcon.CLOSE);
        FlatButton palette = addRenderableWidget(new FlatButton(panel.right()-116, panel.y()+4, 20, 20,
                tr("global_theme"), b -> {
            if (saving) return;
            changedOnly = false;
            selectFile(model.files().get(0));
            search.setValue("craftingUi.theme");
            setFocused(search);
            search.setHighlightPos(0);
        }));
        palette.tool(PlanControlIcon.PALETTE);
        palette.setTooltip(Tooltip.create(tr("global_theme_hint", "craftingUi.theme")));
        for (int i = 0; i < model.files().size(); i++) {
            ConfigFile file = model.files().get(i);
            FlatButton tab = addRenderableWidget(new FlatButton(
                    panel.x() + 8 + i * tabW, panel.y() + 31, tabW - 3, 20, tr("file." + file.id()),
                    button -> selectFile(file)));
            if (i < icons.length && tabW >= 70) tab.icon(icons[i]);
            tab.setTooltip(Tooltip.create(Component.literal(file.fileName())));
            tabs.add(tab);
        }
        int sx = panel.x() + 4 * tabW + 28;
        search = addRenderableWidget(new PlanFlatEditBox(font, sx, panel.y() + 37,
                panel.right() - 16 - sx, 12, tr("search")));
        changed = addRenderableWidget(new FlatButton(panel.right()-74, panel.y()+59, 62, 18,
                tr("changed_only"), b -> { changedOnly = !changedOnly; refreshEntries(); }));
        search.setMaxLength(128);
        search.setValue(query);
        search.setResponder(v -> { query = v; refreshEntries(); });
        categoryList = addRenderableWidget(new CategoryList());
        configList = addRenderableWidget(new ConfigList());
        int btnY = panel.bottom() - 30;
        defaults = addRenderableWidget(new FlatButton(panel.x() + 12, btnY, 94, 20, tr("defaults"), button -> {
            visibleEntries().forEach(Option::resetDefault);
            refreshEntries();
            status = Component.empty();
        }));
        apply = addRenderableWidget(new FlatButton(panel.right() - 151, btnY, 66, 20, tr("apply"), button -> save()));
        addRenderableWidget(new FlatButton(panel.right() - 77, btnY, 65, 20,
                Component.translatable("gui.done"), button -> onClose()));
        apply.style(FlatButton.Style.PRIMARY);
        refreshCategories();
        refreshEntries();
        categoryList.setScrollAmount(lastCategoryScroll);
        configList.setScrollAmount(lastScroll);
    }

    @Override public void removed() {
        lastScroll = configList.getScrollAmount();
        lastCategoryScroll = categoryList.getScrollAmount();
    }

    @Override public boolean keyPressed(int key, int scan, int mods) {
        swallowSlash = false;
        if (key == GLFW.GLFW_KEY_S && hasControlDown()) {
            if (apply.active) save();
            return true;
        }
        if (key == GLFW.GLFW_KEY_SLASH && !search.isFocused() && !(configList.getFocused() != null && configList.getFocused().getFocused() instanceof EditBox)) {
            setFocused(search);
            swallowSlash = true;
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE && !query.isEmpty()) {
            search.setValue("");
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override public boolean charTyped(char ch, int mods) {
        if (swallowSlash && ch == '/') { swallowSlash = false; return true; }
        return super.charTyped(ch, mods);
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
        List<String> terms = UiTextMatch.splitTerms(query);
        return model.entries().stream()
                .filter(e -> e.file().equals(selectedFile))
                .filter(e -> !changedOnly || e.isDirty())
                .filter(e -> selectedCategory.isEmpty() || e.category().equals(selectedCategory))
                .filter(e -> UiTextMatch.matchesAllTerms(terms,
                        e.path(), e.displayName(),
                        selectedFile.categoryName(e.category()), e.description()))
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
        groupTitle = (selectedCategory.isEmpty() ? SharedText.ALL.text().getString() : selectedFile.categoryName(selectedCategory))
                + "  ·  " + configList.children().size();
        configList.setScrollAmount(0);
        updateControls();
    }

    private void updateControls() {
        if (apply == null) return;
        pending = model.changes().size();
        if (pending > 0 && !saving && !failed) status = Component.empty();
        apply.active = !saving && pending > 0 && model.isValid();
        changed.active = !saving;
        changed.style(changedOnly ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        for (int i = 0; i < tabs.size(); i++) {
            tabs.get(i).style(model.files().get(i).equals(selectedFile) ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        }
        defaults.active = !saving && ConfigScreenSave.isEditable(selectedFile) && !configList.children().isEmpty();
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
    }

    @Override
    void paint(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        drawWindowFrame(g, panel);
        int x = panel.x(), y = panel.y(), right = panel.right(), split = x + sidebarWidth + 4;
        PlanControlIcon.SLIDERS.paint(g, x + 16, y + 14, 13, Color.ACCENT.value());
        PlanSurface.strong(g, font, title.getString(), x + 28, y + 10, Color.TEXT.value());
        String env = tr(minecraft.hasSingleplayerServer() ? "singleplayer"
                : minecraft.getConnection() == null ? "main_menu" : "multiplayer").getString();
        g.drawString(font, env, right - 36 - font.width(env), y + 10, Color.MUTED.value(), false);
        int inset = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC ? 3 : 1;
        g.fill(split, y + 54, right - inset, panel.bottom() - 51, Color.BACKGROUND.value());
        PlanSurface.line(g, x+inset, y+54, right-inset, y+54, Color.BORDER.value());
        PlanSurface.line(g, split, y+54, split, panel.bottom()-51, Color.BORDER.value());
        PlanSurface.line(g, x+inset, panel.bottom()-51, right-inset, panel.bottom()-51, Color.BORDER.value());
        g.drawString(font, UiDraw.ellipsize(font,selectedFile.fileName(),sidebarWidth-13),x+10,y+64,Color.MUTED.value(),false);
        PlanSurface.strong(g,font,UiDraw.ellipsize(font,groupTitle, right-split-90),split+12,y+64,Color.TEXT.value());
        PlanSurface.button(g, search.getX()-17, y+31, search.getWidth()+23, 20, Color.BACKGROUND.value(),
                search.isFocused() ? Color.ACCENT.value() : Color.BORDER.value());
        PlanControlIcon.SEARCH.paint(g,search.getX()-9,y+41,10,Color.MUTED.value());
        search.setTextColor(Color.TEXT.value());
        search.setTextColorUneditable(Color.MUTED.value());
        widgets(g, mouseX, mouseY, partialTick);
        if (query.isEmpty() && !search.isFocused()) {
            g.drawString(font, UiDraw.ellipsize(font,tr("search").getString(),search.getWidth()-10),
                    search.getX(), search.getY(), Color.MUTED.value(), false);
            g.drawString(font,"/",right-20,y+37,Color.MUTED.value(),false);
        }
        Component footer = status;
        if (footer.getString().isEmpty()) {
            footer = !ConfigScreenSave.isEditable(selectedFile)
                    ? tr(selectedFile.spec().isLoaded() ? "read_only" : "not_loaded")
                    : pending > 0 && !model.isValid() ? tr("invalid")
                    : pending > 0 ? tr("unsaved", pending)
                    : tr("file." + selectedFile.id() + ".description");
        }
        g.drawString(font, font.plainSubstrByWidth(footer.getString(), panel.w() - 24),
                panel.x() + 12, panel.bottom() - 45, failed || pending > 0 && !model.isValid() ? Color.ERROR.value() : Color.MUTED.value(), false);
        configList.drawHoveredTooltip(g, mouseX, mouseY);
        if (configList.children().isEmpty()) {
            Component empty = tr("empty");
            g.drawString(font, empty.getVisualOrderText(),
                    panel.x() + sidebarWidth + (panel.w() - sidebarWidth - font.width(empty)) / 2,
                    panel.y() + 110, Color.MUTED.value(), false);
        }
    }

    @Override
    public void onClose() {
        leave(false);
    }

    private void leave(boolean closeWindow) {
        if (saving) return;
        Runnable exit = closeWindow && minecraft.level != null
                ? () -> CloseToGame.close(minecraft) : () -> minecraft.setScreen(parent);
        if (!model.isDirty()) { exit.run(); return; }
        minecraft.setScreen(new DiscardScreen(exit));
    }

    private final class DiscardScreen extends ConfigCanvas {
        private UiRect box;
        private final Runnable exit;
        DiscardScreen(Runnable exit) {
            super(tr("discard.title"));
            this.exit = exit;
        }
        @Override void layout() {
            box = UiRect.centered(logicalWidth, logicalHeight, Math.min(300, logicalWidth-12), 98);
            addRenderableWidget(new FlatButton(box.x()+14, box.bottom()-34, box.w()/2-18, 20,
                    Component.translatable("gui.cancel"), b -> onClose()));
            addRenderableWidget(new FlatButton(box.x()+box.w()/2+4, box.bottom()-34, box.w()/2-18, 20,
                    tr("discard.confirm"), b -> exit.run())).style(FlatButton.Style.PRIMARY);
        }
        @Override void paint(GuiGraphics g,int x,int y,float tick) {
            drawWindowFrame(g, box);
            PlanSurface.strong(g, font, title.getString(), box.x()+14, box.y()+10, Color.TEXT.value());
            g.drawString(font, tr("discard.message"), box.x()+14, box.y()+40, Color.MUTED.value(), false);
            widgets(g,x,y,tick);
        }
        @Override public void onClose() { minecraft.setScreen(RSIntegrationConfigScreen.this); }
    }

    private final class CategoryList extends ObjectSelectionList<CategoryRow> {
        private CategoryList() {
            super(Minecraft.getInstance(), sidebarWidth - 2, logicalHeight,
                    panel.y() + 79, panel.bottom() - 52, 24);
            setLeftPos(panel.x() + 4);
            setRenderBackground(false);
            setRenderTopAndBottom(false);
            setRenderSelection(false);
        }

        void clear() { clearEntries(); }
        void append(String category) { addEntry(new CategoryRow(category)); }
        @Override public int getRowWidth() { return sidebarWidth - 20; }
        @Override protected int getScrollbarPosition() { return getRight() - 7; }
    }

    private final class CategoryRow extends ObjectSelectionList.Entry<CategoryRow> {
        private final String category;

        private final String count, label;
        private CategoryRow(String category) {
            this.category = category;
            count = Long.toString(model.entries().stream().filter(e -> e.file().equals(selectedFile))
                    .filter(e -> category.isEmpty() || category.equals(e.category())).count());
            label = UiDraw.ellipsize(font, getNarration().getString(), sidebarWidth - 38 - font.width(count));
        }
        @Override public Component getNarration() {
            return category.isEmpty() ? SharedText.ALL.text() : Component.literal(selectedFile.categoryName(category));
        }

        @Override
        public void render(GuiGraphics g, int index, int y, int x, int rowWidth, int rowHeight,
                           int mouseX, int mouseY, boolean hovered, float partialTick) {
            boolean marked = selectedCategory.equals(category);
            if (marked || hovered) PlanSurface.button(g,x,y,rowWidth,rowHeight,
                    marked ? Color.SELECTED.value() : Color.HOVER.value(), marked ? Color.ACTIVE_BORDER.value() : Color.BORDER.value());
            g.drawString(font, label, x+5, y+6, marked ? Color.ACCENT.value() : Color.TEXT.value(), false);
            int cx = x + rowWidth - font.width(count) - 7;
            PlanSurface.button(g,cx-3,y+3,font.width(count)+6,14,marked ? Color.PANEL.value() : Color.HOVER.value(),0);
            g.drawString(font,count,cx,y+6,Color.TEXT.value(),false);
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
            super(Minecraft.getInstance(), panel.w() - sidebarWidth - 16, logicalHeight,
                    panel.y() + 78, panel.bottom() - 52, 40);
            setLeftPos(panel.x() + sidebarWidth + 9);
            setRenderBackground(false);
            setRenderTopAndBottom(false);
        }

        void clear() { clearEntries(); }
        void append(Option entry) { addEntry(new ConfigRow(entry)); }
        @Override public int getRowWidth() { return getWidth() - 20; }
        @Override protected int getScrollbarPosition() { return getRight() - 7; }

        void drawHoveredTooltip(GuiGraphics g, int mouseX, int mouseY) {
            if (!isMouseOver(mouseX, mouseY)) return;
            ConfigRow hovered = getHovered();
            if (hovered == null || mouseX >= getRowRight() - 157) return;
            if (hovered.tooltip == null) {
                var lines = font.split(description(hovered.entry), Math.min(330, logicalWidth - 30));
                hovered.tooltip = lines.subList(0, Math.min(lines.size(), (logicalHeight-38)/11));
            }
            g.renderTooltip(font, hovered.tooltip, mouseX, mouseY);
        }
    }

    private static Component description(Option entry) {
        MutableComponent tip = Component.literal(entry.displayName()).append("\n" + entry.path());
        if (!entry.description().isBlank()) tip.append("\n" + entry.description());
        tip.append("\n").append(tr("default_value", entry.defaultText()));
        if (!entry.range().isEmpty()) tip.append("\n").append(tr("range", entry.range()));
        if (entry.requiresRestart()) tip.append("\n").append(tr("restart"));
        return tip;
    }

    private final class DetailsScreen extends ConfigCanvas {
        private final Option entry;
        private List<FormattedCharSequence> lines;
        private UiRect box;
        private int top, visible;
        DetailsScreen(Option entry) {
            super(name(entry));
            this.entry = entry;
        }
        @Override void layout() {
            int w = Math.min(430, logicalWidth - 24);
            lines = font.split(description(entry),w-32);
            visible = Math.min(lines.size(),(logicalHeight-104)/12);
            top = Math.max(0,Math.min(top,lines.size()-visible));
            box = UiRect.centered(logicalWidth,logicalHeight,w,visible*12+80);
            addRenderableWidget(new FlatButton(box.x()+12,box.bottom()-32,86,20,
                    tr("copy_path"),b -> minecraft.keyboardHandler.setClipboard(entry.path())));
            addRenderableWidget(new FlatButton(box.right()-88,box.bottom()-32,76,20,
                    Component.translatable("gui.done"),b -> onClose())).style(FlatButton.Style.PRIMARY);
        }
        @Override public boolean mouseScrolled(double mx,double my,double amount) {
            top = Math.max(0,Math.min(lines.size()-visible,top-(int)Math.signum(amount)*3));
            return true;
        }
        @Override void paint(GuiGraphics g,int mx,int my,float tick) {
            drawWindowFrame(g,box);
            PlanSurface.strong(g,font,UiDraw.ellipsize(font,title.getString(),box.w()-24),box.x()+12,box.y()+10,Color.TEXT.value());
            for (int i=0;i<visible;i++) g.drawString(font,lines.get(top+i),box.x()+12,box.y()+36+12*i,Color.MUTED.value(),false);
            if (lines.size() > visible) {
                int y = box.y()+36+visible*12*top/lines.size();
                g.fill(box.right()-9,y,box.right()-6,y+Math.max(5,visible*visible*12/lines.size()),Color.ACCENT.value());
            }
            widgets(g,mx,my,tick);
        }
        @Override public void onClose() { minecraft.setScreen(RSIntegrationConfigScreen.this); }
    }

    private final class ConfigRow extends ContainerObjectSelectionList.Entry<ConfigRow> {
        private final Option entry;
        private final AbstractWidget editor;
        private final FlatButton reset;
        private final String heading, detail;
        private final List<AbstractWidget> controls;
        private final AbstractWidget extra;
        private final FlatButton info;
        private List<FormattedCharSequence> tooltip;

        private ConfigRow(Option entry) {
            this.entry = entry;
            int available = configList.getRowWidth() - 165;
            heading = UiDraw.ellipsize(font,entry.displayName(),available);
            detail = UiDraw.ellipsize(font,summary(entry),available);
            if (entry.isBoolean()) {
                editor = new FlatButton(0, 0, 32, 18, editorLabel(), button -> {
                    entry.setText(String.valueOf(!Boolean.TRUE.equals(entry.parsed())));
                    button.setMessage(editorLabel());
                    updateControls();
                });
            } else if (entry.parsed() instanceof CraftingUiTheme) {
                editor = new FlatButton(0, 0, 99, 18, editorLabel(), button -> {
                    CraftingUiTheme theme = (CraftingUiTheme)entry.parsed();
                    entry.setText((hasShiftDown() ? theme.previous() : theme.next()).name());
                    button.setMessage(editorLabel());
                    updateControls();
                });
            } else if (entry.isList()) {
                editor = new FlatButton(0, 0, 99, 18, editorLabel(),
                        button -> minecraft.setScreen(new ListEditorScreen(entry)));
            } else {
                EditBox input = new PlanFlatEditBox(font, 0, 0, 89, 11, name(entry));
                input.setMaxLength(1024);
                input.setValue(entry.text());
                input.setResponder(v -> { entry.setText(v); updateControls(); });
                editor = input;
            }
            extra = auxiliary();
            reset = new FlatButton(0, 0, 18, 18, Component.literal("↺"), button -> {
                entry.resetDefault();
                if (editor instanceof EditBox input) input.setValue(entry.text());
                else editor.setMessage(editorLabel());
                updateControls();
            });
            info = new FlatButton(0,0,available+8,34,name(entry),
                    b -> minecraft.setScreen(new DetailsScreen(entry))) {
                @Override public void renderWidget(GuiGraphics g,int mx,int my,float tick) {
                    if (isFocused()) PlanSurface.line(g,getX(),getY()+32,getX()+getWidth(),getY()+32,Color.ACCENT.value());
                }
            };
            controls = extra == null ? List.of(info,editor,reset) : List.of(info,editor,extra,reset);
            reset.tool(PlanControlIcon.UNDO);
            reset.setTooltip(Tooltip.create(Component.translatable("controls.reset").append(" · ")
                    .append(tr("default_value", entry.defaultText()))));
        }

        private AbstractWidget auxiliary() {
            if (!(editor instanceof EditBox input)) return null;
            if (entry.defaultText().startsWith("#") && entry.defaultText().matches("#([a-fA-F0-9]{6}|[a-fA-F0-9]{8})")) {
                return new FlatButton(0,0,18,18,name(entry), b -> minecraft.setScreen(new TintScreen(entry))) {
                    @Override public void renderWidget(GuiGraphics g, int mx, int my, float tick) {
                        int color = entry.isValid() ? tint(entry.text()) : Color.ERROR.value();
                        PlanSurface.button(g, getX(), getY(), 18, 18, color, WidgetHighlight.visible(this) ? Color.TEXT.value() : Color.NODE_BORDER.value());
                    }
                };
            }
            String[] bounds = entry.range().split("~");
            if (bounds.length != 2) return null;
            try {
                double low = Double.parseDouble(bounds[0]), high = Double.parseDouble(bounds[1]);
                if (!(high > low && high-low <= 5000)) return null;
                boolean decimal = entry.defaultText().contains(".");
                input.setWidth(52);
                return new AbstractSliderButton(0,0,52,18,name(entry),0) {
                    @Override protected void updateMessage() {}
                    @Override protected void applyValue() {
                        double raw = low + value*(high-low);
                        input.setValue(decimal ? Double.toString(Math.max(low, Math.min(high, Math.round(raw*100)/100d)))
                                : Long.toString(Math.round(raw)));
                    }
                    @Override public void renderWidget(GuiGraphics g,int mx,int my,float tick) {
                        if (entry.parsed() instanceof Number n) value = Math.max(0, Math.min(1, (n.doubleValue()-low)/(high-low)));
                        track(g,getX(),getY(),getWidth(),value,active ? Color.ACCENT.value() : Color.MUTED.value(),WidgetHighlight.visible(this));
                    }
                };
            } catch (NumberFormatException ignored) {
                // 无界范围和非数值配置仍使用文本框。
                return null;
            }
        }

        private Component editorLabel() {
            if (entry.isBoolean()) return tr(Boolean.TRUE.equals(entry.parsed()) ? "enabled" : "disabled");
            if (entry.parsed() instanceof CraftingUiTheme theme) {
                return tr("crafting_theme." + theme.name().toLowerCase(Locale.ROOT));
            }
            return tr("edit_list", entry.parsed() instanceof List<?> list ? list.size() : 0);
        }

        private void tick() { if (editor instanceof EditBox input) input.tick(); }
        @Override public List<? extends GuiEventListener> children() { return controls; }
        @Override public List<? extends NarratableEntry> narratables() { return controls; }

        @Override
        public void render(GuiGraphics g, int index, int y, int x, int rowWidth, int rowHeight,
                           int mouseX, int mouseY, boolean hovered, float partialTick) {
            int labelColor = !entry.isValid() ? Color.ERROR.value() : entry.isDirty() ? Color.ACCENT.value() : Color.TEXT.value();
            PlanSurface.button(g,x,y,rowWidth,rowHeight,hovered ? Color.HOVER.value() : Color.SURFACE.value(),
                    entry.isDirty() ? labelColor : Color.BORDER.value());
            PlanSurface.strong(g,font,heading,x+8,y+7,labelColor);
            g.drawString(font,detail,x+8,y+21,Color.MUTED.value(),false);
            info.setX(x+5);
            info.setY(y+1);
            info.active = !saving;
            info.render(g,mouseX,mouseY,partialTick);
            boolean editable = !saving && ConfigScreenSave.isEditable(entry.file());
            editor.active = reset.active = editable;
            int controlY = y + (rowHeight - 18) / 2, editorX = x + rowWidth - 31 - editor.getWidth();
            if (extra != null) {
                extra.active = editable;
                extra.setX(editorX - extra.getWidth() - 10);
                extra.setY(controlY);
                extra.render(g, mouseX, mouseY, partialTick);
            }
            reset.setX(x + rowWidth - 24);
            reset.setY(controlY);
            if (editor instanceof EditBox input) {
                input.setX(editorX);
                input.setY(controlY + 5);
                input.setEditable(editable);
                input.setTextColor(Color.TEXT.value());
                input.setTextColorUneditable(Color.MUTED.value());
                PlanSurface.button(g, editorX-5, controlY, input.getWidth()+10, 18, Color.BACKGROUND.value(),
                        !entry.isValid() ? Color.ERROR.value() : input.isFocused() ? Color.ACCENT.value() : Color.NODE_BORDER.value());
                input.render(g, mouseX, mouseY, partialTick);
            } else {
                editor.setX(editorX);
                editor.setY(controlY);
                if (entry.isBoolean() && editor instanceof FlatButton toggle) {
                    toggle.toggle(Boolean.TRUE.equals(entry.parsed()));
                }
                editor.render(g, mouseX, mouseY, partialTick);
            }
            reset.render(g, mouseX, mouseY, partialTick);
        }

    }

    private static int tint(String text) {
        if (text.length() < 7) return Color.ERROR.value();
        try { return 0xFF000000 | Integer.parseInt(text.substring(text.length()-6),16); }
        catch (NumberFormatException invalid) { return Color.ERROR.value(); }
    }

    private static void track(GuiGraphics g,int x,int y,int w,double value,int tint,boolean hot) {
        int thumb = x + 4 + (int)Math.round(value*(w-8));
        g.fill(x+3,y+8,x+w-3,y+10,Color.NODE_BORDER.value());
        g.fill(x+3,y+8,thumb,y+10,tint);
        PlanControlIcon.DISC.paint(g,thumb,y+9,hot ? 11 : 9,tint);
    }

    private final class TintScreen extends ConfigCanvas {
        private final Option entry;
        private final String prefix;
        private int rgb;
        private UiRect box;
        TintScreen(Option entry) {
            super(name(entry));
            this.entry = entry;
            String text = entry.isValid() ? entry.text() : entry.defaultText();
            rgb = tint(text);
            prefix = text.length() == 9 ? text.substring(0,3) : "#";
        }
        @Override void layout() {
            box = UiRect.centered(logicalWidth,logicalHeight,270,154);
            for (int i=0; i<3; i++) {
                int shift = 16-i*8;
                int channel = i;
                addRenderableWidget(new AbstractSliderButton(box.x()+33,box.y()+36+i*24,157,18,
                        Component.literal("RGB".substring(i,i+1)),((rgb >> shift)&255)/255d) {
                    @Override protected void updateMessage() {}
                    @Override protected void applyValue() {
                        rgb = (rgb & ~(255 << shift)) | ((int)Math.round(255*value) << shift);
                    }
                    @Override public void renderWidget(GuiGraphics g,int mx,int my,float tick) {
                        int color = switch (channel) {
                            case 0 -> Color.ERROR.value();
                            case 1 -> Color.READY.value();
                            default -> Color.ACCENT.value();
                        };
                        g.drawString(font,getMessage(),getX()-17,getY()+5,Color.TEXT.value(),false);
                        track(g,getX(),getY(),getWidth(),value,color,WidgetHighlight.visible(this));
                    }
                });
            }
            addRenderableWidget(new FlatButton(box.x()+93,box.bottom()-32,76,20,
                    Component.translatable("gui.cancel"),b -> onClose()));
            addRenderableWidget(new FlatButton(box.x()+178,box.bottom()-32,76,20,
                    Component.translatable("gui.done"),b -> {
                entry.setText(prefix+String.format(Locale.ROOT,"%06X",rgb & 0xFFFFFF));
                onClose();
            })).style(FlatButton.Style.PRIMARY);
        }
        @Override void paint(GuiGraphics g,int mx,int my,float tick) {
            drawWindowFrame(g,box);
            PlanSurface.strong(g,font,UiDraw.ellipsize(font,title.getString(),box.w()-24),box.x()+12,box.y()+10,Color.TEXT.value());
            PlanSurface.card(g,box.x()+206,box.y()+42,48,48,rgb,Color.NODE_BORDER.value(),false);
            widgets(g,mx,my,tick);
        }
        @Override public void onClose() { minecraft.setScreen(RSIntegrationConfigScreen.this); }
    }

    private final class ListEditorScreen extends ConfigCanvas {
        private final Option entry;
        private UiRect box = UiRect.EMPTY;
        private MultiLineEditBox input;
        private FlatButton done;
        private String draft;

        private ListEditorScreen(Option entry) {
            super(name(entry));
            this.entry = entry;
            draft = entry.parsed() instanceof List<?> list
                    ? String.join("\n", list.stream().map(String::valueOf).toList()) : "";
        }

        @Override
        void layout() {
            box = UiRect.centered(logicalWidth, logicalHeight, Math.min(480, logicalWidth - 30), Math.min(290, logicalHeight - 60));
            input = addRenderableWidget(new StyledMultiLineEditBox(font, box.x() + 12, box.y() + 46,
                    box.w() - 24, box.h() - 95, tr("list_hint"), title));
            input.setCharacterLimit(262144);
            input.setValue(draft);
            input.setValueListener(v -> { draft = v; validateDraft(); });
            done = addRenderableWidget(new FlatButton(box.right() - 150, box.bottom() - 30,
                    64, 20, Component.translatable("gui.done"), button -> {
                        entry.setText(ConfigEditorModel.listInputToJson(draft));
                        minecraft.setScreen(RSIntegrationConfigScreen.this);
                    }));
            addRenderableWidget(new FlatButton(box.right() - 78, box.bottom() - 30,
                    64, 20, Component.translatable("gui.cancel"), button -> onClose()));
            done.style(FlatButton.Style.PRIMARY);
            validateDraft();
            setInitialFocus(input);
        }

        private void validateDraft() {
            if (done != null) done.active = entry.accepts(ConfigEditorModel.listInputToJson(draft));
        }

        @Override public void tick() { input.tick(); }

        @Override
        void paint(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            drawWindowFrame(g, box);
            g.drawString(font, font.plainSubstrByWidth(title.getString(), box.w() - 24), box.x() + 12, box.y() + 10, Color.TEXT.value(), false);
            g.drawString(font, tr("list_editor_hint"), box.x() + 12, box.y() + 32, Color.MUTED.value(), false);
            widgets(g, mouseX, mouseY, partialTick);
            if (!done.active) g.drawString(font, tr("invalid_list"), box.x() + 12, box.bottom() - 46, Color.ERROR.value(), false);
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
            // 原版多行编辑框的文字和光标固定为白色，浅色主题也要选用调色板中较暗的底色。
            int base = Color.BACKGROUND.value();
            if ((base >> 8 & 255) > 115) base = CraftingUiTheme.blend(Color.TEXT.value(), base, 12);
            UiDraw.box(g, new UiRect(getX(), getY(), getWidth(), getHeight()), base, isFocused() ? Color.ACCENT.value() : Color.NODE_BORDER.value());
        }
    }
}
