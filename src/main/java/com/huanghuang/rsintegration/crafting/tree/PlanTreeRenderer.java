package com.huanghuang.rsintegration.crafting.tree;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * 以树的逻辑坐标绘制节点和连线。采用 Pass 分层合批与三级 LOD，高密度大树下维持极少 DrawCall。
 */
public final class PlanTreeRenderer {

    public static final double ICON_LOD_THRESHOLD = 0.65;
    /** 宏观 LOD 阈值：极低缩放或视口可见节点过高时切为纯语义色块单批渲染。 */
    public static final double MACRO_LOD_THRESHOLD = 0.28;
    public static final int MACRO_LOD_VISIBLE_LIMIT = 400;

    public enum Shortcut {
        NONE(""), FAVORITE(""), ROUTE("rsi.plan.workspace.tree_route_tag"), LOCATE("rsi.plan.workspace.locate_short"),
        MACHINE("rsi.plan.workspace.machines"), MATERIAL("rsi.plan.details.material_choices");

        private final String label;
        Shortcut(String label) { this.label = label; }
    }

    private record NodeButton(Shortcut action, String text, int x, int y, int width) {
        private static final int HEIGHT = 14;
        boolean contains(int px, int py) {
            return new UiRect(x, y, width, HEIGHT).contains(px, py);
        }
    }

    /** 圆角线条与原版填充共用缓冲区。弯头、连接点和折叠按钮复用四个象限的数据，缩放后仍只淡化最外侧一个物理像素。 */
    private static final class Stroke {
        private static final int TURN = 5;
        private static final int QUARTER = 6;
        private static final float[] COS = new float[QUARTER * 4 + 1];
        private static final float[] SIN = new float[QUARTER * 4 + 1];
        static {
            for (int i = 0; i < COS.length; i++) {
                double a = Math.PI * i / (QUARTER * 2);
                COS[i] = (float) Math.cos(a);
                SIN[i] = (float) Math.sin(a);
            }
        }

        private final float pixel;
        private final float width;

        Stroke(float scale, int configuredWidth) {
            pixel = 1.0f / Math.max(.25f, scale);
            width = Math.max(pixel, configuredWidth * .57f);
        }

        void branch(GuiGraphics g, PlanTreeLayout.StyledConnector sc, boolean stem, boolean trim, int color) {
            var edge = sc.geometry();
            int x = edge.x1(), y = edge.y1();
            var children = sc.parent().children;
            if (!stem && trim && (sc.child() == children.get(0) || sc.child() == children.get(children.size() - 1))) {
                boolean left = x < sc.parentConnectorX();
                // 两端的弯头由子分支绘制，横线止于切点。
                curve(g, x + (left ? TURN : -TURN), y + TURN, left ? 2 : 3, 1, TURN, width, color);
                y += TURN;
            }
            float stop = trim ? (width - pixel) / 2 : 0;
            line(g, x, !stem && y == edge.y1() ? y + stop : y, x, edge.y2() - (stem ? stop : 0), width, color);
        }

        void line(GuiGraphics g, float x, float y, float x2, float y2, float size, int color) {
            float dx = x2 - x, dy = y2 - y;
            if (dx == 0 && dy == 0) return;
            float length = dx == 0 ? Math.abs(dy) : dy == 0 ? Math.abs(dx) : (float) Math.sqrt(dx * dx + dy * dy);
            float nx = -dy / length, ny = dx / length;
            float core = Math.max(0, (size - pixel) / 2), full = core + pixel;
            int clear = color & 0x00FFFFFF;
            var buf = g.bufferSource().getBuffer(RenderType.gui());
            var matrix = g.pose().last().pose();
            band(buf, matrix, x, y, x2, y2, nx, ny, nx, ny, -full, -core, clear, color);
            if (core > 0) band(buf, matrix, x, y, x2, y2, nx, ny, nx, ny, -core, core, color, color);
            band(buf, matrix, x, y, x2, y2, nx, ny, nx, ny, core, full, color, clear);
        }

        void disc(GuiGraphics g, int x, int y, float radius, float edge, int fill, int stroke) {
            var buf = g.bufferSource().getBuffer(RenderType.gui());
            var matrix = g.pose().last().pose();
            float aa = Math.min(pixel, radius * .65f);
            float inner = Math.max(0, radius - edge - aa / 2);
            // 小圆点用步进 3（8 边形），大折叠钮用步进 2（12 边形），减少 50%~67% 顶点数且边缘依然圆滑。
            int step = radius <= 2.5f ? 3 : 2;
            int total = 4 * QUARTER;
            for (int i = 0; i < total; i += step) {
                int next = Math.min(total, i + step);
                float nx = COS[i], ny = SIN[i], mx = COS[next], my = SIN[next];
                // 屏幕坐标下角度递增时左法线朝内，交换端点以保持顶点绕序一致。
                if (inner > 0) band(buf, matrix, x, y, x, y, mx, my, nx, ny, 0, inner, fill, fill);
                float mid = Math.min(radius - aa / 2, inner + aa);
                band(buf, matrix, x, y, x, y, mx, my, nx, ny, inner, mid, fill, stroke);
                if (mid < radius - aa / 2) band(buf, matrix, x, y, x, y, mx, my, nx, ny,
                        mid, radius - aa / 2, stroke, stroke);
                band(buf, matrix, x, y, x, y, mx, my, nx, ny, radius - aa / 2, radius + aa / 2,
                        stroke, stroke & 0x00FFFFFF);
            }
        }

        private void curve(GuiGraphics g, int x, int y, int start, int count, int radius, float size, int color) {
            var buf = g.bufferSource().getBuffer(RenderType.gui());
            var matrix = g.pose().last().pose();
            float core = Math.max(0, (size - pixel) / 2), full = core + pixel;
            int clear = color & 0x00FFFFFF;
            for (int i = start * QUARTER; i < (start + count) * QUARTER; i++) {
                float nx = COS[i], ny = SIN[i], mx = COS[i + 1], my = SIN[i + 1];
                band(buf, matrix, x, y, x, y, mx, my, nx, ny, radius - full, radius - core, clear, color);
                if (core > 0) band(buf, matrix, x, y, x, y, mx, my, nx, ny,
                        radius - core, radius + core, color, color);
                band(buf, matrix, x, y, x, y, mx, my, nx, ny, radius + core, radius + full, color, clear);
            }
        }

        private static void band(VertexConsumer buf, Matrix4f matrix, float x, float y, float tx, float ty,
                                 float nx, float ny, float mx, float my, float a, float b, int c0, int c1) {
            buf.vertex(matrix, x + a * nx, y + a * ny, 0).color(c0).endVertex();
            buf.vertex(matrix, x + b * nx, y + b * ny, 0).color(c1).endVertex();
            buf.vertex(matrix, tx + b * mx, ty + b * my, 0).color(c1).endVertex();
            buf.vertex(matrix, tx + a * mx, ty + a * my, 0).color(c0).endVertex();
        }
    }

