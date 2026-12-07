package com.huanghuang.rsintegration.crafting.plan.client;

/**
 * 固定双栏零抖动布局（对齐 mc_ui.html）：
 * 单行顶栏 + 左侧自适应主工作区（物料总览 / 合成树 / 炼金台）+ 右侧固定宽操作/详情栏与底部锚定执行区。
 */
public record PlanWorkspaceLayout(
        Rect frame,
        Rect header,
        Rect extensionBar,
        Rect content,
        Rect inspector,
        Rect inspectorBody,
        Rect footer,
        Rect confirm,
        Rect cancel,
        boolean compact
) {
    public record Rect(int x, int y, int width, int height) {
        public int right() { return x + width; }
        public int bottom() { return y + height; }
        public boolean contains(double x, double y) {
            return x >= this.x && x < right() && y >= this.y && y < bottom();
        }
    }

    /** 合成树与物料总览共用同一左侧主工作区，切换视图或选中节点绝无布局抖动。 */
    public Rect tree() { return content; }

    /** 右侧栏与底部执行区共用的左右内边距，保证整列控件左右垂直基线完全对齐。 */
    public int inspectorPadX() { return compact ? 6 : 8; }

    public static PlanWorkspaceLayout create(int width, int height, boolean inspectorOpen, int preferredWidth) {
        return create(width, height, inspectorOpen, preferredWidth, 0);
    }

    static PlanWorkspaceLayout create(int width, int height, boolean inspectorOpen, int preferredWidth,
                                      int extraSummaryHeight) {
        boolean compact = width < 720 || height < 360;
        int margin = compact ? 5 : 10;
        int frameW = Math.max(1, width - margin * 2);
        int frameH = Math.max(1, height - margin * 2);
        Rect frame = new Rect(margin, margin, frameW, frameH);

        int headerH = compact ? 28 : 34;
        Rect header = new Rect(frame.x() + 1, frame.y() + 1, Math.max(1, frame.width() - 2), headerH);

        int bodyTop = header.bottom() + 1;
        int bodyH = Math.max(1, frame.bottom() - 1 - bodyTop);
        int innerW = Math.max(1, frame.width() - 2);

        // 右侧操作/详情栏永远固定宽度，绝不挤压左侧主视图
        int minLeftW = compact ? 180 : 280;
        int desiredRight = compact
                ? Math.min(212, Math.max(168, innerW * 34 / 100))
                : Math.min(Math.max(224, Math.min(preferredWidth, 286)), innerW * 31 / 100);
        int inspectorW = Math.max(140, Math.min(desiredRight, Math.max(140, innerW - minLeftW)));

        Rect inspector = new Rect(frame.right() - 1 - inspectorW, bodyTop, inspectorW, bodyH);
        int footerH = compact ? 42 : 46;
        Rect footer = new Rect(inspector.x(), inspector.bottom() - footerH, inspector.width(), footerH);
        Rect inspectorBody = new Rect(inspector.x(), inspector.y(), inspector.width(),
                Math.max(1, footer.y() - inspector.y()));

        int padX = compact ? 6 : 8;
        int btnH = compact ? 19 : 22;
        int btnY = footer.bottom() - btnH - (compact ? 5 : 6);
        int btnGap = 5;
        int cancelW = compact ? 38 : 48;
        Rect cancel = new Rect(footer.right() - padX - cancelW, btnY, cancelW, btnH);
        int confirmW = Math.max(44, cancel.x() - btnGap - (footer.x() + padX));
        Rect confirm = new Rect(footer.x() + padX, btnY, confirmW, btnH);

        int leftX = frame.x() + 1;
        int leftW = Math.max(1, inspector.x() - 1 - leftX);
        int pad = compact ? 5 : 8;
        int workW = Math.max(1, leftW - pad * 2);
        int extH = extraSummaryHeight > 0 ? extraSummaryHeight + 4 : 0;
        Rect extensionBar = new Rect(leftX + pad, bodyTop + pad, workW, extH);
        int contentTop = bodyTop + pad + (extH > 0 ? extH + 4 : 0);
        int contentH = Math.max(1, frame.bottom() - 1 - pad - contentTop);
        Rect content = new Rect(leftX + pad, contentTop, workW, contentH);

        return new PlanWorkspaceLayout(frame, header, extensionBar, content,
                inspector, inspectorBody, footer, confirm, cancel, compact);
    }
}
