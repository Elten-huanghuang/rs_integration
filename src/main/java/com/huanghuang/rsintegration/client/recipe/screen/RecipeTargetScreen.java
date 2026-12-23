package com.huanghuang.rsintegration.client.recipe.screen;

import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.client.ui.CloseToGame;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterScreen;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.client.recipe.screen.RecipeTargetChoices.Entry;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.Variant;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 选定动态配方的成品后，才将原始候选交给合成计划。 */
public final class RecipeTargetScreen extends ControlCenterScreen {
    private static final int HEADER = 32;
    private static final int FOOTER = 30;
    private static final int INSET = 10;
    private static final int TOOLBAR = 28;
    private static final int ROW_HEIGHT = 30;
    private static final int GAP = 4;

    @Nullable private final Screen parent;
    private final List<Variant> options;
    private final Consumer<Variant> submit;
    private final List<OptionButton> buttons = new ArrayList<>();
    private RecipeTargetChoices choices;
    private List<Entry> entries;
    private int selectedBase, selectedMaterial;
    @Nullable private RecipeTargetFilter menu;
    private UiRect searchArea = UiRect.EMPTY;
    @Nullable private FlatButton clearFilters;
    private boolean skipSlash;
    private List<Entry> filtered;
    private Layout layout;
    private FlatButton previous;
    private FlatButton next;
    private PlanFlatEditBox search;
    private String query = "";
    private int first;
    private Component count = Component.empty();

    public RecipeTargetScreen(@Nullable Screen parent, List<Variant> options, Consumer<Variant> submit) {
        super(Component.translatable("rsi.recipe.target.title"));
        this.parent = parent;
        this.options = List.copyOf(options);
        this.submit = submit;
    }

    @Override
    protected void initCenter() {
        if (choices == null) {
            choices = new RecipeTargetChoices(minecraft, options);
            entries = choices.entries();
        }
        buttons.clear();
        menu = null;
        search = null;
        skipSlash = false;
        clearFilters = null;
        if (centerMoon()) {
            initPicker();
            return;
        }
        selectedBase = selectedMaterial = 0;
        layout = Layout.fit(width, height, entries.size());
        int footerY = layout.footerY() + 6;
        if (!entries.isEmpty()) {
            Component searchLabel = Component.translatable("rsi.recipe.target.search");
            search = new PlanFlatEditBox(font, layout.x() + INSET + 6, layout.y() + HEADER + 12,
                    layout.width() - 2 * INSET - 12, 12, searchLabel);
            search.setMaxLength(100);
            search.setHint(searchLabel);
            search.setValue(query);
            search.setResponder(value -> {
                query = value;
                first = 0;
                filter();
            });
            addRenderableWidget(search);
        }
        previous = pageButton(layout.x() + INSET, footerY, "<", "rsi.recipe.target.previous", -1);
        next = pageButton(layout.x() + INSET + 68, footerY, ">", "rsi.recipe.target.next", 1);
        FlatButton back = new FlatButton(layout.x() + layout.width() - INSET - 62, footerY,
                62, 18, CommonComponents.GUI_BACK, ignored -> onClose());
        back.setTabOrderGroup(1);
        addRenderableWidget(back);
        filter();
    }

    private FlatButton pageButton(int x, int y, String icon, String tooltip, int direction) {
        FlatButton button = new FlatButton(x, y, 18, 18, Component.literal(icon), ignored -> page(direction));
        button.setTooltip(Tooltip.create(Component.translatable(tooltip)));
        button.setTabOrderGroup(1);
        return addRenderableWidget(button);
    }

    @Override
    public void tick() {
        if (search != null) search.tick();
    }

    @Override protected Rect2i centerBounds() {
        if (layout == null) return new Rect2i(0, 0, 0, 0);
        return new Rect2i(layout.x(), layout.y(), layout.width(), layout.height());
    }

