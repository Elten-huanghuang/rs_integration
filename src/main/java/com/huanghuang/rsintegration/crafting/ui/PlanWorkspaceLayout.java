package com.huanghuang.rsintegration.crafting.ui;

/** Coordinates are Minecraft GUI units, never framebuffer pixels. */
public record PlanWorkspaceLayout(
        Rect frame, Rect header, Rect extensionBar, Rect toolbar, Rect content, Rect sourcesBar,
        Rect inspector, Rect inspectorBody, Rect footer, Rect quantity,
        Rect confirm, Rect cancel, boolean compact
) {
    public record Rect(int x, int y, int width, int height) {
        public int right() { return x + width; }
        public int bottom() { return y + height; }
        public boolean contains(double x, double y) {
            return x >= this.x && x < right() && y >= this.y && y < bottom();
        }
    }

    public Rect tree() { return content; }
    public int inspectorPadX() { return compact ? 5 : 9; }
    public boolean wrappedTools() { return toolbar.height() >= 36; }
    public boolean stackedQuantity() { return quantity.width() < 176; }

    public static PlanWorkspaceLayout create(int width, int height, boolean inspectorOpen, int preferredWidth) {
        return create(width, height, inspectorOpen, preferredWidth, 0);
    }

    public static PlanWorkspaceLayout create(int width, int height, boolean inspectorOpen, int preferredWidth,
                                             int extraSummaryHeight) {
        return arrange(width, height, preferredWidth, extraSummaryHeight, false, false);
    }

    public static PlanWorkspaceLayout arrange(int width, int height, int preferredWidth, int extraSummaryHeight,
                                              boolean maximized, boolean external) {
        return arrange(width, height, preferredWidth, extraSummaryHeight, maximized, external, false);
    }

    public static PlanWorkspaceLayout arrange(int width, int height, int preferredWidth, int extraSummaryHeight,
                                               boolean maximized, boolean external, boolean moonlight) {
        boolean compact = width < 720 || height < 360;
        boolean small = height < 300 || width < 440;
        int margin = maximized ? 0 : small ? 3 : compact ? 6 : Math.min(28, Math.min(width, height) / 35);
        boolean roomy = moonlight && width >= 530 && height >= 325;
        int mx = maximized || !roomy ? margin : Math.min(90, width / (compact ? 40 : 29));
        int my = maximized || !roomy ? margin : Math.min(64, height / (compact ? 29 : 19));
        Rect frame = new Rect(mx, my, Math.max(1, width - mx * 2), Math.max(1, height - my * 2));
        int inner = frame.width() - 2;
        Rect header = new Rect(frame.x() + 1, frame.y() + 1, inner, small ? 24 : compact ? 27 : 33);
        int top = header.bottom() + 1;
        int bottom = frame.bottom() - 1;
        int side = Math.min(Math.max(142, inner - 180), compact
                ? Math.max(144, Math.min(216, inner * 35 / 100))
                : Math.min(Math.max(218, Math.min(preferredWidth, 300)), inner * 32 / 100));
        if (roomy) {
            int preferred = Math.max(200, Math.min(300, preferredWidth));
            side = Math.min(preferred, Math.max(158, Math.round(inner * (compact ? .305f : .28f))));
        }
        Rect inspector = new Rect(header.right() - side, top, side, bottom - top);
        int pad = compact ? 5 : 9;
        int right = inspector.right() - pad;
        int x = inspector.x() + pad;
        int buttonH = small ? 18 : compact ? 20 : 24;
        int buttonY = bottom - pad - buttonH;
        int cancelW = compact ? 42 : 46;
        Rect cancel = new Rect(right - cancelW, buttonY, cancelW, buttonH);
        Rect confirm = new Rect(x, buttonY, cancel.x() - x - (compact ? 3 : 5), buttonH);
        int qtyH = external ? 0 : (right - x < 176 ? 55 : compact ? 38 : 44);
        int qtyY = buttonY - (external ? 0 : compact ? 4 : 7) - qtyH;
        Rect quantity = new Rect(x, qtyY, right - x, qtyH);
        Rect footer = new Rect(inspector.x(), qtyY - pad, side, bottom - qtyY + pad);
        Rect body = new Rect(inspector.x(), top, side, footer.y() - top);

        int gap = roomy ? (compact ? 8 : 12) : small ? 3 : compact ? 5 : 8;
        int left = header.x() + gap;
        int workW = inspector.x() - 1 - left - gap;
        int extH = extraSummaryHeight > 0 ? extraSummaryHeight + 4 : 0;
        Rect extension = new Rect(left, top + gap, workW, extH);
        int toolsH = workW < 325 ? 37 : compact ? 20 : 23;
        Rect toolbar = new Rect(left, extension.bottom() + (extH > 0 ? gap : 0), workW, toolsH);
        int settingsH = external ? 0 : roomy ? (compact ? 31 : 42) : small ? 23 : compact ? 27 : 33;
        Rect sources = new Rect(header.x(), bottom - settingsH, inspector.x() - header.x() - 1, settingsH);
        int contentY = toolbar.bottom() + gap;
        Rect content = new Rect(left, contentY, workW, Math.max(1, sources.y() - gap - contentY));
        return new PlanWorkspaceLayout(frame, header, extension, toolbar, content, sources,
                inspector, body, footer, quantity, confirm, cancel, compact);
    }
}