    @Nullable private Stroke stroke;
    private final Font font;
    private boolean machineShortcut;
    private Set<IngredientKey> favorites = Set.of();
    @Nullable
    private PlanTreeNode inspectedNode;
    private double zoom = 1.0;
    private boolean onlyMissing;
    @Nullable
    private Set<PlanTreeNode> activePathNodes;
    @Nullable
    private Set<PlanTreeNode> missingChainNodes;
    @Nullable
    private Function<PlanStep, String> workstationNameResolver;
    private final List<PlanTreeLayout.Box> visibleBoxes = new ArrayList<>();
    private final List<DimVeilRect> pendingVeils = new ArrayList<>();

    private record DimVeilRect(int x, int y, int w, int h, boolean hasFold,
                               int foldCx, int foldTopY, int foldBottomY) {}

    public void setInspectedNode(@Nullable PlanTreeNode node) { inspectedNode = node; }
    public void setZoom(double zoom) { this.zoom = zoom; }
    public void setMachineShortcut(boolean enabled) { machineShortcut = enabled; }
    public void setFavorites(Set<IngredientKey> keys) { favorites = keys; }

    /** 与布局点击检测使用相同的逆变换坐标。 */
    public Shortcut shortcutAt(PlanTreeLayout layout, @Nullable PlanTreeNode node, int logicalX, int logicalY) {
        if (node == null || layout.isIconLod()) return Shortcut.NONE;
        PlanTreeLayout.Box box = layout.boxFor(node);
        if (box == null || !box.contains(logicalX, logicalY) || !PlanTreeLayout.showsLabel(node)) return Shortcut.NONE;
        NodeButton button = nodeButton(box, layout.hasAlternatives(node), cardQuantity(node));
        return button != null && button.contains(logicalX, logicalY) ? button.action() : Shortcut.NONE;
    }

    @Nullable
    private NodeButton nodeButton(PlanTreeLayout.Box box, boolean alternatives, String quantity) {
        PlanTreeNode node = box.node();
        Shortcut action;
        if (node.referenceOnly) action = Shortcut.LOCATE;
        else if (node.missingCount > 0) action = Shortcut.FAVORITE;
        else if (alternatives) action = Shortcut.ROUTE;
        else if (machineShortcut && node.depth == 0) action = Shortcut.MACHINE;
        else if (node.materialLockKey != null && node.materialOptions.size() > 1) action = Shortcut.MATERIAL;
        else return null;

        if (action == Shortcut.FAVORITE) return new NodeButton(action, "", box.x() + box.w() - 18, box.bottom() - 19, 14);
        String text = Component.translatable(action.label).getString();
        int width = font.width(text) + 17;
        // 译文或流体数量过长时，至少保留图标的点击区。
        int room = box.w() - 40 - font.width(quantity);
        if (width > room) {
            width = 17;
            text = "";
        }
        return new NodeButton(action, text, box.x() + box.w() - width - 4, box.bottom() - 19, width);
    }

    /** 缺料只改变分支颜色，不改变生产步骤的含义。 */
    @Nullable
    static PlanControlIcon statusIcon(PlanTreeNode node) {
        if (node.missingCount > 0 || node.prerequisiteBlocked) return PlanControlIcon.ALERT;
        if (node.referenceOnly) return PlanControlIcon.LOCATE;
        if (node.depth == 0) return PlanControlIcon.BOX;
        if (node.step != null) return PlanControlIcon.CRAFT;
        return node.isLeaf() && !node.pendingRoot && node.unresolved <= 0 && node.amount <= node.available
                ? PlanControlIcon.CHECK : null;
    }

    private static int statusColor(PlanControlIcon icon) {
        return switch (icon) {
            case ALERT -> Color.ERROR.value();
            case CHECK -> Color.READY.value();
            case LOCATE -> Color.REFERENCE.value();
            default -> Color.ACCENT.value();
        };
    }

    private boolean fitsStatus(PlanTreeLayout.Box box, String quantity) {
        int textX = box.itemCenterX() + PlanTreeLayout.ITEM_ICON_SIZE / 2 + PlanTreeLayout.NODE_PADDING + 4;
        return font.width(quantity) + 13 <= box.x() + box.w() - 5 - textX;
    }

    /** 仅悬停状态徽标时显示简短提示，其余区域仍显示配方预览。 */
    public boolean overHammer(PlanTreeLayout layout, PlanTreeNode node, int x, int y) {
        if (layout.isIconLod() || !PlanTreeLayout.showsLabel(node) || statusIcon(node) != PlanControlIcon.CRAFT) return false;
        var box = layout.boxFor(node);
        if (box == null || Math.abs(x - (box.x() + box.w() - 10)) > 6 || Math.abs(y - (box.y() + 27)) > 6) return false;
        String quantity = cardQuantity(node);
        return fitsStatus(box, quantity) && nodeButton(box, layout.hasAlternatives(node), quantity) == null;
    }

    static String compactBadge(PlanTreeNode node, ItemStack stack) {
        if (node.missingCount > 0) return "-" + plainQty(stack, node.missingCount);
        return cardQuantity(node);
    }

    static boolean showsAvailableCount(PlanTreeNode node) {
        return node.depth > 0 && node.step == null && node.available >= 0 && !node.pendingRoot;
    }

    private static String cardQuantity(PlanTreeNode node) {
        // 共享批次可供多个节点使用，各分支只显示自身用量。
        return FluidTokenRenderer.compactQuantity(node.displayStack, node.amount > 0 ? node.amount : node.displayAmount());
    }

    public void setOnlyMissing(boolean onlyMissing, @Nullable Set<PlanTreeNode> missingChainNodes) {
        this.onlyMissing = onlyMissing;
        this.missingChainNodes = missingChainNodes;
    }
    public void setActivePathNodes(@Nullable Set<PlanTreeNode> activePathNodes) {
        this.activePathNodes = activePathNodes;
    }
    public void setWorkstationNameResolver(@Nullable Function<PlanStep, String> resolver) {
        this.workstationNameResolver = resolver;
    }

    @FunctionalInterface
    public interface RecipeIconRenderer {
        boolean draw(GuiGraphics gfx, ResourceLocation recipeId, int x, int y, int size);
    }

    @Nullable
    private RecipeIconRenderer iconRenderer;

    public PlanTreeRenderer(Font font) {
        this.font = font;
    }

    public void setIconRenderer(@Nullable RecipeIconRenderer iconRenderer) {
        this.iconRenderer = iconRenderer;
    }

    // ── Public entry ───────────────────────────────────────────────

