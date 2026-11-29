package com.huanghuang.rsintegration.crafting.tree;

import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.PlanRenderEngine;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.PlanUiDraw;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidSupport;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Draws the recipe tree in logical coordinates.
 * 对齐工业终端原型：5 层明度凹凸卡片 + 真实工作方块名 + 语义连线高亮 +
 * 真正压暗非缺料分支的「仅看缺料」模式 + 缩放 < 65% 自动极简图标 LOD。
 */
public final class PlanTreeRenderer {

    public static final double ICON_LOD_THRESHOLD = 0.65;

    private final Font font;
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

    public void setInspectedNode(@Nullable PlanTreeNode node) { inspectedNode = node; }
    public void setZoom(double zoom) { this.zoom = zoom; }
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
        int lineWidth = PlanUiConfig.connectorWidth();
        boolean hasFocus = activePathNodes != null && !activePathNodes.isEmpty();
        boolean filterMissing = onlyMissing && missingChainNodes != null && !missingChainNodes.isEmpty();
        List<PlanTreeLayout.StyledConnector> emphasizedVerticals = new ArrayList<>();
        List<PlanTreeLayout.StyledConnector> emphasizedBuses = new ArrayList<>();

        gfx.drawManaged(() -> {
            layout.forEachVisibleStyledConnector(viewportLeft, viewportTop, viewportRight, viewportBottom, lineWidth, sc -> {
                PlanTreeLayout.Connector g = sc.geometry();
                boolean isChildEdge = sc.child() != null;
                boolean isHorizontalBus = !isChildEdge && g.x1() != g.x2();
                boolean isParentStem = !isChildEdge && g.x1() == g.x2();

                boolean isMissingEdge = isChildEdge
                        ? isOnMissingChain(sc.child())
                        : (isParentStem && isOnMissingChain(sc.parent()) && hasMissingChild(sc.parent()));
                boolean isActiveEdge = hasFocus && activePathNodes.contains(sc.parent())
                        && (isChildEdge ? activePathNodes.contains(sc.child())
                                : (isParentStem && hasActiveChild(sc.parent())));

                if (isHorizontalBus) {
                    // 水平总线本身可见时，即使目标下级节点已被视口裁剪出屏，也要按命中子节点的精确区间高亮对应段落
                    if ((hasFocus && activePathNodes.contains(sc.parent()))
                            || (!hasFocus && isOnMissingChain(sc.parent()))) {
                        emphasizedBuses.add(sc);
                    }
                } else if (isActiveEdge || (!hasFocus && isMissingEdge)) {
                    emphasizedVerticals.add(sc);
                }

                boolean dimmedEdge = isHorizontalBus
                        ? (filterMissing || hasFocus)
                        : ((filterMissing && !isMissingEdge && !isActiveEdge) || (hasFocus && !isActiveEdge));
                int color;
                if (dimmedEdge) {
                    color = PlanUiDraw.withAlpha(Color.BORDER.value(), 0x34);
                } else if (isMissingEdge) {
                    color = PlanUiDraw.blend(Color.BORDER.value(), Color.ERROR.value(), 0.68f);
                } else if (path.isDirty()) {
                    color = Color.CONNECTOR_PENDING.value();
                } else if (isChildEdge && sc.child().step == null) {
                    color = PlanUiDraw.withAlpha(Color.BORDER.value(), 0xC8);
                } else {
                    color = Color.CONNECTOR.value();
                }
                gfx.fill(g.left(lineWidth), g.top(lineWidth), g.right(lineWidth), g.bottom(lineWidth), color);
            });

            // 1) 精准绘制水平总线上的高亮/缺料区间（下级节点在屏外被遮挡时依然延续至视口边界，且绝不带出无关兄弟段）
            for (PlanTreeLayout.StyledConnector bus : emphasizedBuses) {
                int p = bus.parentConnectorX();
                if (hasFocus) {
                    int hiW = Math.min(4, lineWidth + 1);
                    int actMin = p, actMax = p;
                    boolean anyAct = false;
                    int missMin = p, missMax = p;
                    boolean anyMiss = false;
                    for (PlanTreeLayout.BusChild bc : bus.busChildren()) {
                        if (!activePathNodes.contains(bc.child())) continue;
                        anyAct = true;
                        actMin = Math.min(actMin, bc.connectorX());
                        actMax = Math.max(actMax, bc.connectorX());
                        if (isOnMissingChain(bc.child())) {
                            anyMiss = true;
                            missMin = Math.min(missMin, bc.connectorX());
                            missMax = Math.max(missMax, bc.connectorX());
                        }
                    }
                    if (anyAct && actMax > actMin) {
                        fillBusSpan(gfx, actMin, actMax, bus.busY(), hiW, viewportLeft, viewportRight, Color.ACCENT.value());
                    }
                    if (anyMiss && missMax > missMin) {
                        fillBusSpan(gfx, missMin, missMax, bus.busY(), hiW, viewportLeft, viewportRight, Color.ERROR.value());
                    }
                } else {
                    int missMin = p, missMax = p;
                    boolean anyMiss = false;
                    for (PlanTreeLayout.BusChild bc : bus.busChildren()) {
                        if (!isOnMissingChain(bc.child())) continue;
                        anyMiss = true;
                        missMin = Math.min(missMin, bc.connectorX());
                        missMax = Math.max(missMax, bc.connectorX());
                    }
                    if (anyMiss && missMax > missMin) {
                        fillBusSpan(gfx, missMin, missMax, bus.busY(), lineWidth, viewportLeft, viewportRight, Color.ERROR.value());
                    }
                }
            }

            // 2) 叠绘垂直干线与子支线
            for (PlanTreeLayout.StyledConnector sc : emphasizedVerticals) {
                PlanTreeLayout.Connector g = sc.geometry();
                boolean isChildEdge = sc.child() != null;
                boolean isMissingEdge = isChildEdge
                        ? isOnMissingChain(sc.child())
                        : (isOnMissingChain(sc.parent()) && hasMissingChild(sc.parent()));
                boolean isActiveEdge = hasFocus && activePathNodes.contains(sc.parent())
                        && (isChildEdge ? activePathNodes.contains(sc.child()) : hasActiveChild(sc.parent()));
                int hiW = isActiveEdge ? Math.min(4, lineWidth + 1) : lineWidth;
                int hiColor = isMissingEdge ? Color.ERROR.value()
                        : (isActiveEdge ? Color.ACCENT.value() : Color.CONNECTOR.value());
                gfx.fill(g.left(hiW), g.top(hiW), g.right(hiW), g.bottom(hiW), hiColor);
            }
        });

