package com.huanghuang.rsintegration.config;

import net.minecraftforge.common.ForgeConfigSpec;

import java.util.Objects;

/** 合成界面共用的客户端配色；不加载客户端渲染类，服务端也能安全注册配置。 */
public enum CraftingUiColors {
    PANEL("panel", "#D0CFD6", "面板背景"),
    CANVAS("canvas", "#A1A5BB", "内容区域背景"),
    BORDER("border", "#666B82", "边框"),
    TEXT("text", "#292832", "正文文字"),
    MUTED("muted", "#464550", "次要文字"),
    HINT("hint", "#83869B", "提示文字"),
    ACCENT("accent", "#706E88", "强调色与主按钮"),
    SUCCESS("success", "#29795D", "成功文字"),
    WARNING("warning", "#9A6725", "警告文字"),
    DANGER("danger", "#A44D53", "错误与取消文字"),
    HIGHLIGHT("highlight", "#F0F0F5", "高亮边缘"),
    GRID_LINE("gridLine", "#CFD0DC", "网格分隔线"),
    PANEL_SHADOW("panelShadow", "#50000000", "面板投影"),
    PANEL_TOP_EDGE("panelTopEdge", "#F1F1F5", "面板顶部亮边"),
    PANEL_LEFT_EDGE("panelLeftEdge", "#E5E6ED", "面板左侧亮边"),
    EDGE_SHADOW("edgeShadow", "#9294A5", "按钮底部与右侧暗边"),
    ICON_PAPER("iconPaper", "#F6FAFC", "计划图标底色"),
    MONITOR_ICON_PAPER("monitorIconPaper", "#ECEAF1", "监控器计划图标底色"),
    BUTTON("button", "#A6ABC0", "普通按钮背景"),
    BUTTON_HOVER("buttonHover", "#B8BDCF", "普通按钮悬停背景"),
    BUTTON_PRIMARY_HOVER("buttonPrimaryHover", "#777E9C", "主按钮悬停背景"),
    BUTTON_DISABLED("buttonDisabled", "#B9BCCB", "禁用按钮背景"),
    BUTTON_TEXT("buttonText", "#F7F7FA", "按钮文字"),
    SIDE_BUTTON_HOVER("sideButtonHover", "#E4E2EB", "侧栏按钮悬停背景"),
    ROW("row", "#FFFFFF", "列表卡片与输入框背景"),
    ROW_HOVER("rowHover", "#E6F3F8", "计划卡片悬停背景"),
    SELECTED_ROW("selectedRow", "#B8DCF2", "监控器选中任务背景"),
    INPUT("input", "#DFE1EA", "监控器搜索框背景"),
    SCROLLBAR("scrollbar", "#9CA1BA", "滚动条滑块"),
    SCROLLBAR_HOVER("scrollbarHover", "#BBC0D5", "滚动条滑块悬停"),
    SCROLLBAR_DISABLED("scrollbarDisabled", "#B3B5C4", "无滚动内容时的滑块"),
    SCROLLBAR_DISABLED_BORDER("scrollbarDisabledBorder", "#858798", "禁用滑块边框"),
    SCROLLBAR_GRIP("scrollbarGrip", "#5E6279", "滑块握柄"),
    SCROLLBAR_DISABLED_GRIP("scrollbarDisabledGrip", "#8D90A2", "禁用滑块握柄"),
    MATERIAL_STORED("materialStored", "#A1A5BB", "材料状态：已有库存"),
    MATERIAL_RUNNING("materialRunning", "#88B0AD", "材料状态：正在合成"),
    MATERIAL_SCHEDULED("materialScheduled", "#C3B887", "材料状态：等待合成"),
    MATERIAL_BLOCKED("materialBlocked", "#C6929B", "材料状态：缺料或阻塞"),
    MATERIAL_STOPPING("materialStopping", "#B3A0C4", "材料状态：正在停止"),
    MATERIAL_COMPLETED("materialCompleted", "#A4B89A", "材料状态：已完成");

    private final String key;
    private final String defaultValue;
    private final String description;
    private final int defaultArgb;
    private ForgeConfigSpec.ConfigValue<String> config;
    String displayLabel() { return description; }
    ForgeConfigSpec.ConfigValue<String> setting() { return config; }
    private volatile Resolved resolved;

