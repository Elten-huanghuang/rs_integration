package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/** 树搜索的候选浮层；只在树或查询变化时筛选，折叠节点也参与搜索。 */
public final class PlanTreeSearchPanel {
    // 搜索结果高于缩略图（300），提示框和消息还需高于结果中的物品（额外 +150）。
    static final int DEPTH = 400;
    private record Entry(PlanTreeNode node, ItemStack stack, String name, MaterialSearchMatcher.SearchText search,
                         String parent, int position) {}
    private record Pending(PlanTreeNode node, String parent) {}
    private final Font font;
    private final PlanWorkspaceChrome chrome;
    private final Consumer<PlanTreeNode> locate;
    private final Function<PlanStep, String> workstation;
    private PlanTreeNode root;
    private final List<Entry> entries = new ArrayList<>();
    private List<Entry> matches = List.of();
    private String query = "";
    private boolean open;
    private int selected, firstRow;
    private final UiScroll scrollbar = new UiScroll();
    private int lastMouseX = Integer.MIN_VALUE, lastMouseY;
    private Layout layout;

    PlanTreeSearchPanel(Font font, Consumer<PlanTreeNode> locate) {
        this(font, locate, step -> "");
    }

    PlanTreeSearchPanel(Font font, Consumer<PlanTreeNode> locate, Function<PlanStep, String> workstation) {
        this.font = font;
        this.chrome = new PlanWorkspaceChrome(font);
        this.locate = locate;
        this.workstation = workstation;
    }

    void update(PlanTreeNode root) {
        this.root = root;
        entries.clear();
        filter();
        close(); // 新计划不能继续点击上一棵树的旧命中区。
    }

    // 未搜索时无需解析工作站名称。
    private void indexTree() {
        if (root == null || !entries.isEmpty()) return;
        Map<ResourceLocation, String> stations = new HashMap<>();
        Deque<Pending> pending = new ArrayDeque<>();
        pending.push(new Pending(root, ""));
        while (!pending.isEmpty()) {
            Pending current = pending.pop();
            PlanTreeNode node = current.node();
            ItemStack stack = PlanRecipeLookup.displayedStack(node);
            String name = stack.getHoverName().getString();
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            if (FluidTokenItem.isToken(stack)) {
                var fluid = FluidTokenItem.resource(stack);
                if (fluid != null) id += " " + fluid.id();
            }
            String terms = name;
            if (node.step != null && node.step.recipeId() != null) {
                terms += " " + stations.computeIfAbsent(node.step.recipeId(), idKey -> workstation.apply(node.step));
                id += " " + node.step.recipeId();
            }
            entries.add(new Entry(node, stack, name, MaterialSearchMatcher.prepare(terms, id),
                    current.parent(), entries.size() + 1));
            for (int i = node.children.size() - 1; i >= 0; i--) pending.push(new Pending(node.children.get(i), name));
        }
    }

    void search(String value) {
        String next = value.trim();
        if (!query.equals(next)) { query = next; filter(); }
        show();
    }

    private void filter() {
        String normalized = MaterialSearchMatcher.normalizeQuery(query);
        if (!normalized.isEmpty()) indexTree();
        matches = normalized.isEmpty() ? List.of() : entries.stream()
                .filter(entry -> entry.search().matches(normalized)).toList();
        scrollbar.reset();
        selected = 0;
        firstRow = 0;
        layout = null;
        lastMouseX = Integer.MIN_VALUE;
    }

    void show() { open = !query.isEmpty(); }
    void close() { scrollbar.endDrag(); open = false; layout = null; lastMouseX = Integer.MIN_VALUE; }
    boolean isOpen() { return open; }
    boolean contains(double x, double y) { return open && layout != null && layout.bounds().contains(x, y); }

    /** GUI 缩放变化后，绘制和输入仍共用逻辑坐标。 */
    record Layout(Rect bounds, int header, int rowHeight, int rows, int footer) {
        Rect row(int index) {
            return new Rect(bounds.x() + 4, bounds.y() + header + index * rowHeight + 1,
                    bounds.width() - 8, rowHeight - 2);
        }

        int rowAt(double x, double y) {
            if (!bounds.contains(x, y)) return -1;
            double offset = y - bounds.y() - header;
            if (offset < 0 || offset >= rows * rowHeight) return -1;
            int index = (int) offset / rowHeight;
            return row(index).contains(x, y) ? index : -1;
        }
    }