        boolean iconLod = zoom < ICON_LOD_THRESHOLD;
        layout.forEachVisibleBox(viewportLeft, viewportTop, viewportRight, viewportBottom, box -> {
            drawNode(gfx, box, path, box.node() == hovered, layout.hasAlternatives(box.node()), iconLod);
        });
    }

    private static void fillBusSpan(GuiGraphics gfx, int xMin, int xMax, int busY, int thickness,
                                    int viewportLeft, int viewportRight, int color) {
        int half = thickness / 2;
        int hMin = Math.max(viewportLeft, xMin - half);
        int hMax = Math.min(viewportRight, xMax - half + thickness);
        if (hMax > hMin) {
            int busTop = busY - half;
            gfx.fill(hMin, busTop, hMax, busTop + thickness, color);
        }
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
        boolean filterMissing = onlyMissing && missingChainNodes != null && !missingChainNodes.isEmpty();
        boolean hasFocus = activePathNodes != null && !activePathNodes.isEmpty();
        if (hasFocus) {
            if (activePathNodes.contains(node)) return false;
            return true;
        }
        return filterMissing && !missingChainNodes.contains(node);
    }

    private void drawNode(GuiGraphics gfx, PlanTreeLayout.Box box, SelectedPath path,
                          boolean hovered, boolean hasAlternatives, boolean iconLod) {
        PlanTreeNode node = box.node();
        boolean dimmed = isDimmed(node);

        if (iconLod) {
            drawIconLodNode(gfx, box, path, hovered, hasAlternatives, dimmed);
            return;
        }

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

        int stripe = !labeled ? 0
                : missingBranch ? Color.ERROR.value()
                : node.depth == 0 ? Color.READY.value()
                : node.step != null ? Color.ACCENT.value() : 0;

        gfx.drawManaged(() -> {
            int borderColor = inspected ? Color.ACCENT.value()
                    : marketRecipe && !hovered && !isSelected ? Color.READY.value()
                    : borderColor(node, hovered, isSelected, missingBranch);
            int fill = fillTopColor(node, inspected, hovered, missingBranch, lightTheme);
            PlanUiDraw.card(gfx, x, y, w, h, fill, borderColor, stripe);
            if (inspected && w > 6 && h > 6) {
                int ac = Color.ACCENT.value();
                gfx.fill(x + 1, y + 1, x + w - 1, y + 2, ac);
                gfx.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, ac);
                gfx.fill(x + w - 2, y + 1, x + w - 1, y + h - 1, ac);
            } else if (!labeled && directMissing && w > 4 && h > 4) {
                int err = Color.ERROR.value();
                gfx.fill(x + 1, y + 1, x + w - 1, y + 2, err);
                gfx.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, err);
            }
            if (node.referenceOnly) {
                gfx.fill(x + 1, y + 1, x + w - 1, y + h - 1, Color.REFERENCE_OVERLAY.value());
            }
        });

        int iconY = y + (h - PlanTreeLayout.ITEM_ICON_SIZE) / 2;
        int contentStartX = x + PlanTreeLayout.NODE_PADDING;

        // Recipe-category icon (only when label hidden and node is a step)
        if (node.step != null && !labeled) {
            int rx = box.itemCenterX() - PlanTreeLayout.ITEM_ICON_SIZE / 2
                    - PlanTreeLayout.NODE_ICON_GAP - PlanTreeLayout.RECIPE_ICON_SIZE;
            if (rx < contentStartX) rx = contentStartX;
            int ry = y + (h - PlanTreeLayout.RECIPE_ICON_SIZE) / 2;
            boolean drewIcon = iconRenderer != null && iconRenderer.draw(
                    gfx, node.step.recipeId(), rx, ry, PlanTreeLayout.RECIPE_ICON_SIZE);
            if (!drewIcon) {
                PlanUiDraw.slot(gfx, rx, ry, PlanTreeLayout.RECIPE_ICON_SIZE, PlanTreeLayout.RECIPE_ICON_SIZE);
            }
            if (marketRecipe) {
                gfx.drawString(font, "M", rx + 3, ry + 2, Color.TEXT.value(), true);
            }
        }

        // Recessed 20×20 dark item slot
        int iconX = box.itemCenterX() - PlanTreeLayout.ITEM_ICON_SIZE / 2;
        int slotRim = !labeled && directMissing ? Color.ERROR.value()
                : inspected ? Color.ACCENT.value() : 0;
        PlanUiDraw.slot(gfx, iconX - 2, iconY - 2, PlanTreeLayout.ITEM_ICON_SIZE + 4,
                PlanTreeLayout.ITEM_ICON_SIZE + 4, slotRim);

        ItemStack stack = resolveDisplayStack(node, iconX, iconY, gfx);
        if (!stack.isEmpty()) {
            InkFluidRenderer.render(gfx, stack, iconX, iconY);
        }
        if (node.lockedMaterial != null) {
            drawMaterialLock(gfx, iconX + PlanTreeLayout.ITEM_ICON_SIZE - 5, iconY - 1);
        }

        if (node.referenceOnly) drawReferenceBadge(gfx, x + 2, y + 2);
        if (node.limited) gfx.fill(x + w - 5, y + 3, x + w - 2, y + 6, Color.WARNING.value());
        if (node.viewTruncated) gfx.fill(x + w - 5, y + h - 6, x + w - 2, y + h - 3, Color.WARNING.value());

        String count = InkFluidRenderer.compactQuantity(stack, node.displayAmount());
        int cy = box.bottom() + 2;
        int veilLeft = x;
        int veilRight = x + w;

        if (labeled) {
            int textX = iconX + PlanTreeLayout.ITEM_ICON_SIZE + PlanTreeLayout.NODE_PADDING;
            int rightLimit = x + w - 5;
            int textW = Math.max(12, rightLimit - textX);

            // 第一行：物品名称（清爽常规字）+ 右对齐加粗数量
            Component qtyComp = Component.literal(count).withStyle(ChatFormatting.BOLD);
            int qtyW = font.width(qtyComp);
            int nameMaxW = Math.max(10, textW - qtyW - 4);
            String name = ellipsize(node.displayStack.getHoverName().getString(), nameMaxW);
            int nameCol = dimmed ? Color.MUTED.value() : Color.TEXT.value();
            int qtyCol = dimmed ? Color.MUTED.value()
                    : (directMissing ? Color.ERROR.value() : Color.TEXT.value());
            gfx.drawString(font, name, textX, y + 6, nameCol, false);
            gfx.drawString(font, qtyComp, rightLimit - qtyW, y + 6, qtyCol, false);

            // 第二行：真实工作方块名（或缺失数）+ 严格在卡片内部右对齐的状态微标（绝不溢出外框）
            int badgeRight = rightLimit;
            int row2Y = y + 22;
            if (!node.warnings.isEmpty() || node.prerequisiteBlocked) {
                badgeRight = drawInlineTag(gfx, "!", node.prerequisiteBlocked ? Color.ERROR.value() : Color.WARNING.value(),
                        textX, row2Y, badgeRight);
            } else if (!node.hints.isEmpty()) {
                badgeRight = drawInlineTag(gfx, "i", Color.REFERENCE.value(), textX, row2Y, badgeRight);
            }
            if (hasAlternatives) {
                String routeLbl = Component.translatable("rsi.plan.workspace.tree_route_tag").getString();
                badgeRight = drawInlineTag(gfx, routeLbl, Color.WARNING.value(), textX, row2Y, badgeRight);
            }

            int subMaxW = Math.max(10, badgeRight - textX);
            if (node.step == null && node.missingCount > 0) {
                int errCol = dimmed ? Color.MUTED.value() : Color.ERROR.value();
                int stockCol = dimmed ? Color.MUTED.value() : Color.TEXT.value();
                drawSublineParts(gfx, textX, row2Y, subMaxW,
                        Component.translatable("rsi.plan.workspace.short_missing").getString() + " ", errCol, false,
                        plainQty(stack, node.missingCount), errCol, true,
                        " · " + Component.translatable("rsi.plan.workspace.label_stock").getString() + " ", Color.MUTED.value(), false,
                        plainQty(stack, node.available), stockCol, true);
            } else if (node.step == null) {
                int stockCol = dimmed ? Color.MUTED.value() : Color.TEXT.value();
                drawSublineParts(gfx, textX, row2Y, subMaxW,
                        Component.translatable("rsi.plan.workspace.label_stock").getString() + " ", Color.MUTED.value(), false,
                        plainQty(stack, node.available), stockCol, true,
                        null, 0, false, null, 0, false);
            } else {
                String station = resolveWorkstationName(node.step);
                gfx.drawString(font, ellipsize(station, subMaxW), textX, row2Y,
                        node.prerequisiteBlocked ? Color.ERROR.value() : Color.MUTED.value(), false);
            }
        } else {
            // 紧凑原料叶：内部右上角极简提示点 + 槽位正下方清晰小胶囊数量
            if (!node.warnings.isEmpty() || node.prerequisiteBlocked) {
                gfx.fill(x + w - 5, y + 2, x + w - 2, y + 5,
                        node.prerequisiteBlocked ? Color.ERROR.value() : Color.WARNING.value());
            } else if (!node.hints.isEmpty()) {
                gfx.fill(x + w - 5, y + 2, x + w - 2, y + 5, Color.REFERENCE.value());
            }
            String pillText = directMissing
                    ? "-" + plainQty(stack, node.missingCount > 0 ? node.missingCount : node.displayAmount())
                    : count;
            Component pillComp = directMissing
                    ? Component.literal(pillText).withStyle(ChatFormatting.BOLD)
                    : Component.literal(pillText);
            int pillW = font.width(pillComp) + 6;
            int pillH = font.lineHeight + 2;
            int px = box.itemCenterX() - pillW / 2;
            veilLeft = Math.min(veilLeft, px);
            veilRight = Math.max(veilRight, px + pillW);
            int pillBg = directMissing ? Color.ERROR_SURFACE.value()
                    : (lightTheme ? Color.PANEL.value() : Color.SURFACE.value());
            int pillBorder = directMissing ? Color.ERROR.value() : Color.BORDER.value();
            PlanUiDraw.framed(gfx, px, cy, pillW, pillH, 0, pillBg, pillBorder);
            gfx.drawString(font, pillComp, px + 3, PlanUiDraw.textCenterY(font, cy, pillH),
                    directMissing ? Color.ERROR.value() : Color.TEXT.value(), false);
            cy += pillH + 1;
        }

        if (!labeled && node.step != null && node.step.modType() != null) {
            String label = ellipsize(resolveWorkstationName(node.step), w + 16);
            int mnw = font.width(label);
            gfx.drawString(font, label, box.centerX() - mnw / 2, cy + 1, Color.MUTED.value(), false);
            cy += font.lineHeight + 2;
        }

        // 底部居中折叠按钮绘制在压暗幕布之前，避免 z=220 幕布在半透压暗时截断按钮上半部
        boolean hasFold = !node.children.isEmpty() && node.depth != 0;
        if (hasFold) {
            drawFoldIndicator(gfx, box.connectorX(), box.bottom() + 1, node.expanded);
        }

        // 严格贴合卡片本体 + 折叠钮突出下半部（9×6）绘制半透压暗幕布，避免卡片下方空白画布出现一整条白底
        if (dimmed) {
            int cardBottom = labeled ? box.bottom() : cy;
            drawDimVeil(gfx, veilLeft, y, veilRight - veilLeft, cardBottom - y,
                    hasFold, box.connectorX(), cardBottom, box.bottom() + 6);
        }
    }

    /** 缩放 < 65% 自动切换极简图标 LOD：高对比度状态框 + 深凹槽位 + 底部数量角标 + 可换路角点。 */
    private void drawIconLodNode(GuiGraphics gfx, PlanTreeLayout.Box box, SelectedPath path,
                                 boolean hovered, boolean hasAlternatives, boolean dimmed) {
        PlanTreeNode node = box.node();
        int size = PlanTreeLayout.ICON_LOD_SIZE;
        int sx = box.connectorX() - size / 2;
        int sy = box.y() + (box.h() - size) / 2;
        boolean inspected = node == inspectedNode;
        boolean isSelected = path.isDirty() && hasAlternatives && path.isSelected(node.key);
        boolean directMissing = node.missingCount > 0 || node.prerequisiteBlocked;
        boolean missingBranch = isOnMissingChain(node);
        boolean lightTheme = PlanUiDraw.isLight(Color.PANEL.value());
        int borderColor = inspected ? Color.ACCENT.value()
                : borderColor(node, hovered, isSelected, missingBranch);
        int fill = fillTopColor(node, inspected, hovered, missingBranch, lightTheme);

        gfx.drawManaged(() -> {
            PlanUiDraw.card(gfx, sx, sy, size, size, fill, borderColor, 0);
            if (inspected || missingBranch) {
                int ring = inspected ? Color.ACCENT.value() : Color.ERROR.value();
                gfx.fill(sx + 1, sy + 1, sx + size - 1, sy + 2, ring);
                gfx.fill(sx + 1, sy + size - 2, sx + size - 1, sy + size - 1, ring);
                gfx.fill(sx + 1, sy + 1, sx + 2, sy + size - 1, ring);
                gfx.fill(sx + size - 2, sy + 1, sx + size - 1, sy + size - 1, ring);
            }
            PlanUiDraw.slot(gfx, sx + 6, sy + 6, 22, 22);
        });
        int iconX = sx + 9;
        int iconY = sy + 9;
        ItemStack stack = resolveDisplayStack(node, iconX, iconY, gfx);
        if (!stack.isEmpty()) {
            InkFluidRenderer.render(gfx, stack, iconX, iconY);
        }
        if (node.lockedMaterial != null) {
            drawMaterialLock(gfx, iconX + PlanTreeLayout.ITEM_ICON_SIZE - 5, iconY - 1);
        }
        if (node.referenceOnly) drawReferenceBadge(gfx, sx + 2, sy + 2);
        String badge = directMissing
                ? "-" + plainQty(stack, node.missingCount > 0 ? node.missingCount : node.displayAmount())
                : InkFluidRenderer.compactQuantity(stack, node.displayAmount());
        int bw = font.width(badge) + 4;
        int bx = sx + size - bw - 1;
        int by = sy + size - 10;
        if (gfx.pose() != null) {
            gfx.pose().pushPose();
            gfx.pose().translate(0, 0, 200);
            gfx.fill(bx, by, bx + bw, by + 9, 0xC810141C);
            gfx.drawString(font, badge, bx + 2, by + 1, directMissing ? 0xFFFDA4AF : 0xFFFFFFFF, false);
            gfx.pose().popPose();
        }
        if (hasAlternatives) {
            gfx.fill(sx + size - 6, sy + 2, sx + size - 2, sy + 6, Color.WARNING.value());
        }
        boolean hasFold = !node.children.isEmpty() && node.depth != 0;
        if (hasFold) {
            drawFoldIndicator(gfx, sx + size / 2, sy + size + 1, node.expanded);
        }
        if (dimmed) {
            drawDimVeil(gfx, sx, sy, size, size, hasFold, sx + size / 2, sy + size, sy + size + 6);
        }
    }

    private void drawDimVeil(GuiGraphics gfx, int x, int y, int w, int h,
                             boolean hasFold, int foldCx, int foldTopY, int foldBottomY) {
        int veilColor = PlanUiDraw.withAlpha(Color.BACKGROUND.value(), gfx.pose() == null ? 0xBA : 0xBC);
        if (gfx.pose() == null) {
            gfx.fill(x, y, x + w, y + h, veilColor);
            if (hasFold && foldBottomY > foldTopY) {
                gfx.fill(foldCx - 4, foldTopY, foldCx + 5, foldBottomY, veilColor);
            }
            return;
        }
        gfx.flush();
        gfx.pose().pushPose();
        gfx.pose().translate(0, 0, 220);
        try {
            gfx.fill(x, y, x + w, y + h, veilColor);
            if (hasFold && foldBottomY > foldTopY) {
                gfx.fill(foldCx - 4, foldTopY, foldCx + 5, foldBottomY, veilColor);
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
                : PlanRenderEngine.formatMachineLabel(step);
    }

    private void drawSublineParts(GuiGraphics gfx, int x, int y, int maxWidth,
                                  @Nullable String t1, int c1, boolean b1,
                                  @Nullable String t2, int c2, boolean b2,
                                  @Nullable String t3, int c3, boolean b3,
                                  @Nullable String t4, int c4, boolean b4) {
        String[] texts = {t1, t2, t3, t4};
        int[] colors = {c1, c2, c3, c4};
        boolean[] bolds = {b1, b2, b3, b4};
        int curX = x;
        int limit = x + maxWidth;
        for (int i = 0; i < texts.length; i++) {
            String t = texts[i];
            if (t == null || t.isEmpty()) continue;
            int remain = limit - curX;
            if (remain <= 4) break;
            Component full = bolds[i] ? Component.literal(t).withStyle(ChatFormatting.BOLD) : Component.literal(t);
            int w = font.width(full);
            if (w <= remain) {
                gfx.drawString(font, full, curX, y, colors[i], false);
                curX += w;
            } else {
                String fit = ellipsize(t, remain);
                Component clipped = bolds[i] ? Component.literal(fit).withStyle(ChatFormatting.BOLD) : Component.literal(fit);
                gfx.drawString(font, clipped, curX, y, colors[i], false);
                break;
            }
        }
    }

    private String ellipsize(String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) return "";
        if (font.width(text) <= maxWidth) return text;
        int ellipsisW = font.width("…");
        if (maxWidth <= ellipsisW) return font.plainSubstrByWidth(text, maxWidth);
        return font.plainSubstrByWidth(text, maxWidth - ellipsisW) + "…";
    }

    private static String plainQty(ItemStack stack, long amount) {
        String num = PlanRenderEngine.formatCompact(amount);
        return InkFluidSupport.isToken(stack) ? num + " mB" : num;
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

    // ── Border & fill colors ───────────────────────────────────────

    private int borderColor(PlanTreeNode node, boolean hovered, boolean isSelected, boolean missingBranch) {
        if (hovered) return Color.ACTIVE_BORDER.value();
        if (node.prerequisiteBlocked || node.missingCount > 0) return Color.ERROR.value();
        if (missingBranch) return PlanUiDraw.blend(Color.BORDER.value(), Color.ERROR.value(), 0.58f);
        if (!node.warnings.isEmpty()) return Color.WARNING.value();
        if (isSelected) return Color.ACCENT.value();
        return Color.NODE_BORDER.value();
    }

    private int fillTopColor(PlanTreeNode node, boolean inspected, boolean hovered,
                             boolean missingBranch, boolean lightTheme) {
        if (inspected) {
            return PlanUiDraw.blend(Color.SELECTED.value(), Color.ACCENT.value(), lightTheme ? 0.14f : 0.20f);
        }
        if (hovered) return Color.HOVER.value();
        int base = node.isLeaf() ? (lightTheme ? Color.PANEL.value() : Color.LEAF.value())
                : node.depth == 0 ? (lightTheme ? Color.PANEL.value() : Color.ROOT.value())
                : (lightTheme ? Color.PANEL.value() : Color.STEP.value());
        if (missingBranch) {
            return PlanUiDraw.blend(base, Color.ERROR.value(), node.missingCount > 0 ? 0.14f : 0.08f);
        }
        return base;
    }

    // ── Helpers ────────────────────────────────────────────────────

    private static void drawFoldIndicator(GuiGraphics gfx, int cx, int cy, boolean expanded) {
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

    private static void drawCarouselIndicator(GuiGraphics gfx, int iconX, int iconY, int optionCount) {
        int dots = Math.min(optionCount, 5);
        int barY = iconY + PlanTreeLayout.ITEM_ICON_SIZE;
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