    public void render(GuiGraphics gfx, PlanTreeLayout layout, SelectedPath path,
                       @Nullable PlanTreeNode hovered, int viewportLeft, int viewportTop,
                       int viewportRight, int viewportBottom) {
        visibleBoxes.clear();
        pendingVeils.clear();
        layout.forEachVisibleBox(viewportLeft, viewportTop, viewportRight, viewportBottom, visibleBoxes::add);

        boolean macroLod = zoom < MACRO_LOD_THRESHOLD || visibleBoxes.size() > MACRO_LOD_VISIBLE_LIMIT;
        int width = PlanUiConfig.connectorWidth();
        stroke = !macroLod && PlanUiConfig.renderingMoonlight() && gfx instanceof PlanGraphics pg
                ? new Stroke(pg.pixelScale() * (float) zoom, width) : null;
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        int pad = stroke == null ? 0 : Stroke.TURN + 2;
        boolean filter = onlyMissing && missingChainNodes != null && !missingChainNodes.isEmpty();
        boolean focus = !filter && activePathNodes != null && !activePathNodes.isEmpty();
        int wire = path.isDirty() ? Color.CONNECTOR_PENDING.value() : Color.CONNECTOR.value();
        int idle = filter ? PlanUiDraw.withAlpha(Color.BORDER.value(), 0x48)
                : classic && !path.isDirty() ? 0xFFE6E6E6
                : stroke != null ? wire : PlanUiDraw.blend(wire, Color.BORDER.value(), 0.42f);

        // Pass 1：连线层（Macro LOD 跳过轮廓描边与抗锯齿弯头，全视口合为单一批处理）
        if (classic && !macroLod) {
            int outline = filter ? 0x48202020 : 0xFF262626;
            int outer = width + 2;
            gfx.drawManaged(() -> layout.forEachVisibleStyledConnector(viewportLeft - pad, viewportTop - pad,
                    viewportRight + pad, viewportBottom + pad, outer, sc -> {
                var edge = sc.geometry();
                gfx.fill(edge.left(outer), edge.top(outer), edge.right(outer), edge.bottom(outer), outline);
            }));
        }
        gfx.drawManaged(() -> layout.forEachVisibleStyledConnector(viewportLeft - pad, viewportTop - pad,
                viewportRight + pad, viewportBottom + pad, width, sc -> {
            PlanTreeLayout.Connector g = sc.geometry();
            boolean activeParent = focus && activePathNodes.contains(sc.parent());
            if (g.x1() != g.x2()) {
                drawBus(gfx, sc, width, idle, activeParent, viewportLeft - pad, viewportRight + pad);
                return;
            }
            boolean stem = sc.child() == null;
            boolean missing = stem ? isOnMissingChain(sc.parent()) && hasMissingChild(sc.parent())
                    : isOnMissingChain(sc.child());
            boolean active = activeParent && (stem ? hasActiveChild(sc.parent()) : activePathNodes.contains(sc.child()));
            int color = missing ? Color.ERROR.value() : active ? Color.ACCENT.value() : idle;
            // 交点由横线绘制，竖线止于边缘，避免覆盖横向路径的颜色。
            boolean trim = sc.parent().children.size() > 1;
            if (stroke != null) {
                stroke.branch(gfx, sc, stem, trim, color);
                return;
            }
            int y1 = g.top(width) + (trim && !stem ? width - width / 2 : 0);
            int y2 = g.bottom(width) - (trim && stem ? width / 2 : 0);
            gfx.fill(g.left(width), y1, g.right(width), y2, color);
        }));

        if (visibleBoxes.isEmpty()) return;

        if (macroLod) {
            renderMacroLod(gfx, hovered, filter);
            return;
        }

        boolean iconLod = layout.isIconLod();
        // Pass 2：卡片底板合批层（全视口所有卡片九宫格合并为 1 次提交，消灭逐控件 endLastBatch()）
        PlanSurface.beginBatch();
        try {
            gfx.drawManaged(() -> {
                for (int i = 0, n = visibleBoxes.size(); i < n; i++) {
                    PlanTreeLayout.Box box = visibleBoxes.get(i);
                    PlanTreeNode node = box.node();
                    boolean isHovered = node == hovered;
                    boolean hasAlt = layout.hasAlternatives(node);
                    if (iconLod) drawIconLodBackground(gfx, box, path, isHovered, hasAlt);
                    else drawFullNodeBackground(gfx, box, path, isHovered, hasAlt);
                }
            });
        } finally {
            PlanSurface.endBatch(gfx);
        }

        // Pass 3 + 4：前景图标、文本、角标与折叠钮
        for (int i = 0, n = visibleBoxes.size(); i < n; i++) {
            PlanTreeLayout.Box box = visibleBoxes.get(i);
            PlanTreeNode node = box.node();
            boolean isHovered = node == hovered;
            boolean hasAlt = layout.hasAlternatives(node);
            boolean dimmed = !isHovered && isDimmed(node);
            if (iconLod) drawIconLodForeground(gfx, box, isHovered, hasAlt, dimmed);
            else drawFullNodeForeground(gfx, box, isHovered, hasAlt, dimmed);
        }

        // Pass 5：所有压暗遮罩统一在单一 flush + 单次 Z 偏移内提交
        flushDimVeils(gfx);
    }

    /** 宏观 LOD：千级~万级节点全览时以单色语义块合批绘制，零 3D 物品与文本开销。 */
    private void renderMacroLod(GuiGraphics gfx, @Nullable PlanTreeNode hovered, boolean filter) {
        int errorColor = Color.ERROR.value();
        int warnColor = Color.WARNING.value();
        int craftColor = Color.ACCENT.value();
        int readyColor = Color.READY.value();
        int dimColor = PlanUiDraw.withAlpha(Color.SURFACE.value(), 0x80);
        int highlightColor = Color.TEXT.value();
        gfx.drawManaged(() -> {
            for (int i = 0, n = visibleBoxes.size(); i < n; i++) {
                PlanTreeLayout.Box box = visibleBoxes.get(i);
                PlanTreeNode node = box.node();
                boolean isHovered = node == hovered;
                boolean inspected = node == inspectedNode;
                boolean missingBranch = isOnMissingChain(node);
                int fill;
                if (filter && !missingBranch && !isHovered && !inspected) {
                    fill = dimColor;
                } else if (node.missingCount > 0 || node.prerequisiteBlocked || node.cycle) {
                    fill = errorColor;
                } else if (missingBranch) {
                    fill = PlanUiDraw.blend(Color.SURFACE.value(), errorColor, 0.55f);
                } else if (!node.warnings.isEmpty() || node.limited) {
                    fill = warnColor;
                } else if (node.step != null) {
                    fill = craftColor;
                } else {
                    fill = readyColor;
                }
                int x = box.x(), y = box.y(), w = box.w(), h = box.h();
                gfx.fill(x, y, x + w, y + h, fill);
                if (isHovered || inspected || node.depth == 0) {
                    gfx.renderOutline(x, y, w, h, highlightColor);
                }
            }
        });
    }

