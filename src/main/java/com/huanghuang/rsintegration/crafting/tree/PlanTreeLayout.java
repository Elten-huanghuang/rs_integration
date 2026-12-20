package com.huanghuang.rsintegration.crafting.tree;

import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;

/**
 * Ported measure/layout for the recipe tree (from JEI-Crafting-Tree), producing node
 * positions in <b>logical coordinates</b> — zoom and pan are applied at render time by the
 * screen, never baked into layout. This keeps layout cacheable across camera moves and lets
 * hit-testing go through a single {@code screenToTree} inverse transform on the screen (see
 * design doc §十一).
 * <p>The contour pass packs subtrees only where their visible levels overlap. A shallow leaf
 * can sit above the wider children of its neighbour. The second pass places boxes using the
 * measured offsets and builds the spatial index. Pan and zoom within one LOD reuse the index.
 */
public final class PlanTreeLayout {

    // ── Layout constants (logical units, pre-zoom) ──────────────
    public static final int NODE_PADDING    = 6;
    public static final int ITEM_ICON_SIZE  = 16;
    public static final int RECIPE_ICON_SIZE = 18;
    public static final int NODE_ICON_GAP   = 5;
    public static final int NODE_HEIGHT     = 38;
    public static final int SIBLING_GAP     = 12;
    public static final int LEVEL_GAP       = 68;
    /** 图标 LOD（< 65% 缩放）使用的紧凑方格与间距，避免大树缩小时节点过度松散。 */
    public static final int ICON_LOD_SIZE        = 34;
    public static final int ICON_LOD_SIBLING_GAP = 12;
    public static final int ICON_LOD_LEVEL_GAP   = 56;
    /** 为可换路节点右侧的标记预留空间。 */
    public static final int SWITCH_BTN_SLOT = 14;

    /** A placed node in logical coordinates. {@code itemCenterX} is where the item icon centers
     *  (recipe icon sits to its left), used to anchor parent→child connectors. */
    public record Box(PlanTreeNode node, int x, int y, int w, int h, int itemCenterX) {
        public int centerX()   { return x + w / 2; }
        /** 带名称的卡片从卡片中央连线，紧凑模式沿用物品图标中心。 */
        public int connectorX() { return showsLabel(node) ? centerX() : itemCenterX; }
        public int bottom()    { return y + h; }
        public boolean contains(int px, int py) {
            return px >= x && px < x + w && py >= y && py < y + h;
        }
    }

    record Connector(int x1, int y1, int x2, int y2) {
        // The bus owns both end caps, including when only the outermost pixel is visible.
        int left(int width) { return x1 - width / 2; }
        int right(int width) { return x2 - width / 2 + width; }
        int top(int width) { return x1 == x2 ? y1 : y1 - width / 2; }
        int bottom(int width) { return x1 == x2 ? y2 : y1 - width / 2 + width; }
    }

    record BusChild(PlanTreeNode child, int connectorX) {}

    record StyledConnector(Connector geometry, PlanTreeNode parent, @Nullable PlanTreeNode child,
                           int parentConnectorX, int busY, List<BusChild> busChildren) {}

    /** 同层节点及横线互不重叠，按横坐标二分即可定位可见区。 */
    private static final class Level {
        private final List<Box> boxes = new ArrayList<>();
        private final List<Connector> verticals = new ArrayList<>();
        private final List<Connector> horizontals = new ArrayList<>();
        private final List<StyledConnector> styledVerticals = new ArrayList<>();
        private final List<StyledConnector> styledHorizontals = new ArrayList<>();
    }

    private final List<Box> boxes = new ArrayList<>();
    private final IdentityHashMap<PlanTreeNode, Integer> childOffsets = new IdentityHashMap<>();
    private final IdentityHashMap<PlanTreeNode, Box> boxByNode = new IdentityHashMap<>();
    private final IdentityHashMap<PlanTreeNode, Boolean> cycleCache = new IdentityHashMap<>();
    private final List<Level> levels = new ArrayList<>();

    private boolean dirty = true;
    private long revision;
    private int totalWidth;
    private int totalHeight;
    private int labelWidth = -1;
    private boolean leafNames;
    private boolean iconLod;

    public void markDirty() {
        dirty = true;
    }

    public boolean isDirty() {
        return dirty;
    }

    public boolean isIconLod() {
        return iconLod;
    }