    private void initPicker() {
        layout = Layout.moon(canvasWidth(), canvasHeight(), entries.size());
        int x = layout.x(), y = layout.y(), right = x + layout.width(), mid = x + layout.width() / 2;
        int fy = layout.footerY() + 8;
        addRenderableWidget(new FlatButton(right - 29, y + 8, 18, 18,
                Component.translatable("rsi.control_center.close.title"), ignored -> CloseToGame.close(minecraft)).tool(PlanControlIcon.CLOSE));
        if (!entries.isEmpty()) {
            int end = right - INSET;
            int sy = y + 44;
            if (choices.materials().size() > 1) {
                addRenderableWidget(new RecipeTargetFilter(font, end - 76, sy, canvasHeight(), choices.materials(),
                        selectedMaterial, PlanControlIcon.SPARK, this::openFilter, index -> {
                    selectedMaterial = index;
                    first = 0;
                    filter();
                }));
                end -= 82;
            }
            if (choices.bases().size() > 1) {
                addRenderableWidget(new RecipeTargetFilter(font, end - 76, sy, canvasHeight(), choices.bases(),
                        selectedBase, PlanControlIcon.BOX, this::openFilter, index -> {
                    selectedBase = index;
                    first = 0;
                    filter();
                }));
                end -= 82;
            }
            searchArea = new UiRect(x + INSET, sy, end - x - INSET, 20);
            Component hint = Component.translatable("rsi.recipe.target.search_long");
            search = new PlanFlatEditBox(font, searchArea.x() + 17, sy + 6, searchArea.w() - 34, 11, hint);
            search.setMaxLength(100);
            search.setHint(hint);
            search.setValue(query);
            search.setResponder(value -> {
                query = value;
                first = 0;
                filter();
            });
            addRenderableWidget(search);
            clearFilters = addRenderableWidget(new FlatButton(mid - 44, (sy + 20 + layout.footerY()) / 2 + 6,
                    88, 19, Component.translatable("rsi.recipe.target.clear"), ignored -> {
                query = "";
                first = selectedBase = selectedMaterial = 0;
                rebuildWidgets();
            }));
        }
        previous = pageButton(mid - 44, fy, "<", "rsi.recipe.target.previous", -1);
        next = pageButton(mid + 26, fy, ">", "rsi.recipe.target.next", 1);
        addRenderableWidget(new FlatButton(right - 61, fy, 50, 19,
                CommonComponents.GUI_BACK, ignored -> onClose()).icon(PlanControlIcon.BACK));
        filter();
    }

    private void openFilter(Button button) {
        menu = (RecipeTargetFilter) button;
        menu.focusSelected();
    }

    private void filter() {
        filtered = query.isBlank() && selectedBase == 0 && selectedMaterial == 0 ? entries
                : entries.stream().filter(entry -> entry.matches(query, selectedBase, selectedMaterial)).toList();
        if (clearFilters != null) clearFilters.visible = filtered.isEmpty();
        first = Math.min(first / layout.capacity(), pageCount() - 1) * layout.capacity();
        count = Component.translatable("rsi.recipe.target.count", filtered.size());
        refreshPage();
    }

    private int pageCount() {
        return Math.max(1, (filtered.size() + layout.capacity() - 1) / layout.capacity());
    }

    private void refreshPage() {
        for (OptionButton button : buttons) {
            if (getFocused() == button) {
                button.setFocused(false);
                setFocused(null);
            }
            removeWidget(button);
        }
        buttons.clear();
        previous.visible = next.visible = pageCount() > 1;
        previous.active = first > 0;
        next.active = first + layout.capacity() < filtered.size();
        int end = Math.min(filtered.size(), first + layout.capacity());
        for (int i = first; i < end; i++) {
            int index = i - first;
            buttons.add(addRenderableWidget(new OptionButton(
                    layout.optionX(index), layout.optionY(index), layout.optionWidth(), filtered.get(i))));
        }
    }

    private void page(int direction) {
        int target = first / layout.capacity() + direction;
        if (target < 0 || target >= pageCount()) return;
        first = target * layout.capacity();
        refreshPage();
    }