    /** 子节点的高亮区间都从父节点主干延伸到各自连接点，同侧区间相互包含。只需两端即可合并，视口外的分支也要计入。 */
    private void drawBus(GuiGraphics gfx, PlanTreeLayout.StyledConnector bus, int width, int idle,
                         boolean active, int viewportLeft, int viewportRight) {
        int p = bus.parentConnectorX();
        float left = p, right = p, missingLeft = p, missingRight = p;
        boolean highlighted = false, missing = false;
        if (active || isOnMissingChain(bus.parent())) {
            for (PlanTreeLayout.BusChild edge : bus.busChildren()) {
                if (isOnMissingChain(edge.child())) {
                    missing = true;
                    missingLeft = Math.min(missingLeft, edge.connectorX());
                    missingRight = Math.max(missingRight, edge.connectorX());
                } else if (!active || !activePathNodes.contains(edge.child())) continue;
                highlighted = true;
                left = Math.min(left, edge.connectorX());
                right = Math.max(right, edge.connectorX());
            }
        }
        int y = stroke == null ? bus.geometry().top(width) : bus.busY();
        int l = Math.max(viewportLeft, stroke == null ? bus.geometry().left(width) : bus.geometry().x1() + Stroke.TURN);
        int r = Math.min(viewportRight, stroke == null ? bus.geometry().right(width) : bus.geometry().x2() - Stroke.TURN);
        if (!highlighted) {
            fillRun(gfx, l, r, y, width, idle);
            return;
        }
        // 两端都要覆盖完整线宽，包括子节点恰好位于主干正下方的情况。
        float start = stroke == null ? width / 2 : stroke.width / 2;
        float end = stroke == null ? width - width / 2 : start;
        left -= start;
        right += end;
        fillRun(gfx, l, Math.min(left, r), y, width, idle);
        if (missing) {
            missingLeft -= start;
            missingRight += end;
            fillRun(gfx, Math.max(l, left), Math.min(missingLeft, r), y, width, Color.ACCENT.value());
            fillRun(gfx, Math.max(l, missingLeft), Math.min(missingRight, r), y, width, Color.ERROR.value());
            fillRun(gfx, Math.max(l, missingRight), Math.min(right, r), y, width, Color.ACCENT.value());
        } else {
            fillRun(gfx, Math.max(l, left), Math.min(right, r), y, width, Color.ACCENT.value());
        }
        fillRun(gfx, Math.max(l, right), r, y, width, idle);
    }

    private void fillRun(GuiGraphics gfx, float left, float right, int y, int width, int color) {
        if (right <= left) return;
        if (stroke != null) stroke.line(gfx, left, y, right, y, stroke.width, color);
        else gfx.fill((int) left, y, (int) right, y + width, color);
    }

    static boolean intersectsViewport(int viewportLeft, int viewportTop,
                                      int viewportRight, int viewportBottom,
                                      int left, int top, int right, int bottom) {
        return right > viewportLeft && left < viewportRight
                && bottom > viewportTop && top < viewportBottom;
    }

    // ── Node drawing ───────────────────────────────────────────────

    private boolean isOnMissingChain(PlanTreeNode node) {
        return node.missingCount > 0 || node.prerequisiteBlocked
                || (missingChainNodes != null && missingChainNodes.contains(node));
    }

    private boolean hasMissingChild(PlanTreeNode parent) {
        if (!parent.expanded) return false;
        for (PlanTreeNode child : parent.children) {
            if (isOnMissingChain(child)) return true;
        }
        return false;
    }

    private boolean hasActiveChild(PlanTreeNode parent) {
        if (!parent.expanded || activePathNodes == null) return false;
        for (PlanTreeNode child : parent.children) {
            if (activePathNodes.contains(child)) return true;
        }
        return false;
    }

    private boolean isDimmed(PlanTreeNode node) {
        return onlyMissing && missingChainNodes != null && !missingChainNodes.isEmpty()
                && !isOnMissingChain(node);
    }