    public void setIconLod(boolean iconLod) {
        if (this.iconLod != iconLod) {
            this.iconLod = iconLod;
            dirty = true;
        }
    }

    private int levelGap() {
        return iconLod ? ICON_LOD_LEVEL_GAP : LEVEL_GAP;
    }

    private int siblingGap() {
        return iconLod ? ICON_LOD_SIBLING_GAP : SIBLING_GAP;
    }

    private int nodeHeight(PlanTreeNode node) {
        if (iconLod) return ICON_LOD_SIZE;
        return showsLabel(node) || node.step != null ? NODE_HEIGHT : 24;
    }

    /** Rebuild the layout only if invalidated since the last pass. */
    public void ensureLayout(PlanTreeNode root) {
        if (labelWidth != PlanUiConfig.nodeLabelWidth() || leafNames != PlanUiConfig.showLeafNames()) dirty = true;
        if (dirty) rebuild(root);
    }

    public void rebuild(PlanTreeNode root) {
        labelWidth = PlanUiConfig.nodeLabelWidth();
        leafNames = PlanUiConfig.showLeafNames();
        boxes.clear();
        childOffsets.clear();
        boxByNode.clear();
        levels.clear();
        cacheCycles(root);
        int min = 0, max = 0, origin = 0;
        for (Contour row = measure(root); row != null; row = row.next) {
            min = Math.min(min, origin + row.left);
            max = Math.max(max, origin + row.right);
            origin += row.nextOffset;
        }
        totalHeight = 0;
        layout(root, -min, 0);
        childOffsets.clear();
        indexConnectors();
        totalWidth = max - min;
        dirty = false;
        revision++;
    }

    /** 相机变化不递增，供缩略图复用静态投影。 */
    public long revision() { return revision; }

    public List<Box> boxes() {
        return boxes;
    }

    public int totalWidth() {
        return totalWidth;
    }

    public int totalHeight() {
        return totalHeight;
    }

    /** First box (pre-order) whose rectangle contains the given logical point, or null. */
    @Nullable
    public Box hitTest(int logicalX, int logicalY) {
        int level = Math.floorDiv(logicalY, levelGap());
        if (level < 0 || level >= levels.size()) return null;
        List<Box> row = levels.get(level).boxes;
        int index = firstBoxEndingAfter(row, logicalX);
        if (index == row.size()) return null;
        Box box = row.get(index);
        return box.contains(logicalX, logicalY) ? box : null;
    }

    void forEachVisibleBox(int left, int top, int right, int bottom, Consumer<Box> visitor) {
        int maxNodeH = iconLod ? ICON_LOD_SIZE : NODE_HEIGHT;
        for (int row = levelIndex((long) top - maxNodeH - 8),
                 end = levelIndex((long) bottom + 4) + 1; row < Math.min(end, levels.size()); row++) {
            List<Box> candidates = levels.get(row).boxes;
            for (int i = firstBoxEndingAfter(candidates, (long) left - 4); i < candidates.size(); i++) {
                Box box = candidates.get(i);
                if ((long) box.x() - 8 >= right) break;
                if ((long) box.bottom() + 8 > top && (long) box.y() - 4 < bottom) visitor.accept(box);
            }
        }
    }

    void forEachVisibleConnector(int left, int top, int right, int bottom, int width,
                                 Consumer<Connector> visitor) {
        for (int row = levelIndex((long) top - levelGap() - width),
                 end = levelIndex((long) bottom + width) + 1; row < Math.min(end, levels.size()); row++) {
            Level level = levels.get(row);
            visitConnectors(level.horizontals, left, top, right, bottom, width, visitor);
            visitConnectors(level.verticals, left, top, right, bottom, width, visitor);
        }
    }

    void forEachVisibleStyledConnector(int left, int top, int right, int bottom, int width,
                                       Consumer<StyledConnector> visitor) {
        for (int row = levelIndex((long) top - levelGap() - width),
                 end = levelIndex((long) bottom + width) + 1; row < Math.min(end, levels.size()); row++) {
            Level level = levels.get(row);
            visitStyledConnectors(level.styledHorizontals, left, top, right, bottom, width, visitor);
            visitStyledConnectors(level.styledVerticals, left, top, right, bottom, width, visitor);
        }
    }