    @Override
    protected boolean centerMouseScrolled(double mouseX, double mouseY, double delta) {
        if (menu != null) {
            menu.wheel(delta);
            return true;
        }
        if (delta != 0 && pageCount() > 1) {
            page(delta > 0 ? -1 : 1);
            return true;
        }
        return super.centerMouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    protected void renderCenter(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (centerMoon()) renderPicker(g, partialTick);
        else renderClassic(g, partialTick);
        renderWidgets(g, menu == null ? mouseX : -1000, menu == null ? mouseY : -1000, partialTick);
        if (menu != null) {
            menu.renderMenu(g, mouseX, mouseY);
            return;
        }
        for (OptionButton button : buttons) {
            if (button.isMouseOver(mouseX, mouseY)) {
                g.renderTooltip(font, button.hoveredStack(mouseX), mouseX, mouseY);
                break;
            }
        }
    }

    private void renderClassic(GuiGraphics g, float partialTick) {
        ControlCenterChrome.renderFrame(g, width, height, layout.x(), layout.y(), layout.width(), layout.height(),
                HEADER, FOOTER, partialTick, UiBackgroundTarget.PLAN);
        ControlCenterChrome.drawHubIcon(g, layout.x() + INSET, layout.y() + 7, 18, 0);
        ControlCenterChrome.drawHeaderTitle(g, font, layout.x() + INSET + 24, layout.y(),
                layout.x() + layout.width() - INSET, title, count, Color.MUTED.value());
        if (search != null) {
            int x = layout.x() + INSET;
            int y = layout.y() + HEADER + 6;
            PlanUiDraw.well(g, x, y, layout.width() - INSET * 2, 20);
            if (search.isFocused()) g.renderOutline(x, y, layout.width() - INSET * 2, 20, Color.ACTIVE_BORDER.value());
            search.setTextColor(Color.TEXT.value());
        }
        if (filtered.isEmpty()) {
            Component message = Component.translatable(entries.isEmpty()
                    ? "rsi.recipe.target.none" : "rsi.recipe.target.no_matches");
            int top = layout.y() + HEADER + (entries.isEmpty() ? 0 : TOOLBAR);
            var lines = font.split(message, layout.width() - INSET * 2);
            int lineY = (top + layout.footerY() - lines.size() * font.lineHeight) / 2;
            for (var line : lines) {
                g.drawString(font, line, layout.x() + (layout.width() - font.width(line)) / 2,
                        lineY, Color.MUTED.value(), false);
                lineY += font.lineHeight;
            }
        }
        if (pageCount() > 1) {
            String label = (first / layout.capacity() + 1) + " / " + pageCount();
            String pageText = PlanWorkspaceChrome.fitText(font, label, 46);
            g.drawString(font, pageText, layout.x() + INSET + 43 - font.width(pageText) / 2,
                    PlanUiDraw.textCenterY(font, layout.footerY(), FOOTER), Color.MUTED.value(), false);
        }
    }

    private void renderPicker(GuiGraphics g, float pt) {
        int x = layout.x(), y = layout.y(), mid = x + layout.width() / 2;
        ControlCenterChrome.renderFrame(g, canvasWidth(), canvasHeight(), x, y, layout.width(), layout.height(),
                34, layout.footer(), pt, UiBackgroundTarget.PLAN);
        if (!choices.template().isEmpty()) g.renderItem(choices.template(), x + 11, y + 9);
        else PlanControlIcon.BOX.paint(g, x + 19, y + 17, 13, Color.ACCENT.value());
        String heading = PlanWorkspaceChrome.fitText(font, title.getString(), layout.width() - 74);
        g.pose().pushPose();
        g.pose().translate(x + 33, y + 12, 0);
        g.pose().scale(1.12f, 1.12f, 1);
        PlanSurface.strong(g, font, heading, 0, 0, Color.TEXT.value());
        g.pose().popPose();
        int labelX = x + 42 + Math.round(font.width(heading) * 1.12f);
        if (!choices.pattern().isEmpty()) {
            g.drawString(font, PlanWorkspaceChrome.fitText(font, choices.pattern(), x + layout.width() - labelX - 32),
                    labelX, y + 14, Color.MUTED.value(), false);
        }
        if (search != null) {
            search.setTextColor(Color.TEXT.value());
            int cy = searchArea.y() + searchArea.h() / 2;
            PlanSurface.button(g, searchArea.x(), searchArea.y(), searchArea.w(), searchArea.h(),
                    Color.BACKGROUND.value(), (search.isFocused() ? Color.ACCENT : Color.BORDER).value());
            PlanControlIcon.SEARCH.paint(g, searchArea.x() + 8, cy, 9, Color.MUTED.value());
            if (!query.isEmpty()) {
                PlanControlIcon.CLOSE.paint(g, searchArea.right() - 8, cy, 8, Color.MUTED.value());
            } else if (!search.isFocused()) {
                PlanSurface.button(g, searchArea.right() - 13, cy - 6, 10, 12, Color.FRAME.value(), Color.BORDER.value());
                g.drawString(font, "/", searchArea.right() - 10, cy - 4, Color.MUTED.value(), false);
            }
        }
        if (filtered.isEmpty()) {
            var message = Component.translatable(entries.isEmpty()
                    ? "rsi.recipe.target.none" : "rsi.recipe.target.no_matches");
            int cy = (y + layout.bodyTop() + layout.footerY()) / 2;
            g.drawString(font, message, mid - font.width(message) / 2, cy - (entries.isEmpty() ? 4 : 16),
                    Color.MUTED.value(), false);
        }
        g.drawString(font, count, x + INSET + 1, layout.footerY() + 13, Color.MUTED.value(), false);
        if (pageCount() > 1) {
            String page = (first / layout.capacity() + 1) + " / " + pageCount();
            g.drawString(font, page, mid - font.width(page) / 2, layout.footerY() + 13, Color.TEXT.value(), false);
        }
    }

    @Override protected boolean centerMouseClicked(double x, double y, int button) {
        if (menu != null) {
            RecipeTargetFilter active = menu;
            if (button == 0 && active.grabScrollbar(x, y)) return true;
            active.releaseScrollbar();
            menu = null;
            if (button == 0) active.click(x, y);
            // 点击另一个筛选器时只切换菜单，避免选中底层物品。
            if (active.isMouseOver(x, y)) return true;
            for (var child : children()) {
                if (child instanceof RecipeTargetFilter f && f != active && f.isMouseOver(x, y)) {
                    return super.centerMouseClicked(x, y, button);
                }
            }
            return true;
        }
        if (centerMoon() && search != null && button == 0) {
            if (searchArea.contains(x, y)) {
                setFocused(search);
                if (!query.isEmpty() && x >= searchArea.right() - 16) search.setValue("");
                else search.mouseClicked(x, y, button);
                return true;
            }
            if (search.isFocused()) setFocused(null);
        }
        return super.centerMouseClicked(x, y, button);
    }

    @Override protected boolean centerMouseDragged(double x, double y, int button, double dx, double dy) {
        if (menu != null) { menu.dragScrollbar(y, button); return true; }
        return super.centerMouseDragged(x, y, button, dx, dy);
    }

    @Override protected boolean centerMouseReleased(double x, double y, int button) {
        if (menu != null && button == 0) menu.releaseScrollbar();
        return super.centerMouseReleased(x, y, button);
    }

    @Override protected boolean centerKeyPressed(int key, int scan, int mods) {
        skipSlash = false;
        if (!centerMoon()) return super.centerKeyPressed(key, scan, mods);
        if (menu != null) {
            if (menu.menuKey(key)) menu = null;
            return true;
        }
        boolean typing = search != null && search.isFocused();
        if (key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN) {
            boolean focusCard = getFocused() instanceof OptionButton;
            page(key == GLFW.GLFW_KEY_PAGE_UP ? -1 : 1);
            if (focusCard && !buttons.isEmpty()) setFocused(buttons.get(0));
            return true;
        }
        if (typing && key == GLFW.GLFW_KEY_ESCAPE) {
            if (!query.isEmpty()) search.setValue("");
            else setFocused(null);
            return true;
        }
        if (typing && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
            if (filtered.size() == 1) buttons.get(0).onPress();
            else if (!buttons.isEmpty()) setFocused(buttons.get(0));
            return true;
        }
        if (!typing && search != null && key == GLFW.GLFW_KEY_SLASH && mods == 0) {
            skipSlash = true;
            setFocused(search);
            search.setHighlightPos(0);
            search.setCursorPosition(query.length());
            return true;
        }
        int move = switch (key) {
            case GLFW.GLFW_KEY_UP -> -layout.columns();
            case GLFW.GLFW_KEY_DOWN -> layout.columns();
            case GLFW.GLFW_KEY_LEFT -> typing ? 0 : -1;
            case GLFW.GLFW_KEY_RIGHT -> typing ? 0 : 1;
            default -> 0;
        };
        if (move != 0 && !buttons.isEmpty()) {
            int focused = buttons.indexOf(getFocused());
            int index = focused < 0 ? first : first + focused + move;
            if (index >= 0 && index < filtered.size()) {
                if (index < first || index >= first + layout.capacity()) page(Integer.signum(move));
                setFocused(buttons.get(index - first));
            }
            return true;
        }
        return super.centerKeyPressed(key, scan, mods);
    }

    @Override public boolean charTyped(char ch, int mods) {
        if (menu != null) return true;
        if (skipSlash) {
            skipSlash = false;
            if (ch == '/') return true;
        }
        return super.charTyped(ch, mods);
    }

    private final class OptionButton extends Button {
        private final Variant variant;
        private final Entry entry;
        private final String name;
        private final String detail;

        private OptionButton(int x, int y, int width, Entry entry) {
            super(x, y, width, RecipeTargetScreen.this.layout.rowHeight(), entry.detail().isBlank() ? entry.name()
                    : Component.translatable("rsi.recipe.target.detail", entry.name(), entry.detail()),
                    ignored -> {
                        onClose();
                        submit.accept(entry.variant());
                    }, DEFAULT_NARRATION);
            this.entry = entry;
            variant = entry.variant();
            name = entry.name().getString();
            detail = entry.detail();
        }

        private ItemStack hoveredStack(int mouseX) {
            return !variant.base().isEmpty() && mouseX < getX() + (centerMoon() ? 30 : 26) ? variant.base() : variant.output();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY();
            boolean hover = WidgetHighlight.visible(this);
            if (centerMoon()) {
                renderCard(g, x, y, hover);
                return;
            }
            int accent = hover ? Color.ACCENT.value() : 0;
            PlanUiDraw.card(g, x, y, getWidth(), ROW_HEIGHT, ControlCenterChrome.cardFill(false, hover, false),
                    ControlCenterChrome.cardBorder(false, hover, false), accent);
            int slotX = x + 6;
            int slotY = y + 5;
            if (!variant.base().isEmpty()) {
                drawSlot(g, variant.base(), slotX, slotY, 0);
                g.drawString(font, "›", slotX + 23, y + 11, Color.MUTED.value(), false);
                slotX += 33;
            }
            drawSlot(g, variant.output(), slotX, slotY, accent);
            int textX = slotX + 26;
            int textWidth = x + getWidth() - textX - 7;
            boolean hasDetail = !detail.isBlank();
            int titleY = hasDetail ? y + 5 : PlanUiDraw.textCenterY(font, y, ROW_HEIGHT);
            g.drawString(font, PlanWorkspaceChrome.fitText(font, name, textWidth),
                    textX, titleY, Color.TEXT.value(), false);
            if (hasDetail) {
                g.drawString(font, PlanWorkspaceChrome.fitText(font, detail, textWidth),
                        textX, y + 16, Color.MUTED.value(), false);
            }
        }

        private void renderCard(GuiGraphics g, int x, int y, boolean hover) {
            int right = x + getWidth(), top = y + 7;
            PlanSurface.card(g, x, y, getWidth(), getHeight(),
                    (hover ? Color.SELECTED : Color.SURFACE).value(),
                    (hover ? Color.ACTIVE_BORDER : Color.BORDER).value(), false);
            int left = x + 7;
            if (!variant.base().isEmpty()) {
                slot(g, variant.base(), left, top, false);
                PlanControlIcon.CHEVRON_RIGHT.paint(g, left + 30, y + 18, 8, Color.MUTED.value());
                left += 37;
            }
            slot(g, variant.output(), left, top, true);
            left += 32;
            int space = right - left - 15;
            int badge = entry.extra().isEmpty() ? 0 : font.width(entry.extra()) + 16;
            String title = PlanWorkspaceChrome.fitText(font, name, space - badge);
            PlanSurface.strong(g, font, title, left, y + (detail.isBlank() ? 14 : 7), Color.TEXT.value());
            if (badge > 0) {
                int at = left + font.width(title) + 8;
                PlanControlIcon.SPARK.paint(g, at, y + (detail.isBlank() ? 18 : 11), 8, Color.ACCENT.value());
                g.drawString(font, entry.extra(), at + 6, y + (detail.isBlank() ? 14 : 7), Color.ACCENT.value(), false);
            }
            if (!entry.ingredient().isEmpty()) {
                g.pose().pushPose();
                g.pose().translate(left, y + 20, 0);
                g.pose().scale(.65f, .65f, 1);
                g.renderItem(entry.ingredient(), 0, 0);
                g.pose().popPose();
                left += 13;
                space -= 13;
            }
            if (!detail.isBlank()) {
                g.drawString(font, PlanWorkspaceChrome.fitText(font, detail, space), left,
                        y + 21, Color.MUTED.value(), false);
            }
            PlanControlIcon.CHEVRON_RIGHT.paint(g, right - 8, y + 18, 8, (hover ? Color.ACCENT : Color.MUTED).value());
        }

        private void slot(GuiGraphics g, ItemStack stack, int x, int y, boolean result) {
            if (result) PlanSurface.button(g, x, y, 23, 23, Color.SELECTED.value(), Color.ACTIVE_BORDER.value());
            g.renderItem(stack, x + 4, y + 4);
        }

        private void drawSlot(GuiGraphics g, ItemStack stack, int x, int y, int rim) {
            if (rim != 0) PlanSurface.button(g, x, y, 20, 20, Color.SELECTED.value(), rim);
            g.renderItem(stack, x + 2, y + 2);
        }
    }

    public record Layout(int x, int y, int width, int height, int columns, int rows,
                         int rowHeight, int gap, int bodyTop, int footer) {
        public Layout(int x, int y, int width, int height, int columns, int rows) {
            this(x, y, width, height, columns, rows, ROW_HEIGHT, GAP, HEADER + TOOLBAR + 6, FOOTER);
        }

        public static Layout moon(int sw, int sh, int count) {
            int w = Math.min(500, sw - 20);
            int cols = w >= 394 && count > 1 ? 2 : 1;
            int top = count > 0 ? 72 : 42;
            int fixed = top + 10 + 35;
            int maxRows = Math.max(1, Math.min(5, (sh - fixed - 10 + 5) / 42));
            int rows = Math.max(1, Math.min(maxRows, (count + cols - 1) / cols));
            int h = fixed + rows * 42 - 5;
            return new Layout((sw - w) / 2, (sh - h) / 2, w, h, cols, rows, 37, 5, top, 35);
        }

        public static Layout fit(int screenWidth, int screenHeight, int count) {
            int width = Math.min(480, screenWidth - 24);
            int columns = width >= 394 && count > 1 ? 2 : 1;
            int fixedHeight = HEADER + FOOTER + (count > 0 ? TOOLBAR : 0) + 14;
            int maxRows = Math.max(1, Math.min(8, (screenHeight - 20 - fixedHeight + GAP) / (ROW_HEIGHT + GAP)));
            int rows = Math.max(1, Math.min(maxRows, (count + columns - 1) / columns));
            int height = fixedHeight + rows * (ROW_HEIGHT + GAP) - GAP;
            return new Layout((screenWidth - width) / 2, (screenHeight - height) / 2, width, height, columns, rows);
        }

        public int capacity() { return columns * rows; }
        public int optionWidth() { return (width - 2 * INSET - (columns - 1) * gap) / columns; }
        public int optionX(int index) { return x + INSET + index % columns * (optionWidth() + gap); }
        public int optionY(int index) { return y + bodyTop + index / columns * (rowHeight + gap); }
        public int footerY() { return y + height - footer; }
    }
}