    private void drawFullNodeBackground(GuiGraphics gfx, PlanTreeLayout.Box box, SelectedPath path,
                                        boolean hovered, boolean hasAlternatives) {
        PlanTreeNode node = box.node();
        int x = box.x(), y = box.y(), w = box.w(), h = box.h();
        boolean inspected = node == inspectedNode;
        boolean isSelected = path.isDirty() && hasAlternatives && path.isSelected(node.key);
        boolean marketRecipe = node.step != null
                && "farmingforblockheads".equals(node.step.recipeId().getNamespace())
                && node.step.recipeId().getPath().startsWith("market/");
        boolean directMissing = node.missingCount > 0 || node.prerequisiteBlocked;
        boolean missingBranch = isOnMissingChain(node);
        boolean labeled = PlanTreeLayout.showsLabel(node);
        boolean lightTheme = PlanUiDraw.isLight(Color.PANEL.value());

        int border = inspected ? Color.ACCENT.value()
                : marketRecipe && !hovered && !isSelected ? Color.READY.value()
                : borderColor(node, hovered, isSelected, missingBranch);
        int fill = fillTopColor(node, inspected, hovered, missingBranch, lightTheme);
        boolean classic = labeled && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        if (classic) {
            boolean marked = inspected || hovered || isSelected || missingBranch || directMissing
                    || marketRecipe || !node.warnings.isEmpty();
            int rim = marked ? border : 0xFF373737;
            // 阶梯边框和物品槽与连接线合批绘制。
            gfx.fill(x + 1, y, x + w - 1, y + h, rim);
            gfx.fill(x, y + 1, x + w, y + h - 1, rim);
            gfx.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFF555555);
            gfx.fill(x + 1, y + 1, x + w - 2, y + h - 2, 0xFFFFFFFF);
            gfx.fill(x + 2, y + 2, x + w - 2, y + h - 2, marked ? fill : 0xFFC6C6C6);
            int slotX = box.itemCenterX() - PlanTreeLayout.ITEM_ICON_SIZE / 2 - 1;
            int slotY = y + (h - PlanTreeLayout.ITEM_ICON_SIZE) / 2 - 1;
            PlanUiDraw.slot(gfx, slotX, slotY, 18, 18);
        } else if (labeled && gfx instanceof PlanGraphics) {
            PlanSurface.card(gfx, x, y, w, h, fill, border, hovered || inspected || node.depth == 0);
        } else if (!labeled || CraftingUiTheme.current().usesVanillaEdges() || (fill >>> 24) < 255) {
            PlanUiDraw.card(gfx, x, y, w, h, fill, border, 0);
        } else {
            PlanUiDraw.rounded(gfx, x, y + 2, w, h, 4, PlanUiDraw.withAlpha(Color.SHADOW.value(), lightTheme ? 0x1A : 0x4A));
            PlanUiDraw.rounded(gfx, x, y, w, h, 4, border);
            int inset = inspected ? 2 : 1;
            PlanUiDraw.rounded(gfx, x + inset, y + inset, w - 2 * inset, h - 2 * inset, 4 - inset, fill);
        }
        if (labeled && !classic && node.depth > 0) {
            int cx = box.connectorX();
            if (stroke != null) {
                int pin = missingBranch ? Color.ERROR.value()
                        : hovered || inspected ? Color.ACCENT.value() : 0xFF928AAE;
                stroke.disc(gfx, cx, y, 2.1f, .75f, Color.PANEL.value(), pin);
            } else {
                int pin = missingBranch ? Color.ERROR.value() : Color.NODE_BORDER.value();
                gfx.fill(cx - 2, y - 1, cx + 2, y + 2, pin);
                gfx.fill(cx - 1, y, cx + 1, y + 1, fill);
            }
        }
        if (node.referenceOnly && !labeled && stroke == null) {
            gfx.fill(x + 2, y + 2, x + w - 2, y + h - 2, Color.REFERENCE_OVERLAY.value());
        }
    }

    private void drawFullNodeForeground(GuiGraphics gfx, PlanTreeLayout.Box box,
                                        boolean hovered, boolean hasAlternatives, boolean dimmed) {
        PlanTreeNode node = box.node();
        int x = box.x(), y = box.y(), w = box.w(), h = box.h();
        boolean inspected = node == inspectedNode;
        boolean marketRecipe = node.step != null
                && "farmingforblockheads".equals(node.step.recipeId().getNamespace())
                && node.step.recipeId().getPath().startsWith("market/");
        boolean directMissing = node.missingCount > 0 || node.prerequisiteBlocked;
        boolean labeled = PlanTreeLayout.showsLabel(node);
        boolean lightTheme = PlanUiDraw.isLight(Color.PANEL.value());

        int iconY = labeled ? y + (h - PlanTreeLayout.ITEM_ICON_SIZE) / 2 : y + 4;
        int contentStartX = x + PlanTreeLayout.NODE_PADDING;

        if (node.step != null && !labeled) {
            int rx = box.itemCenterX() - PlanTreeLayout.ITEM_ICON_SIZE / 2
                    - PlanTreeLayout.NODE_ICON_GAP - PlanTreeLayout.RECIPE_ICON_SIZE;
            if (rx < contentStartX) rx = contentStartX;
            int ry = y + 3;
            boolean drewIcon = iconRenderer != null && iconRenderer.draw(
                    gfx, node.step.recipeId(), rx, ry, PlanTreeLayout.RECIPE_ICON_SIZE);
            if (!drewIcon) {
                PlanUiDraw.slot(gfx, rx, ry, PlanTreeLayout.RECIPE_ICON_SIZE, PlanTreeLayout.RECIPE_ICON_SIZE);
            }
            if (marketRecipe) {
                gfx.drawString(font, "M", rx + 3, ry + 2, Color.TEXT.value(), true);
            }
        }

        boolean largeIcon = stroke != null && labeled;
        int iconX = box.itemCenterX() - PlanTreeLayout.ITEM_ICON_SIZE / 2 + (largeIcon ? 2 : 0);
        int slotRim = !labeled && directMissing ? Color.ERROR.value()
                : inspected ? Color.ACCENT.value() : 0;
        if (!labeled) {
            PlanUiDraw.slot(gfx, iconX - 2, iconY - 2, PlanTreeLayout.ITEM_ICON_SIZE + 4,
                    PlanTreeLayout.ITEM_ICON_SIZE + 4, slotRim);
        }

        ItemStack stack = resolveDisplayStack(node, iconX, iconY, gfx);
        if (!stack.isEmpty()) {
            if (largeIcon) renderLargeIcon(gfx, stack, iconX, iconY);
            else FluidTokenRenderer.render(gfx, stack, iconX, iconY);
        }
        if (node.lockedMaterial != null) {
            drawMaterialLock(gfx, iconX + PlanTreeLayout.ITEM_ICON_SIZE - 5, iconY - 1);
        }

        // 完整卡片已有定位共享产物的快捷入口。
        if (node.referenceOnly && !labeled) drawReferenceBadge(gfx, x + 2, y + 2);
        if (node.limited) gfx.fill(x + w - 5, y + 3, x + w - 2, y + 6, Color.WARNING.value());
        if (node.viewTruncated) gfx.fill(x + w - 5, y + h - 6, x + w - 2, y + h - 3, Color.WARNING.value());

        int cy = box.bottom() + 2;
        int veilLeft = x;
        int veilRight = x + w;

        if (labeled) {
            int textX = iconX + PlanTreeLayout.ITEM_ICON_SIZE + PlanTreeLayout.NODE_PADDING + (largeIcon ? 2 : 0);
            int right = x + w - 5;
            int nameRight = right;
            String quantity = cardQuantity(node);
            NodeButton button = nodeButton(box, hasAlternatives, quantity);
            if (button != null && node.missingCount > 0) {
                nameRight = drawInlineTag(gfx, "-" + plainQty(stack, node.missingCount),
                        Color.ERROR.value(), textX, y + 6, right);
            } else if (!node.warnings.isEmpty() || node.prerequisiteBlocked) {
                nameRight = drawInlineTag(gfx, "!", node.prerequisiteBlocked ? Color.ERROR.value() : Color.WARNING.value(),
                        textX, y + 6, right);
            } else if (!node.hints.isEmpty()) {
                nameRight = drawInlineTag(gfx, "i", Color.REFERENCE.value(), textX, y + 6, right);
            }
            boolean favorite = !favorites.isEmpty() && favorites.contains(node.key);
            if (favorite && (button == null || button.action() != Shortcut.FAVORITE)) {
                nameRight -= 11;
                PlanControlIcon.STAR_FILLED.paint(gfx, nameRight + 6, y + (stroke == null ? 10 : 11),
                        9, Color.WARNING.value());
            }
            String name = UiDraw.ellipsize(font, stack.getHoverName().getString(), nameRight - textX);
            int nameColor = dimmed ? Color.MUTED.value() : Color.TEXT.value();
            if (stroke != null) PlanSurface.strong(gfx, font, name, textX, y + 7, nameColor);
            else gfx.drawString(font, name, textX, y + 6, nameColor, false);

            int rowEnd = button == null ? right : button.x() - 3;
            int rowY = y + 23;
            if (button != null) {
                drawShortcut(gfx, button, hovered, directMissing, favorite);
            } else if (directMissing) {
                String missing = node.missingCount > 0
                        ? Component.translatable("rsi.plan.workspace.short_missing").getString() + " " + plainQty(stack, node.missingCount)
                        : "!";
                int reserve = font.width(quantity) + 3;
                if (font.width(missing) + reserve > right - textX) {
                    missing = node.missingCount > 0 ? "-" + plainQty(stack, node.missingCount) : "!";
                }
                if (font.width(missing) + reserve > right - textX) missing = "!";
                int missingX = right - font.width(missing);
                gfx.drawString(font, missing, missingX, rowY, Color.ERROR.value(), false);
                rowEnd = missingX - 3;
            } else if (fitsStatus(box, quantity)) {
                PlanControlIcon status = statusIcon(node);
                if (status != null) {
                    status.paint(gfx, right - 5, rowY + 4, 10, statusColor(status));
                    rowEnd = right - 13;
                }
            }
            String amount = UiDraw.ellipsize(font, quantity, rowEnd - textX);
            int qtyColor = directMissing ? Color.ERROR.value()
                    : node.depth == 0 ? Color.ACCENT.value() : Color.TEXT.value();
            if (stroke != null) PlanSurface.strong(gfx, font, amount, textX, rowY, qtyColor);
            else gfx.drawString(font, amount, textX, rowY, qtyColor, false);
            int restX = textX + font.width(amount) + 4;
            boolean productionDiffers = node.productionAmount > 0 && node.productionAmount != node.amount;
            if (rowEnd - restX > 10 && !directMissing && !node.referenceOnly
                    && (stroke == null || hovered || inspected || productionDiffers)) {
                String info = node.step == null
                        ? (showsAvailableCount(node) ? "/ " + plainQty(stack, node.available) : "")
                        : productionDiffers
                        ? "→ " + plainQty(stack, node.productionAmount)
                        : resolveWorkstationName(node.step);
                if (font.width(info) <= rowEnd - restX) {
                    gfx.drawString(font, info, restX, rowY, Color.MUTED.value(), false);
                }
            }
        } else {
            // 紧凑原料叶：内部右上角极简提示点 + 槽位正下方清晰小胶囊数量
            if (!node.warnings.isEmpty() || node.prerequisiteBlocked) {
                gfx.fill(x + w - 5, y + 2, x + w - 2, y + 5,
                        node.prerequisiteBlocked ? Color.ERROR.value() : Color.WARNING.value());
            } else if (!node.hints.isEmpty()) {
                gfx.fill(x + w - 5, y + 2, x + w - 2, y + 5, Color.REFERENCE.value());
            }
            String pillText = compactBadge(node, stack);
            int pillColor = directMissing ? Color.ERROR.value() : Color.TEXT.value();
            if (node.step == null) {
                int space = w + PlanTreeLayout.SIBLING_GAP - 8;
                String fit = UiDraw.ellipsize(font, pillText, space);
                int pillW = font.width(fit) + 6;
                int pillH = font.lineHeight + 2;
                int px = box.itemCenterX() - pillW / 2;
                veilLeft = Math.min(veilLeft, px);
                veilRight = Math.max(veilRight, px + pillW);
                int pillBg = directMissing ? Color.ERROR_SURFACE.value()
                        : (lightTheme ? Color.PANEL.value() : Color.SURFACE.value());
                int pillBorder = directMissing ? Color.ERROR.value() : Color.BORDER.value();
                PlanUiDraw.framed(gfx, px, cy, pillW, pillH, 0, pillBg, pillBorder);
                gfx.drawString(font, fit, px + 3, PlanUiDraw.textCenterY(font, cy, pillH), pillColor, false);
                cy += pillH + 1;
            } else {
                // 即使隐藏名称，也要为底部折叠按钮留出空间。
                String fit = UiDraw.ellipsize(font, pillText, w - 6);
                int numberX = x + w - 3 - font.width(fit);
                gfx.drawString(font, fit, numberX, y + 24, pillColor, false);
                if (node.step.modType() != null && numberX - x >= 16) {
                    String label = UiDraw.ellipsize(font, resolveWorkstationName(node.step), numberX - x - 5);
                    gfx.drawString(font, label, x + 3, y + 24, Color.MUTED.value(), false);
                }
                cy = box.bottom();
            }
        }

        // 底部居中折叠按钮绘制在压暗幕布之前，避免 z=220 幕布在半透压暗时截断按钮上半部
        boolean hasFold = !onlyMissing && !node.children.isEmpty() && node.depth != 0;
        if (hasFold) {
            drawFoldIndicator(gfx, box.connectorX(), box.bottom() + 1, node.expanded);
        }

        // 记录压暗区域，延后到 Pass 5 统一一次 flush 绘制，避免每节点 2 次 flush。
        if (dimmed) {
            int cardBottom = labeled ? box.bottom() : cy;
            pendingVeils.add(new DimVeilRect(veilLeft, y, veilRight - veilLeft, cardBottom - y,
                    hasFold, box.connectorX(), cardBottom, box.bottom() + 6));
        }
    }

    /** 图标 LOD 底板 Pass（与所有可见节点一起合批提交）。 */
    private void drawIconLodBackground(GuiGraphics gfx, PlanTreeLayout.Box box, SelectedPath path,
                                       boolean hovered, boolean hasAlternatives) {
        PlanTreeNode node = box.node();
        int size = PlanTreeLayout.ICON_LOD_SIZE;
        int sx = box.connectorX() - size / 2;
        int sy = box.y() + (box.h() - size) / 2;
        boolean inspected = node == inspectedNode;
        boolean isSelected = path.isDirty() && hasAlternatives && path.isSelected(node.key);
        boolean missingBranch = isOnMissingChain(node);
        boolean lightTheme = PlanUiDraw.isLight(Color.PANEL.value());
        int borderColor = inspected ? Color.ACCENT.value()
                : borderColor(node, hovered, isSelected, missingBranch);
        int fill = fillTopColor(node, inspected, hovered, missingBranch, lightTheme);

        if (stroke != null) {
            PlanSurface.card(gfx, sx, sy, size, size, fill, borderColor, inspected || hovered || node.depth == 0);
            if (node.depth > 0) stroke.disc(gfx, sx + size / 2, sy, 2.1f, .75f, Color.PANEL.value(),
                    missingBranch ? Color.ERROR.value() : 0xFF928AAE);
            return;
        }
        PlanUiDraw.card(gfx, sx, sy, size, size, fill, borderColor, 0);
        if (inspected || missingBranch) {
            int ring = inspected ? Color.ACCENT.value() : Color.ERROR.value();
            gfx.fill(sx + 1, sy + 1, sx + size - 1, sy + 2, ring);
            gfx.fill(sx + 1, sy + size - 2, sx + size - 1, sy + size - 1, ring);
            gfx.fill(sx + 1, sy + 1, sx + 2, sy + size - 1, ring);
            gfx.fill(sx + size - 2, sy + 1, sx + size - 1, sy + size - 1, ring);
        }
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            PlanUiDraw.slot(gfx, sx + 8, sy + 4, 18, 18);
        } else {
            PlanUiDraw.slot(gfx, sx + 7, sy + 3, 20, 20);
        }
    }

    /** 图标 LOD 前景 Pass。 */
    private void drawIconLodForeground(GuiGraphics gfx, PlanTreeLayout.Box box,
                                       boolean hovered, boolean hasAlternatives, boolean dimmed) {
        PlanTreeNode node = box.node();
        int size = PlanTreeLayout.ICON_LOD_SIZE;
        int sx = box.connectorX() - size / 2;
        int sy = box.y() + (box.h() - size) / 2;
        boolean directMissing = node.missingCount > 0 || node.prerequisiteBlocked;
        boolean largeIcon = stroke != null;
        int iconX = sx + 9;
        int iconY = sy + 5;
        ItemStack stack = resolveDisplayStack(node, iconX, iconY, gfx);
        if (!stack.isEmpty()) {
            if (largeIcon) renderLargeIcon(gfx, stack, iconX, iconY);
            else FluidTokenRenderer.render(gfx, stack, iconX, iconY);
        }
        if (node.lockedMaterial != null) {
            drawMaterialLock(gfx, iconX + PlanTreeLayout.ITEM_ICON_SIZE - 5, iconY - 1);
        }
        if (node.referenceOnly && stroke == null) drawReferenceBadge(gfx, sx + 2, sy + 2);
        String badge = compactBadge(node, stack);
        badge = UiDraw.ellipsize(font, badge, size + PlanTreeLayout.ICON_LOD_SIBLING_GAP - 6);
        int bw = font.width(badge) + 4;
        int bx = sx + (size - bw) / 2;
        int by = sy + size - 12;
        if (gfx.pose() != null) {
            gfx.pose().pushPose();
            gfx.pose().translate(0, 0, 200);
            if (stroke != null) PlanSurface.button(gfx, bx, by, bw, 10, 0xFF1A1D2D, 0xFF30354B);
            else gfx.fill(bx, by, bx + bw, by + 9, 0xC810141C);
            gfx.drawString(font, badge, bx + 2, by + 1, directMissing ? 0xFFFDA4AF : 0xFFFFFFFF, false);
            gfx.pose().popPose();
        }
        if (stroke != null) {
            PlanControlIcon state = hasAlternatives && !directMissing ? PlanControlIcon.SWAP : statusIcon(node);
            if (state != null) {
                var pose = gfx.pose();
                pose.pushPose();
                try {
                    pose.translate(0, 0, 201);
                    int left = node.lockedMaterial == null ? sx + size - 12 : sx + 1;
                    PlanSurface.button(gfx, left, sy + 1, 11, 11, 0xF1191C2B, 0);
                    state.paint(gfx, left + 5, sy + 6, 10, statusColor(state));
                } finally { pose.popPose(); }
            }
        } else if (hasAlternatives) {
            gfx.fill(sx + size - 6, sy + 2, sx + size - 2, sy + 6, Color.WARNING.value());
        }
        boolean hasFold = !onlyMissing && !node.children.isEmpty() && node.depth != 0;
        if (hasFold) {
            drawFoldIndicator(gfx, sx + size / 2, sy + size + 1, node.expanded);
        }
        if (dimmed) {
            pendingVeils.add(new DimVeilRect(sx, sy, size, size, hasFold, sx + size / 2, sy + size, sy + size + 6));
        }
    }

    private static void renderLargeIcon(GuiGraphics gfx, ItemStack stack, int x, int y) {
        var pose = gfx.pose();
        pose.pushPose();
        try {
            pose.translate(x - 3, y - 3, 0);
            pose.scale(22f / 16, 22f / 16, 1);
            FluidTokenRenderer.render(gfx, stack, 0, 0);
        } finally {
            pose.popPose();
        }
    }

    /** 将本帧全部压暗节点合并在单次 Z 偏移与单次 flush 中绘制。 */
    private void flushDimVeils(GuiGraphics gfx) {
        if (pendingVeils.isEmpty()) return;
        int veilColor = PlanUiDraw.withAlpha(Color.BACKGROUND.value(), gfx.pose() == null ? 0xBA : 0xBC);
        if (gfx.pose() == null) {
            for (int i = 0, n = pendingVeils.size(); i < n; i++) {
                DimVeilRect v = pendingVeils.get(i);
                gfx.fill(v.x(), v.y(), v.x() + v.w(), v.y() + v.h(), veilColor);
                if (v.hasFold() && v.foldBottomY() > v.foldTopY()) {
                    gfx.fill(v.foldCx() - 4, v.foldTopY(), v.foldCx() + 5, v.foldBottomY(), veilColor);
                }
            }
            return;
        }
        gfx.flush();
        gfx.pose().pushPose();
        gfx.pose().translate(0, 0, 220);
        try {
            for (int i = 0, n = pendingVeils.size(); i < n; i++) {
                DimVeilRect v = pendingVeils.get(i);
                gfx.fill(v.x(), v.y(), v.x() + v.w(), v.y() + v.h(), veilColor);
                if (v.hasFold() && v.foldBottomY() > v.foldTopY()) {
                    gfx.fill(v.foldCx() - 4, v.foldTopY(), v.foldCx() + 5, v.foldBottomY(), veilColor);
                }
            }
        } finally {
            gfx.flush();
            gfx.pose().popPose();
        }
    }

    private int drawInlineTag(GuiGraphics gfx, String label, int color, int minLeft, int lineY, int rightEdge) {
        int tagW = font.width(label) + 5;
        if (rightEdge - tagW - minLeft < 18) return rightEdge;
        int tagX = rightEdge - tagW;
        int tagY = lineY - 1;
        gfx.fill(tagX, tagY, rightEdge, tagY + 10, PlanUiDraw.withAlpha(color, 0x28));
        gfx.drawString(font, label, tagX + 3, lineY, color, false);
        return tagX - 3;
    }

    private String resolveWorkstationName(PlanStep step) {
        if (workstationNameResolver != null) {
            String resolved = workstationNameResolver.apply(step);
            if (resolved != null && !resolved.isBlank()) return resolved;
        }
        return step.modType() == null
                ? Component.translatable("rsi.plan.workspace.recursive_crafting").getString()
                : PlanMachineLabels.formatMachineLabel(step);
    }

    private void drawShortcut(GuiGraphics gfx, NodeButton button, boolean hovered, boolean issue, boolean favorite) {
        boolean filled = button.action() == Shortcut.FAVORITE && favorite;
        int accent = filled ? Color.WARNING.value()
                : issue ? Color.ERROR.value()
                : button.action() == Shortcut.LOCATE ? Color.REFERENCE.value() : Color.ACCENT.value();
        int x = button.x(), y = button.y();
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        int ink = classic ? (filled ? 0xFFFFD565 : issue ? 0xFFFFB2A8 : 0xFFFFFFFF) : accent;
        int fill = PlanUiDraw.blend(Color.SURFACE.value(), accent, hovered ? 0.24f : 0.12f);
        int edge = PlanUiDraw.blend(Color.NODE_BORDER.value(), accent, hovered ? 0.82f : 0.36f);
        gfx.drawManaged(() -> {
            int cx = x + 7, cy = y + 7;
            if (classic) PlanSurface.nativeButton(gfx, x, y, button.width(), NodeButton.HEIGHT, hovered, true);
            else if (gfx instanceof PlanGraphics) PlanSurface.button(gfx, x, y, button.width(), NodeButton.HEIGHT, fill, edge);
            else PlanUiDraw.framed(gfx, x, y, button.width(), NodeButton.HEIGHT, 1, fill, edge);
            PlanControlIcon icon = switch (button.action()) {
                case LOCATE -> PlanControlIcon.LOCATE;
                case FAVORITE -> filled ? PlanControlIcon.STAR_FILLED : PlanControlIcon.STAR;
                case MACHINE -> stroke == null ? PlanControlIcon.MACHINE : PlanControlIcon.CHEVRON;
                default -> PlanControlIcon.SWAP;
            };
            icon.paint(gfx, cx, cy, 9, ink);
        });
        if (!button.text().isEmpty()) {
            gfx.drawString(font, button.text(), x + 14,
                    PlanUiDraw.textCenterY(font, y, NodeButton.HEIGHT), ink, classic);
        }
    }

    private static String plainQty(ItemStack stack, long amount) {
        String num = PlanMachineLabels.formatCompact(amount);
        return FluidTokenItem.isToken(stack) ? num + " mB" : num;
    }

    private ItemStack resolveDisplayStack(PlanTreeNode node, int iconX, int iconY, GuiGraphics gfx) {
        ItemStack stack = node.displayStack;
        if (node.lockedMaterial != null && !node.lockedMaterial.isEmpty()) {
            stack = node.lockedMaterial;
        }
        if (node.ingredient != null) {
            ItemStack[] opts = node.ingredient.getItems();
            if (opts.length > 1 && node.lockedMaterial == null) {
                int idx = (int) ((System.currentTimeMillis() / 1200) % opts.length);
                ItemStack cycled = opts[idx];
                if (!cycled.isEmpty()) stack = cycled;
                drawCarouselIndicator(gfx, iconX, iconY, opts.length);
            }
        }
        return stack;
    }


    private int borderColor(PlanTreeNode node, boolean hovered, boolean isSelected, boolean missingBranch) {
        if (node.prerequisiteBlocked || node.missingCount > 0) return Color.ERROR.value();
        if (hovered || isSelected || node.depth == 0) return Color.ACCENT.value();
        if (missingBranch) return PlanUiDraw.blend(Color.BORDER.value(), Color.ERROR.value(), 0.58f);
        if (!node.warnings.isEmpty()) return Color.WARNING.value();
        if (node.step != null) return PlanUiDraw.blend(Color.NODE_BORDER.value(), Color.ACCENT.value(), 0.40f);
        return Color.NODE_BORDER.value();
    }

    private int fillTopColor(PlanTreeNode node, boolean inspected, boolean hovered,
                             boolean missingBranch, boolean lightTheme) {
        if (inspected) {
            return PlanUiDraw.blend(Color.SELECTED.value(), Color.ACCENT.value(), lightTheme ? 0.14f : 0.20f);
        }
        if (hovered) return Color.HOVER.value();
        int base = node.depth == 0 ? Color.ROOT.value()
                : node.isLeaf() ? Color.LEAF.value() : Color.STEP.value();
        if (missingBranch) {
            return PlanUiDraw.blend(base, Color.ERROR.value(), node.missingCount > 0 ? 0.14f : 0.08f);
        }
        if (stroke != null) return base;
        if (node.depth == 0) return PlanUiDraw.blend(base, Color.ACCENT.value(), lightTheme ? 0.14f : 0.22f);
        return node.step == null ? base : PlanUiDraw.blend(base, Color.ACCENT.value(), 0.055f);
    }


    private void drawFoldIndicator(GuiGraphics gfx, int cx, int cy, boolean expanded) {
        if (stroke != null) {
            int fill = expanded ? Color.SURFACE.value() : Color.ACCENT.value();
            int edge = expanded ? 0xFF8275BC : Color.ACCENT.value();
            int symbol = expanded ? Color.ACCENT.value() : Color.BACKGROUND.value();
            stroke.disc(gfx, cx, cy, 5.45f, .74f, fill, edge);
            stroke.line(gfx, cx - 2.7f, cy, cx + 2.7f, cy, 1f, symbol);
            if (!expanded) stroke.line(gfx, cx, cy - 2.7f, cx, cy + 2.7f, 1f, symbol);
            return;
        }
        int r = 4;
        PlanUiDraw.bevelButton(gfx, cx - r, cy - r, r * 2 + 1, r * 2 + 1,
                Color.BUTTON.value(), Color.ACTIVE_BORDER.value(), false);
        gfx.fill(cx - 2, cy, cx + 3, cy + 1, Color.ACCENT.value());
        if (!expanded) gfx.fill(cx, cy - 2, cx + 1, cy + 3, Color.ACCENT.value());
    }

    private static void drawReferenceBadge(GuiGraphics gfx, int x, int y) {
        int size = 8;
        gfx.fill(x, y, x + size, y + size, Color.REFERENCE.value());
        gfx.fill(x + 1, y + 1, x + size - 1, y + size - 1, Color.SURFACE.value());
        for (int i = 0; i < 3; i++) {
            gfx.fill(x + 2 + i, y + 5 - i, x + 3 + i, y + 6 - i, Color.REFERENCE.value());
        }
        gfx.fill(x + 4, y + 2, x + 6, y + 3, Color.REFERENCE.value());
        gfx.fill(x + 5, y + 2, x + 6, y + 4, Color.REFERENCE.value());
    }

    private void drawCarouselIndicator(GuiGraphics gfx, int iconX, int iconY, int optionCount) {
        int dots = Math.min(optionCount, 5);
        int barY = iconY + PlanTreeLayout.ITEM_ICON_SIZE + (stroke == null ? 0 : 4);
        int totalW = dots * 3 - 1;
        int startX = iconX + (PlanTreeLayout.ITEM_ICON_SIZE - totalW) / 2;
        for (int i = 0; i < dots; i++) {
            int dx = startX + i * 3;
            gfx.fill(dx, barY, dx + 2, barY + 1, Color.ACCENT.value());
        }
    }

    private static void drawMaterialLock(GuiGraphics gfx, int x, int y) {
        gfx.fill(x + 1, y, x + 4, y + 3, Color.TEXT.value());
        gfx.fill(x, y + 2, x + 5, y + 7, Color.READY.value());
        gfx.fill(x + 2, y + 4, x + 3, y + 6, Color.TEXT.value());
    }
}
