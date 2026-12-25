package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** 整树缩略导航：真实节点、连线、当前视野和点击定位均来自同一布局。 */
public final class PlanTreeMiniMap {
    private static final int BUTTON = 15;
    private static final int MIN_WINDOW = 4;
    @Nullable private Projection view;
    private boolean folded;
    @Nullable private Grab grab;

    /** 鼠标映射与缩略图投影共用 GUI 坐标系。 */
    record Projection(Rect panel, Rect canvas, Rect toggle, Rect window, double scale,
                      double originX, double originY, int treeWidth, int treeHeight,
                      double cameraX, double cameraY, double spanX, double spanY) {
        int sx(double x) { return (int) Math.round(originX + x * scale); }
        int sy(double y) { return (int) Math.round(originY + y * scale); }
        double treeX(double x) { return (x - originX) / scale; }
        double treeY(double y) { return (y - originY) / scale; }
        void center(double x, double y, BiConsumer<Double, Double> move) {
            move.accept(Math.max(0, Math.min(treeWidth, x)), Math.max(0, Math.min(treeHeight, y)));
        }
    }

    private static final class Grab {
        final double startX, startY, offsetX, offsetY;
        final BiConsumer<Double, Double> move;
        final boolean inside;
        boolean moved;

        Grab(Projection view, double x, double y, BiConsumer<Double, Double> move) {
            startX = x;
            startY = y;
            inside = view.window.contains(x, y);
            // 视口远离树时，指示框可能固定在边缘。
            offsetX = inside ? Math.max(0, Math.min(view.treeWidth, view.cameraX)) - view.treeX(x) : 0;
            offsetY = inside ? Math.max(0, Math.min(view.treeHeight, view.cameraY)) - view.treeY(y) : 0;
            this.move = move;
        }
    }

    private PlanTreeLayout cachedLayout;
    private long cachedRevision = -1;
    private Rect cachedCanvas;
    private List<Rect> connectors = List.of(), readyNodes = List.of(),
            stepNodes = List.of(), warningNodes = List.of(), missingNodes = List.of();

    @Nullable Projection project(Rect viewport, int treeWidth, int treeHeight,
                                 double panX, double panY, double zoom) {
        if (viewport.width() < 100 || viewport.height() < 64 || treeWidth <= 0 || treeHeight <= 0 || zoom <= 0) {
            cancel();
            return null;
        }
        // 预留一个像素的舍入误差，松开鼠标前保留拖动目标。
        if (grab == null && panX >= viewport.x() - 1 && panY >= viewport.y() - 1
                && panX + treeWidth * zoom <= viewport.right() + 1
                && panY + treeHeight * zoom <= viewport.bottom() + 1) {
            view = null;
            return null;
        }
        int width = Math.min(PlanUiConfig.minimapWidth(), Math.max(52, viewport.width() / 3));
        int height = Math.min(PlanUiConfig.minimapHeight(), Math.max(32, viewport.height() / 3));
        boolean compact = width < 100 || height < 54;
        int gap = compact ? 3 : 6;
        Rect panel = new Rect(viewport.right() - width - gap, viewport.bottom() - height - gap, width, height);
        Rect toggle = new Rect(panel.right() - BUTTON, compact ? panel.bottom() - BUTTON : panel.y(), BUTTON, BUTTON);
        Rect canvas = compact
                ? new Rect(panel.x() + 2, panel.y() + 2, width - BUTTON - 4, height - 4)
                : new Rect(panel.x() + 2, panel.y() + BUTTON, width - 4, height - BUTTON - 2);
        double scale = Math.min((canvas.width() - 4.0) / treeWidth, (canvas.height() - 4.0) / treeHeight);
        double originX = canvas.x() + (canvas.width() - treeWidth * scale) / 2;
        double originY = canvas.y() + (canvas.height() - treeHeight * scale) / 2;
        double startX = (viewport.x() - panX) / zoom, startY = (viewport.y() - panY) / zoom;
        double spanX = viewport.width() / zoom, spanY = viewport.height() / zoom;
        // 视口移出树后，在最近的边缘保留可拖动的指示框。
        int left = windowStart(originX, treeWidth * scale, startX * scale);
        int top = windowStart(originY, treeHeight * scale, startY * scale);
        int right = windowEnd(originX, treeWidth * scale, (startX + spanX) * scale, left);
        int bottom = windowEnd(originY, treeHeight * scale, (startY + spanY) * scale, top);
        view = new Projection(panel, canvas, toggle, new Rect(left, top, right - left, bottom - top),
                scale, originX, originY, treeWidth, treeHeight,
                startX + spanX / 2, startY + spanY / 2, spanX, spanY);
        return view;
    }

    private static int windowStart(double origin, double length, double offset) {
        if (length < MIN_WINDOW) return (int) Math.round(origin + (length - MIN_WINDOW) / 2);
        return (int) Math.round(origin + Math.max(0, Math.min(offset, length - MIN_WINDOW)));
    }

    private static int windowEnd(double origin, double length, double offset, int start) {
        return Math.max(start + MIN_WINDOW, (int) Math.round(origin + Math.max(0, Math.min(length, offset))));
    }

