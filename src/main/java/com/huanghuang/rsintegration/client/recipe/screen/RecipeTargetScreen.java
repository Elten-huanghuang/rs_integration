package com.huanghuang.rsintegration.client.recipe.screen;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.Variant;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.armortrim.ArmorTrim;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 选定动态配方的成品后，才将原始候选交给合成计划。 */
public final class RecipeTargetScreen extends Screen {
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
    private List<Entry> entries;
    private List<Entry> filtered;
    private Layout layout;
    private FlatButton previous;
    private FlatButton next;
    private PlanFlatEditBox search;
    private String query = "";
    private int first;
    private Component count = Component.empty();

    public RecipeTargetScreen(@Nullable Screen parent, List<Variant> options, Consumer<Variant> submit) {        super(Component.translatable("rsi.recipe.target.title"));
        this.parent = parent;
        this.options = List.copyOf(options);
        this.submit = submit;
    }

    @Override
    protected void init() {
        if (entries == null) entries = options.stream().map(this::entry).toList();
        layout = Layout.fit(width, height, entries.size());
        buttons.clear();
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

    private Entry entry(Variant variant) {
        ItemStack output = variant.output();
        ItemStack base = variant.base();
        Component detail = Component.empty();
        var trim = minecraft.level == null ? null : ArmorTrim.getTrim(minecraft.level.registryAccess(), output).orElse(null);
        if (trim != null) {
            detail = Component.translatable("rsi.recipe.target.trim_detail",
                    trim.material().value().description(), trim.pattern().value().description());
        } else {
            var tooltip = getTooltipFromItem(minecraft, output);
            if (tooltip.size() > 1) detail = tooltip.get(1);
        }
        return new Entry(variant, output.getHoverName(), detail.getString(),
                BuiltInRegistries.ITEM.getKey(output.getItem()).toString(),
                base.isEmpty() ? "" : base.getHoverName().getString());
    }

    private void filter() {
        filtered = query.isBlank() ? entries : entries.stream().filter(entry -> entry.matches(query)).toList();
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
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (delta != 0 && pageCount() > 1) {
            page(delta > 0 ? -1 : 1);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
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
        super.render(g, mouseX, mouseY, partialTick);
        for (OptionButton button : buttons) {
            if (button.isMouseOver(mouseX, mouseY)) {
                g.renderTooltip(font, button.hoveredStack(mouseX), mouseX, mouseY);
                break;
            }
        }
    }

    private final class OptionButton extends Button {
        private final Variant variant;
        private final String name;
        private final String detail;

        private OptionButton(int x, int y, int width, Entry entry) {
            super(x, y, width, ROW_HEIGHT, entry.detail().isBlank() ? entry.name()
                    : Component.translatable("rsi.recipe.target.detail", entry.name(), entry.detail()),
                    ignored -> {
                        onClose();
                        submit.accept(entry.variant());
                    }, DEFAULT_NARRATION);
            variant = entry.variant();
            name = entry.name().getString();
            detail = entry.detail();
        }

        private ItemStack hoveredStack(int mouseX) {
            return !variant.base().isEmpty() && mouseX < getX() + 26 ? variant.base() : variant.output();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY();
            boolean hover = isHoveredOrFocused();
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

        private void drawSlot(GuiGraphics g, ItemStack stack, int x, int y, int rim) {
            PlanUiDraw.slot(g, x, y, 20, 20, rim);
            g.renderItem(stack, x + 2, y + 2);
        }
    }

    private record Entry(Variant variant, Component name, String detail, String itemId, String baseName) {
        public boolean matches(String query) {            return ControlCenterChrome.matchesPinyinQuery(query, name.getString(), detail, itemId, baseName);
        }
    }

    public record Layout(int x, int y, int width, int height, int columns, int rows) {        public static Layout fit(int screenWidth, int screenHeight, int count) {            int width = Math.min(480, screenWidth - 24);
            int columns = width >= 394 && count > 1 ? 2 : 1;
            int fixedHeight = HEADER + FOOTER + (count > 0 ? TOOLBAR : 0) + 14;
            int maxRows = Math.max(1, Math.min(8, (screenHeight - 20 - fixedHeight + GAP) / (ROW_HEIGHT + GAP)));
            int rows = Math.max(1, Math.min(maxRows, (count + columns - 1) / columns));
            int height = fixedHeight + rows * (ROW_HEIGHT + GAP) - GAP;
            return new Layout((screenWidth - width) / 2, (screenHeight - height) / 2, width, height, columns, rows);
        }

        public int capacity() { return columns * rows; }        public int optionWidth() { return (width - 2 * INSET - (columns - 1) * GAP) / columns; }        public int optionX(int index) { return x + INSET + index % columns * (optionWidth() + GAP); }        public int optionY(int index) { return y + HEADER + TOOLBAR + 6 + index / columns * (ROW_HEIGHT + GAP); }        public int footerY() { return y + height - FOOTER; }    }
}