    CraftingUiColors(String key, String defaultValue, String description) {
        this.key = key;
        this.defaultValue = defaultValue;
        this.description = description;
        this.defaultArgb = parse(defaultValue);
        this.resolved = new Resolved(defaultValue, defaultArgb);
    }

    static void define(ForgeConfigSpec.Builder builder) {
        builder.comment("合成界面配色",
                        "计划列表、计划材料格、合成监控器和共用控件的本地配色。",
                        "使用引号包围的 #RRGGBB 或 #AARRGGBB；AA 为透明度，FF 不透明，00 全透明。",
                        "配置重新加载后生效；可在游戏内客户端配置界面修改并应用。",
                        "theme 为 CUSTOM 时使用以下颜色，所有合成与控制中心界面共用同一套主题。")
                .push("craftingUi");
        CraftingUiTheme.define(builder);
        for (CraftingUiColors color : values()) {
            color.config = builder.comment(color.description,
                            "格式：#RRGGBB 或 #AARRGGBB。默认：" + color.defaultValue)
                    .define(color.key, color.defaultValue, CraftingUiColors::isValid);
        }
        builder.pop();
    }

    public int defaultArgb() { return defaultArgb; }

    private static final int[][] THEME_TABLE = buildThemeTable();

    private static int[][] buildThemeTable() {
        CraftingUiTheme[] themes = CraftingUiTheme.values();
        CraftingUiColors[] colors = values();
        int[][] table = new int[themes.length][colors.length];
        for (CraftingUiTheme theme : themes) {
            CraftingUiTheme.Palette p = theme.palette();
            if (p == null) continue;
            int[] row = table[theme.ordinal()];
            boolean light = theme.isLightTheme();
            boolean vanillaEdges = theme.usesVanillaEdges();
            for (CraftingUiColors c : colors) {
                row[c.ordinal()] = resolvePaletteColor(p, c, vanillaEdges, light);
            }
            if (theme.isGlass()) {
                row[PANEL_SHADOW.ordinal()] = 0x1A000000;
                row[GRID_LINE.ordinal()] = CraftingUiTheme.withAlpha(p.border(), 0x2C);
                row[HIGHLIGHT.ordinal()] = light
                        ? CraftingUiTheme.withAlpha(0xFFFFFFFF, 0x8C)
                        : CraftingUiTheme.withAlpha(0xFFC2E4FF, 0x4C);
            }
            if (theme == CraftingUiTheme.MOONLIGHT) row[BUTTON_TEXT.ordinal()] = 0xFF181628;
            if (theme == CraftingUiTheme.QUARTZ) {
                row[BUTTON_TEXT.ordinal()] = p.text();
                row[HIGHLIGHT.ordinal()] = 0xFFFFFFFF;
                row[PANEL_TOP_EDGE.ordinal()] = 0xFFFFFFFF;
                row[PANEL_LEFT_EDGE.ordinal()] = 0xFFFFFFFF;
                row[EDGE_SHADOW.ordinal()] = 0xFF9294A8;
                row[GRID_LINE.ordinal()] = 0xFFCACBD7;
                row[INPUT.ordinal()] = 0xFFD0D1DF;
                row[PANEL_SHADOW.ordinal()] = 0x18000000;
            }
        }
        return table;
    }