    static Layout layout(Rect anchor, Rect container, int count) {
        int inset = container.width() < 220 || container.height() < 140 ? 2 : 4;
        int width = Math.min(Math.max(260, anchor.width()), container.width() - 2 * inset);
        int x = Math.max(container.x() + inset, Math.min(anchor.x(), container.right() - width - inset));
        int y = Math.max(container.y() + inset, anchor.bottom() + 2);
        if (container.bottom() - inset - y < 56) y = container.y() + inset;
        int room = container.bottom() - inset - y;
        boolean compact = room < 160 || width < 200;
        int head = room < 42 ? 0 : compact ? 15 : 20;
        int foot = room < 115 ? 0 : compact ? 14 : 17;
        int pitch = Math.min(room - head - foot, compact ? 26 : 32);
        int capacity = Math.min(7, (room - head - foot) / pitch);
        int rows = Math.max(1, Math.min(count, capacity));
        return new Layout(new Rect(x, y, width, head + rows * pitch + foot), head, pitch, rows, foot);
    }

    void render(GuiGraphics g, Rect anchor, Rect container, int mouseX, int mouseY) {
        if (!open || anchor == null || container.width() < 60 || container.height() < 30) {
            scrollbar.endDrag();
            layout = null;
            return;
        }
        Layout next = layout(anchor, container, matches.size());
        if (!next.equals(layout)) scrollbar.endDrag();
        layout = next;
        revealSelection();
        Rect bounds = layout.bounds();
        int x = bounds.x(), y = bounds.y(), width = bounds.width();
        // 鼠标静止时不能覆盖方向键选择或新搜索结果。
        if (!scrollbar.isDragging() && lastMouseX != Integer.MIN_VALUE && (lastMouseX != mouseX || lastMouseY != mouseY)) {
            selectAt(mouseX, mouseY);
        }
        lastMouseX = mouseX;
        lastMouseY = mouseY;
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, DEPTH);
        try {
            PlanUiDraw.dropShadow(g, x, y, width, bounds.height(), 2);
            PlanWorkspaceChrome.panel(g, bounds, Color.PANEL, Color.ACTIVE_BORDER);
            if (layout.header() > 0) {
                String title = width < 205 ? text("search_compact", matches.isEmpty() ? 0 : selected + 1, matches.size())
                        : text("search_results", matches.size());
                chrome.label(g, title, x + 7, PlanUiDraw.textCenterY(font, y, layout.header()), width - 14, Color.ACCENT);
                g.fill(x + 4, y + layout.header() - 1, bounds.right() - 4, y + layout.header(), Color.BORDER.value());
            }
            if (matches.isEmpty()) {
                chrome.label(g, text(width < 205 ? "search_no_match" : "search_empty"), x + 7,
                        PlanUiDraw.textCenterY(font, y + layout.header(), layout.rowHeight()), width - 14, Color.MUTED);
            } else {
                for (int row = 0; row < layout.rows(); row++) {
                    renderEntry(g, layout.row(row), matches.get(firstRow + row), firstRow + row == selected);
                }
            }
            if (matches.size() > layout.rows()) {
                int track = layout.rows() * layout.rowHeight();
                int thumb = Math.max(8, track * layout.rows() / matches.size());
                int top = y + layout.header() + (track - thumb) * firstRow / (matches.size() - layout.rows());
                if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
                    UiDraw.scrollRail(g, bounds.right() - 4, y + layout.header(), 2, track, top, thumb,
                            Color.BORDER.value(), Color.ACCENT.value());
                } else g.fill(bounds.right() - 4, top, bounds.right() - 2, top + thumb, Color.ACCENT.value());
            }
            if (layout.footer() > 0) {
                int footY = bounds.bottom() - layout.footer();
                g.fill(x + 4, footY, bounds.right() - 4, footY + 1, Color.BORDER.value());
                chrome.label(g, text("search_keys"), x + 7,
                        PlanUiDraw.textCenterY(font, footY, layout.footer()), width - 14, Color.MUTED);
            }
        } finally { g.flush(); g.pose().popPose(); }
    }

    private void renderEntry(GuiGraphics g, Rect row, Entry entry, boolean active) {
        PlanTreeNode node = entry.node();
        boolean blocked = node.prerequisiteBlocked || node.missingCount > 0;
        PlanUiDraw.card(g, row.x(), row.y(), row.width(), row.height(),
                (active ? Color.SELECTED : Color.SURFACE).value(),
                (active ? Color.ACTIVE_BORDER : Color.BORDER).value(),
                blocked ? Color.ERROR.value() : active ? Color.ACCENT.value() : 0);
        int slotY = row.y() + (row.height() - 20) / 2;
        PlanUiDraw.slot(g, row.x() + 4, slotY, 20, 20);
        FluidTokenRenderer.render(g, entry.stack(), row.x() + 6, slotY + 2);

        int left = row.x() + 27, right = row.right() - 5;
        int top = row.y() + (row.height() - 19) / 2;
        String amount = FluidTokenRenderer.compactQuantity(entry.stack(), node.amount);
        if (!node.referenceOnly && node.amount != node.displayAmount()) {
            String batch = amount + " → " + FluidTokenRenderer.compactQuantity(entry.stack(), node.displayAmount());
            if (font.width(batch) <= row.width() / 3) amount = batch;
        }
        int amountWidth = Math.min(row.width() / 3, font.width(amount));
        chrome.label(g, entry.name(), left, top, right - left - amountWidth - 3, Color.TEXT);
        chrome.label(g, amount, right - amountWidth, top, amountWidth, blocked ? Color.ERROR : Color.MUTED);
        String context = entry.parent().isEmpty() ? text("search_root") : row.width() < 205
                ? "#" + entry.position() + " · " + entry.parent()
                : text("search_parent", entry.position(), entry.parent());
        if (node.referenceOnly) context = text("role_ref") + " · " + context;
        chrome.label(g, context, left, top + 10, right - left, node.referenceOnly ? Color.REFERENCE : Color.MUTED);
    }

    private boolean selectAt(double x, double y) {
        int row = layout.rowAt(x, y);
        if (row < 0 || matches.isEmpty()) return false;
        selected = firstRow + row;
        return true;
    }

    boolean click(double x, double y, int button) {
        if (!contains(x, y)) return false;
        if (button == 0 && matches.size() > layout.rows()) {
            int height = layout.rows() * layout.rowHeight();
            scrollbar.setExtent(matches.size(), layout.rows());
            scrollbar.setOffset(firstRow);
            if (scrollbar.beginDrag(new UiRect(layout.bounds().right() - 7,
                    layout.bounds().y() + layout.header(), 7, height),
                    Math.max(8, height * layout.rows() / matches.size()), x, y)) {
                syncScrollbar();
                return true;
            }
        }
        if (button == 0 && selectAt(x, y)) choose();
        return true;
    }

    boolean dragScrollbar(double y, int button) {
        if (button != 0 || !scrollbar.drag(y)) return false;
        syncScrollbar();
        return true;
    }

    private void syncScrollbar() {
        firstRow = scrollbar.offset();
        selected = Math.max(firstRow, Math.min(selected, firstRow + layout.rows() - 1));
    }

    void releaseScrollbar() { scrollbar.endDrag(); }

    boolean scroll(double x, double y, double delta) {
        if (!contains(x, y)) return false;
        if (delta == 0 || matches.isEmpty()) return true;
        int rows = layout.rows();
        firstRow = Math.max(0, Math.min(firstRow - (int) Math.signum(delta), matches.size() - rows));
        if (!selectAt(x, y)) selected = Math.max(firstRow, Math.min(selected, firstRow + rows - 1));
        return true;
    }

    private void revealSelection() {
        int rows = layout == null ? 1 : layout.rows();
        firstRow = Math.min(firstRow, Math.max(0, matches.size() - rows));
        if (selected < firstRow) firstRow = selected;
        if (selected >= firstRow + rows) firstRow = selected - rows + 1;
    }

    boolean keyPressed(int key) {
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            if (!open && matches.size() != 1) show(); else choose();
            return true;
        }
        int page = layout == null ? 1 : layout.rows();
        int delta = switch (key) {
            case GLFW.GLFW_KEY_UP -> -1;
            case GLFW.GLFW_KEY_DOWN -> 1;
            case GLFW.GLFW_KEY_PAGE_UP -> -page;
            case GLFW.GLFW_KEY_PAGE_DOWN -> page;
            default -> 0;
        };
        if (delta == 0) return false;
        boolean wasOpen = open;
        show();
        if (!matches.isEmpty()) {
            if (wasOpen) selected = Math.max(0, Math.min(selected + delta, matches.size() - 1));
            revealSelection();
        }
        return true;
    }

    private void choose() {
        if (matches.isEmpty()) return;
        PlanTreeNode node = matches.get(selected).node();
        close();
        locate.accept(node);
    }

    private static String text(String key, Object... args) {
        return Component.translatable("rsi.plan.workspace." + key, args).getString();
    }
}