    public void render(GuiGraphics g, Font font, PlanTreeLayout layout, Rect viewport,
                       double panX, double panY, double zoom, PlanTreeNode selected) {
        render(g, font, layout, viewport, panX, panY, zoom, selected, null);
    }

    public void render(GuiGraphics g, Font font, PlanTreeLayout layout, Rect viewport,
                       double panX, double panY, double zoom, PlanTreeNode selected,
                       @Nullable Set<PlanTreeNode> externalMissingChain) {
        if (project(viewport, layout.totalWidth(), layout.totalHeight(), panX, panY, zoom) == null) return;
        // 主树的原生物品绘制会抬高 Z；导航需要完整盖住下面的物品和文字。
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, 300);
        try {
            if (!folded) renderContents(g, font, layout, selected, externalMissingChain);
            Rect button = view.toggle;
            PlanWorkspaceChrome.panel(g, button, Color.BUTTON, Color.BORDER);
            int x = button.x() + BUTTON / 2, y = button.y() + BUTTON / 2;
            g.fill(x - 3, y, x + 4, y + 1, Color.TEXT.value());
            if (folded) g.fill(x, y - 3, x + 1, y + 4, Color.TEXT.value());
        } finally { g.flush(); g.pose().popPose(); }
    }

    private void renderContents(GuiGraphics g, Font font, PlanTreeLayout layout, PlanTreeNode selected,
                                @Nullable Set<PlanTreeNode> externalMissingChain) {
        Rect bounds = view.panel, canvas = view.canvas;
        PlanWorkspaceChrome.panel(g, bounds, Color.PANEL, Color.BORDER);
        if (view.toggle.y() == bounds.y()) {
            String label = Component.translatable("rsi.plan.workspace.minimap").getString();
            g.drawString(font, PlanWorkspaceChrome.fitText(font, label, bounds.width() - BUTTON - 8),
                    bounds.x() + 5, bounds.y() + 4, Color.MUTED.value(), false);
        }
        if (cachedLayout != layout || cachedRevision != layout.revision()
                || !canvas.equals(cachedCanvas)) {
            cacheProjection(layout, externalMissingChain);
            cachedLayout = layout;
            cachedRevision = layout.revision();
            cachedCanvas = canvas;
        }
        g.enableScissor(canvas.x(), canvas.y(), canvas.right(), canvas.bottom());
        try {
            g.drawManaged(() -> {
                for (Rect rect : connectors) fill(g, rect, Color.CONNECTOR_PENDING);
                for (Rect rect : readyNodes) fill(g, rect, Color.READY);
                for (Rect rect : stepNodes) fill(g, rect, Color.ACCENT);
                for (Rect rect : warningNodes) fill(g, rect, Color.WARNING);
                for (Rect rect : missingNodes) fill(g, rect, Color.ERROR);
                PlanTreeLayout.Box selectedBox = selected == null ? null : layout.boxFor(selected);
                if (selectedBox != null) fill(g, projectedNode(selectedBox), Color.TEXT);
            });
            Rect window = view.window;
            g.renderOutline(window.x(), window.y(), window.width(), window.height(), Color.REFERENCE.value());
        } finally { g.disableScissor(); }
    }

    /** 只在布局/尺寸或节点缺料状态变化时投影；直接复用外部已算好的缺料链，消除二次全树扫描。 */
    private void cacheProjection(PlanTreeLayout layout, @Nullable Set<PlanTreeNode> externalMissingChain) {
        BitSet[] edgePixels = pixels();
        BitSet[] readyPixels = pixels();
        BitSet[] stepPixels = pixels();
        BitSet[] warningPixels = pixels();
        BitSet[] missingPixels = pixels();
        Set<PlanTreeNode> missingChain = externalMissingChain != null ? externalMissingChain
                : layout.boxes().isEmpty() ? Set.of()
                : PlanMaterialTableModel.collectMissingChain(layout.boxes().get(0).node());
        for (PlanTreeLayout.Box box : layout.boxes()) {
            for (PlanTreeNode child : box.node().children) {
                PlanTreeLayout.Box target = layout.boxFor(child);
                if (target == null) continue;
                int x1 = view.sx(box.connectorX()), x2 = view.sx(target.connectorX());
                int y1 = view.sy(box.bottom()), y2 = view.sy(target.y()), middle = (y1 + y2) / 2;
                BitSet[] stroke = missingChain.contains(child) ? missingPixels : edgePixels;
                paint(stroke, new Rect(x1, y1, 1, middle + 1 - y1));
                paint(stroke, new Rect(Math.min(x1, x2), middle, Math.abs(x2 - x1) + 1, 1));
                paint(stroke, new Rect(x2, middle, 1, y2 - middle));
            }
            PlanTreeNode node = box.node();
            Rect proj = projectedNode(box);
            if (missingChain.contains(node) || node.cycle) {
                paint(missingPixels, proj);
            } else if (!node.warnings.isEmpty() || node.limited) {
                paint(warningPixels, proj);
            } else if (node.step != null) {
                paint(stepPixels, proj);
            } else {
                paint(readyPixels, proj);
            }
        }
        // 即使只有一个子节点缺料，共享横线也只绘制一次。
        for (int y = 0; y < edgePixels.length; y++) edgePixels[y].andNot(missingPixels[y]);
        connectors = merge(edgePixels);
        readyNodes = merge(readyPixels);
        stepNodes = merge(stepPixels);
        warningNodes = merge(warningPixels);
        missingNodes = merge(missingPixels);
    }

    /** 库存变化可能只影响折叠的后代节点，可见节点的位置仍然不变。 */
    void invalidateStatus() { cachedRevision = -1; }

    private Rect projectedNode(PlanTreeLayout.Box box) {
        int x = view.sx(box.x()), y = view.sy(box.y());
        return new Rect(x, y, Math.max(2, view.sx(box.x() + box.w()) - x), Math.max(2, view.sy(box.bottom()) - y));
    }

    private BitSet[] pixels() {
        Rect bounds = view.canvas;
        BitSet[] rows = new BitSet[bounds.height()];
        for (int y = 0; y < rows.length; y++) rows[y] = new BitSet(bounds.width());
        return rows;
    }

    private void paint(BitSet[] pixels, Rect rect) {
        Rect bounds = view.canvas;
        int left = Math.max(0, rect.x() - bounds.x()), right = Math.min(bounds.width(), rect.right() - bounds.x());
        if (right <= left) return;
        for (int y = Math.max(0, rect.y() - bounds.y()); y < Math.min(pixels.length, rect.bottom() - bounds.y()); y++) {
            pixels[y].set(left, right);
        }
    }

    private List<Rect> merge(BitSet[] pixels) {
        Rect bounds = view.canvas;
        List<Rect> result = new ArrayList<>();
        Map<Long, Integer> previous = Map.of();
        for (int y = 0; y < pixels.length; y++) {
            Map<Long, Integer> current = new HashMap<>();
            for (int x = pixels[y].nextSetBit(0); x >= 0; ) {
                int right = pixels[y].nextClearBit(x);
                long span = ((long) x << 32) | right;
                Integer index = previous.get(span);
                if (index == null) {
                    index = result.size();
                    result.add(new Rect(bounds.x() + x, bounds.y() + y, right - x, 1));
                } else {
                    Rect old = result.get(index);
                    result.set(index, new Rect(old.x(), old.y(), old.width(), old.height() + 1));
                }
                current.put(span, index);
                x = pixels[y].nextSetBit(right);
            }
            previous = current;
        }
        return List.copyOf(result);
    }

    private static void fill(GuiGraphics g, Rect rect, Color color) {
        g.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), color.value());
    }

    public boolean contains(double x, double y) {
        return view != null && (folded ? view.toggle : view.panel).contains(x, y);
    }

    @Nullable Component hint(double x, double y) {
        if (grab != null || !contains(x, y)) return null;
        if (view.toggle.contains(x, y)) return Component.translatable(
                folded ? "rsi.plan.workspace.minimap_expand" : "rsi.plan.workspace.minimap_collapse");
        return Component.translatable("rsi.plan.workspace.minimap_move");
    }

    public boolean click(double x, double y, int button, BiConsumer<Double, Double> center) {
        if (!contains(x, y)) return false;
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return true;
        if (view.toggle.contains(x, y)) {
            folded = !folded;
            grab = null;
        } else if (!folded && view.canvas.contains(x, y)) {
            grab = new Grab(view, x, y, center);
            if (!grab.inside) view.center(view.treeX(x), view.treeY(y), center);
        }
        return true;
    }

    public boolean drag(double x, double y, BiConsumer<Double, Double> center) {
        if (grab == null || view == null) return false;
        double dx = x - grab.startX, dy = y - grab.startY;
        if (!grab.moved && dx * dx + dy * dy < 4) return true;
        grab.moved = true;
        view.center(view.treeX(x) + grab.offsetX, view.treeY(y) + grab.offsetY, center);
        return true;
    }

    public void release() {
        Grab current = grab;
        grab = null;
        if (current != null && view != null && current.inside && !current.moved) {
            view.center(view.treeX(current.startX), view.treeY(current.startY), current.move);
        }
    }

    void cancel() {
        grab = null;
        view = null;
    }

    boolean keyPressed(int key, double mouseX, double mouseY, BiConsumer<Double, Double> center) {
        if (folded || grab != null || view == null || !view.canvas.contains(mouseX, mouseY)) return false;
        int dx = 0, dy = 0;
        switch (key) {
            case GLFW.GLFW_KEY_LEFT -> dx = -1;
            case GLFW.GLFW_KEY_RIGHT -> dx = 1;
            case GLFW.GLFW_KEY_UP -> dy = -1;
            case GLFW.GLFW_KEY_DOWN -> dy = 1;
            default -> { return false; }
        }
        view.center(view.cameraX + dx * view.spanX / 5, view.cameraY + dy * view.spanY / 5, center);
        return true;
    }
}