    private static int resolvePaletteColor(CraftingUiTheme.Palette p, CraftingUiColors color,
                                           boolean vanillaEdges, boolean light) {
        return switch (color) {
            case PANEL -> p.panel();
            case CANVAS, MATERIAL_STORED -> p.background();
            case BORDER, SCROLLBAR_DISABLED_BORDER -> p.border();
            case TEXT -> p.text();
            case MUTED, HINT -> p.muted();
            case ACCENT -> p.accent();
            case SUCCESS -> p.success();
            case WARNING -> p.warning();
            case DANGER -> p.danger();
            case HIGHLIGHT, PANEL_TOP_EDGE, PANEL_LEFT_EDGE -> vanillaEdges
                    ? 0xFFFFFFFF
                    : (light ? CraftingUiTheme.blend(p.panel(), 0xFFFFFFFF, 68) : CraftingUiTheme.blend(p.surface(), p.accent(), 18));
            case GRID_LINE -> CraftingUiTheme.blend(p.background(), p.border(), light ? 36 : 48);
            case PANEL_SHADOW -> light ? 0x1C000000 : 0x30000000;
            case EDGE_SHADOW -> light ? CraftingUiTheme.blend(p.border(), p.background(), 25) : p.background();
            case ICON_PAPER, MONITOR_ICON_PAPER, ROW -> p.surface();
            case INPUT -> light ? CraftingUiTheme.blend(p.background(), p.surface(), 45) : CraftingUiTheme.blend(p.background(), p.surface(), 65);
            case BUTTON -> p.primary();
            case BUTTON_HOVER, BUTTON_PRIMARY_HOVER -> CraftingUiTheme.blend(p.primary(), 0xFFFFFFFF, 12);
            case BUTTON_DISABLED -> CraftingUiTheme.blend(p.panel(), p.border(), 35);
            case BUTTON_TEXT -> CraftingUiTheme.isLightColor(p.primary()) ? p.text() : 0xFFF7F7FA;
            case SIDE_BUTTON_HOVER, ROW_HOVER -> p.hover();
            case SELECTED_ROW -> p.selected();
            case SCROLLBAR -> CraftingUiTheme.blend(p.border(), p.accent(), 32);
            case SCROLLBAR_HOVER -> CraftingUiTheme.blend(p.border(), p.accent(), 62);
            case SCROLLBAR_DISABLED -> CraftingUiTheme.blend(p.panel(), p.border(), 35);
            case SCROLLBAR_GRIP -> CraftingUiTheme.isLightColor(CraftingUiTheme.blend(p.border(), p.accent(), 32)) ? p.text() : 0xFFF2F6FA;
            case SCROLLBAR_DISABLED_GRIP -> p.disabled();
            case MATERIAL_RUNNING -> CraftingUiTheme.blend(p.background(), p.reference(), 30);
            case MATERIAL_SCHEDULED -> CraftingUiTheme.blend(p.background(), p.warning(), 30);
            case MATERIAL_BLOCKED -> CraftingUiTheme.blend(p.background(), p.danger(), 30);
            case MATERIAL_STOPPING -> CraftingUiTheme.blend(p.background(), p.stopping(), 30);
            case MATERIAL_COMPLETED -> CraftingUiTheme.blend(p.background(), p.success(), 30);
        };
    }

    public int argb(CraftingUiTheme theme) {
        return theme == null || theme == CraftingUiTheme.CUSTOM
                ? defaultArgb : THEME_TABLE[theme.ordinal()][ordinal()];
    }

    public int argb() {
        CraftingUiTheme theme = CraftingUiTheme.current();
        if (theme != CraftingUiTheme.CUSTOM) return THEME_TABLE[theme.ordinal()][ordinal()];
        if (PalettePreview.active()) return PalettePreview.shared(ordinal());
        if (config == null || !CraftingUiTheme.isClientLoaded()) return defaultArgb;
        String value = config.get();
        Resolved current = resolved;
        if (Objects.equals(current.value(), value)) return current.argb();
        int argb;
        try {
            argb = parse(value);
        } catch (IllegalArgumentException invalid) {
            argb = defaultArgb;
        }
        // 仅在配置值改变时解析，逐格绘制不重复解析字符串。
        resolved = new Resolved(value, argb);
        return argb;
    }

    /** 深色预设的强调文字用亮色，主按钮用深色以保证白色按钮文字清晰。 */
    public static int primaryButtonArgb() {
        return CraftingUiTheme.current() == CraftingUiTheme.CUSTOM ? ACCENT.argb() : BUTTON.argb();
    }

    static boolean isValid(Object value) {
        if (!(value instanceof String text)) return false;
        try {
            parse(text);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static int parse(String value) {
        if (value == null) throw new IllegalArgumentException("颜色不能为空");
        String text = value.trim();
        if (!text.matches("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")) {
            throw new IllegalArgumentException("颜色必须使用 #RRGGBB 或 #AARRGGBB");
        }
        int color = (int) Long.parseLong(text.substring(1), 16);
        return text.length() == 7 ? 0xFF000000 | color : color;
    }

    private record Resolved(String value, int argb) {}
}