    private static void visitStyledConnectors(List<StyledConnector> candidates, int left, int top, int right,
                                              int bottom, int width, Consumer<StyledConnector> visitor) {
        int low = 0, high = candidates.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (candidates.get(mid).geometry().right(width) <= left) low = mid + 1;
            else high = mid;
        }
        for (int i = low; i < candidates.size(); i++) {
            StyledConnector connector = candidates.get(i);
            Connector g = connector.geometry();
            if (g.left(width) >= right) break;
            if (g.bottom(width) > top && g.top(width) < bottom) visitor.accept(connector);
        }
    }

    private int levelIndex(long y) {
        return (int) Math.max(0L, Math.min(levels.size(), Math.floorDiv(y, levelGap())));
    }

    private static int firstBoxEndingAfter(List<Box> row, long x) {
        int low = 0, high = row.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            Box box = row.get(mid);
            if ((long) box.x() + box.w() <= x) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    private static void visitConnectors(List<Connector> candidates, int left, int top, int right,
                                        int bottom, int width, Consumer<Connector> visitor) {
        int low = 0, high = candidates.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (candidates.get(mid).right(width) <= left) low = mid + 1;
            else high = mid;
        }
        for (int i = low; i < candidates.size(); i++) {
            Connector connector = candidates.get(i);
            if (connector.left(width) >= right) break;
            if (connector.bottom(width) > top && connector.top(width) < bottom) visitor.accept(connector);
        }
    }

    boolean hasAlternatives(PlanTreeNode node) {
        return node.listsRecipeChoices() && !cycleCache.getOrDefault(node, node.cycle);
    }

    private void cacheCycles(PlanTreeNode root) {
        cycleCache.clear();
        List<PlanTreeNode> ordered = new ArrayList<>();
        ordered.add(root);
        for (int i = 0; i < ordered.size(); i++) ordered.addAll(ordered.get(i).children);
        // 包含折叠子树；布局和渲染共用这一代标记，不因相机移动反复扫描。
        for (int i = ordered.size() - 1; i >= 0; i--) {
            PlanTreeNode node = ordered.get(i);
            boolean cycle = node.cycle;
            for (PlanTreeNode child : node.children) cycle |= cycleCache.get(child);
            cycleCache.put(node, cycle);
        }
    }

    private void indexConnectors() {
        int pitch = levelGap();
        for (Box parent : boxes) {
            PlanTreeNode node = parent.node();
            if (!node.expanded || node.children.isEmpty()) continue;
            Level level = levels.get(parent.y() / pitch);
            int busY = parent.bottom() + (pitch - parent.h()) / 2;
            int minX = parent.connectorX(), maxX = minX;
            List<BusChild> busChildren = new ArrayList<>();
            for (PlanTreeNode child : node.children) {
                Box box = boxByNode.get(child);
                if (box == null) continue;
                busChildren.add(new BusChild(child, box.connectorX()));
                minX = Math.min(minX, box.connectorX());
                maxX = Math.max(maxX, box.connectorX());
                Connector childVert = new Connector(box.connectorX(), busY, box.connectorX(), box.y());
                level.verticals.add(childVert);
                level.styledVerticals.add(new StyledConnector(childVert, node, child, parent.connectorX(), busY, List.of()));
            }
            if (busChildren.isEmpty()) continue;
            Connector parentStem = new Connector(parent.connectorX(), parent.bottom(), parent.connectorX(), busY);
            level.verticals.add(parentStem);
            level.styledVerticals.add(new StyledConnector(parentStem, node, null, parent.connectorX(), busY, List.of()));
            if (maxX > minX) {
                Connector bus = new Connector(minX, busY, maxX, busY);
                level.horizontals.add(bus);
                level.styledHorizontals.add(new StyledConnector(bus, node, null, parent.connectorX(), busY,
                        List.copyOf(busChildren)));
            }
        }
        for (Level level : levels) {
            level.verticals.sort(Comparator.comparingInt(Connector::x1));
            level.horizontals.sort(Comparator.comparingInt(Connector::x1));
            level.styledVerticals.sort(Comparator.comparingInt(c -> c.geometry().x1()));
            level.styledHorizontals.sort(Comparator.comparingInt(c -> c.geometry().x1()));
        }
    }

    /** Placed box for a node identity, or null if not currently laid out (e.g. under a collapse). */
    @Nullable
    public Box boxFor(PlanTreeNode node) {
        return boxByNode.get(node);
    }

    /** First placed box matching an ingredient key (pre-order). Used for cost-bar centering. */
    @Nullable
    public Box boxForKey(IngredientKey key) {
        for (Box b : boxes) {
            if (b.node.key.equals(key)) return b;
        }
        return null;
    }

    // ── measure / layout ─────────────────────────────────────────

    public static boolean showsLabel(PlanTreeNode node) {
        return PlanUiConfig.showNodeNames() && (node.depth == 0 || node.step != null || PlanUiConfig.showLeafNames());
    }

    private int nodeWidth(PlanTreeNode node) {
        if (iconLod) return ICON_LOD_SIZE;
        int contentWidth = ITEM_ICON_SIZE;
        if (showsLabel(node)) contentWidth += labelWidth + NODE_PADDING;
        if (node.step != null && !showsLabel(node)) contentWidth += RECIPE_ICON_SIZE + NODE_ICON_GAP;
        if (hasAlternatives(node)) contentWidth += SWITCH_BTN_SLOT;
        return NODE_PADDING * 2 + contentWidth;
    }

    /** Distance from a node's left edge to its item-icon center (recipe icon sits left of it). */
    private int itemCenterOffset(PlanTreeNode node) {
        if (iconLod) return ICON_LOD_SIZE / 2;
        int offset = NODE_PADDING;
        if (node.step != null && !showsLabel(node)) offset += RECIPE_ICON_SIZE + NODE_ICON_GAP;
        return offset + ITEM_ICON_SIZE / 2;
    }

    private static List<PlanTreeNode> visibleChildren(PlanTreeNode node) {
        return node.expanded ? node.children : List.of();
    }

    private int connectorOffset(PlanTreeNode node, int width) {
        return showsLabel(node) ? width / 2 : itemCenterOffset(node);
    }

    /**
     * Extents at one depth relative to the first node's connector. The next level has its own
     * origin so re-centering a parent never shifts all its descendants individually.
     */
    private static final class Contour {
        private final int left;
        private int right, nextOffset;
        @Nullable private Contour next;

        private Contour(int left, int right) {
            this.left = left;
            this.right = right;
        }

        /** Place a sibling to the right. Reuse the taller contour's tail for unmatched levels. */
        int append(Contour other, int gap) {
            int distance = 0, delta = 0;
            for (Contour a = this, b = other; a != null && b != null; a = a.next, b = b.next) {
                distance = Math.max(distance, a.right + gap - b.left + delta);
                delta += a.nextOffset - b.nextOffset;
            }
            int offset = distance;
            for (Contour a = this, b = other; b != null; a = a.next, b = b.next) {
                a.right = b.right + offset;
                if (a.next == null) {
                    a.next = b.next;
                    a.nextOffset = offset + b.nextOffset;
                    break;
                }
                offset += b.nextOffset - a.nextOffset;
            }
            return distance;
        }
    }

    private Contour measure(PlanTreeNode node) {
        int w = nodeWidth(node), cx = connectorOffset(node, w);
        Contour row = new Contour(-cx, w - cx);
        List<PlanTreeNode> visible = visibleChildren(node);
        int last = 0;
        for (PlanTreeNode child : visible) {
            Contour contour = measure(child);
            if (row.next == null) row.next = contour;
            else last = row.next.append(contour, siblingGap());
            childOffsets.put(child, last);
        }
        // Keeping the stem between its first and last child also keeps adjacent buses disjoint.
        row.nextOffset = -(last / 2);
        for (PlanTreeNode child : visible) {
            childOffsets.put(child, childOffsets.get(child) + row.nextOffset);
        }
        return row;
    }

    private void layout(PlanTreeNode node, int connector, int y) {
        int pitch = levelGap();
        int nodeW = nodeWidth(node);
        int nodeH = nodeHeight(node);
        int x = connector - connectorOffset(node, nodeW);
        int itemCenterX = x + itemCenterOffset(node);
        Box box = new Box(node, x, y, nodeW, nodeH, itemCenterX);
        boxes.add(box);
        boxByNode.put(node, box);
        int level = y / pitch;
        while (levels.size() <= level) levels.add(new Level());
        levels.get(level).boxes.add(box);
        totalHeight = Math.max(totalHeight, box.bottom() + (iconLod || showsLabel(node) || node.step != null ? 0 : 12));

        for (PlanTreeNode child : visibleChildren(node)) {
            layout(child, connector + childOffsets.get(child), y + pitch);
        }
    }
}
