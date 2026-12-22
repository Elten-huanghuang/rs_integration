package com.huanghuang.rsintegration.config;

import net.minecraftforge.common.ForgeConfigSpec;

import java.util.Locale;

/** 递归合成界面的本地显示设置，不参与服务端配置同步。 */
public final class PlanUiConfig {
    public enum Color {
        BACKGROUND("background", "树画布背景", 0xFF111E17),
        PANEL("panel", "侧栏背景", 0xFF17251E),
        SURFACE("surface", "卡片和输入框底色", 0xFF1B2D22),
        HOVER("hover", "鼠标悬停底色", 0xFF294332),
        SELECTED("selected", "选中卡片底色", 0xFF203D2B),
        BORDER("border", "普通边框", 0xFF314939),
        ACCENT("accent", "强调色和选中边框", 0xFF8BE3AC),
        TEXT("text", "主要文字", 0xFFE5EEE8),
        MUTED("muted", "次要文字", 0xFFA2B8AC),
        DISABLED("disabled", "禁用文字", 0xFF6D8375),
        READY("ready", "材料齐全和可执行", 0xFF86D6A2),
        WARNING("warning", "材料不足和提示", 0xFFE9C875),
        ERROR("error", "缺料和阻断条件", 0xFFEB9B92),
        ERROR_SURFACE("errorSurface", "阻断提示底色", 0xFF412C2D),
        CONNECTOR("connector", "树连线", 0xFF84C99B),
        CONNECTOR_PENDING("connectorPending", "等待重算时的连线", 0xFF567661),
        ROOT("root", "目标节点底色", 0xFF1B2D22),
        STEP("step", "制作步骤节点底色", 0xFF1B2D22),
        LEAF("leaf", "原材料节点底色", 0xFF1A2C21),
        REFERENCE("reference", "共享产出引用标记", 0xFF91BCD8),
        REFERENCE_OVERLAY("referenceOverlay", "引用节点遮罩", 0x33102018),
        SHADOW("shadow", "面板和节点阴影", 0xA0000000),
        TEXT_BACKDROP("textBackdrop", "浮动文字衬底", 0xB0102018),
        HOVER_OVERLAY("hoverOverlay", "物品槽悬停遮罩", 0x30FFFFFF),
        FRAME("frame", "整体窗体背景", 0xFF101B18),
        HEADER("header", "标题区背景", 0xFF18251F),
        BUTTON("button", "普通按钮底色", 0xFF1A2722),
        NODE_BORDER("nodeBorder", "节点边框", 0xFF4C6B55),
        ACTIVE_BORDER("activeBorder", "活动页签边框", 0xFF5B9C75),
        WARNING_SURFACE("warningSurface", "缺料卡片底色", 0xFF302B1E),
        WARNING_BORDER("warningBorder", "缺料卡片边框", 0xFF74643E),
        PRIMARY("primary", "主要操作按钮底色", 0xFF245E42),
        PRIMARY_BORDER("primaryBorder", "主要操作按钮边框", 0xFF8BE6B1),
        GRID("grid", "画布点阵", 0xFF25382B);

        private final String key;
        private final String label;
        private final int defaultColor;
        private ForgeConfigSpec.ConfigValue<String> config;
        String displayLabel() { return label; }
        ForgeConfigSpec.ConfigValue<String> setting() { return config; }
        private String cachedText;
        private int cachedColor;

        Color(String key, String label, int defaultColor) {
            this.key = key;
            this.label = label;
            this.defaultColor = defaultColor;
        }

        private static final int[][] THEME_TABLE = buildThemeTable();

        private static int[][] buildThemeTable() {
            CraftingUiTheme[] themes = CraftingUiTheme.values();
            Color[] colors = values();
            int[][] table = new int[themes.length][colors.length];
            for (CraftingUiTheme theme : themes) {
                CraftingUiTheme.Palette p = theme.palette();
                if (p == null) continue;
                int[] row = table[theme.ordinal()];
                boolean light = theme.isLightTheme();
                for (Color c : colors) {
                    row[c.ordinal()] = resolvePaletteColor(p, c, light);
                }
                if (theme.isGlass()) {
                    row[SHADOW.ordinal()] = 0x18000000;
                    row[GRID.ordinal()] = CraftingUiTheme.withAlpha(p.border(), 0x26);
                    row[NODE_BORDER.ordinal()] = light
                            ? CraftingUiTheme.withAlpha(0xFFFFFFFF, 0xA8)
                            : CraftingUiTheme.withAlpha(0xFFC2E4FF, 0x62);
                    row[TEXT_BACKDROP.ordinal()] = CraftingUiTheme.withAlpha(p.background(), 0xB8);
                }
                if (theme == CraftingUiTheme.MOONLIGHT) {
                    row[ROOT.ordinal()] = 0xFF403B60;
                    row[STEP.ordinal()] = 0xFF2A2B40;
                    row[LEAF.ordinal()] = p.surface();
                    row[CONNECTOR.ordinal()] = 0xFF626883;
                    row[CONNECTOR_PENDING.ordinal()] = 0xFF4F546B;
                    row[NODE_BORDER.ordinal()] = 0xFF45495E;
                    row[GRID.ordinal()] = 0xFF25293D;
                }
                if (theme == CraftingUiTheme.QUARTZ) {
                    row[FRAME.ordinal()] = 0xFFF6F6F8;
                    row[GRID.ordinal()] = 0xFFCFD0DA;
                    row[NODE_BORDER.ordinal()] = p.border();
                    row[CONNECTOR.ordinal()] = 0xFF7C7F98;
                    row[PRIMARY.ordinal()] = CraftingUiTheme.blend(p.surface(), p.accent(), 20);
                    row[SHADOW.ordinal()] = 0x1C000000;
                }
            }
            return table;
        }

        private static int resolvePaletteColor(CraftingUiTheme.Palette p, Color color, boolean light) {
            return switch (color) {
                case FRAME -> p.frame();
                case BACKGROUND -> p.background();
                case PANEL, HEADER -> p.panel();
                case SURFACE, ROOT, STEP, BUTTON -> p.surface();
                case LEAF -> CraftingUiTheme.blend(p.background(), p.surface(), 72);
                case HOVER -> p.hover();
                case SELECTED -> p.selected();
                case BORDER -> p.border();
                case ACCENT, PRIMARY_BORDER -> p.accent();
                case TEXT -> p.text();
                case MUTED -> p.muted();
                case DISABLED -> p.disabled();
                case READY -> p.success();
                case WARNING -> p.warning();
                case ERROR -> p.danger();
                case ERROR_SURFACE -> CraftingUiTheme.blend(p.surface(), p.danger(), light ? 12 : 18);
                case CONNECTOR -> CraftingUiTheme.blend(p.border(), p.accent(), 55);
                case CONNECTOR_PENDING -> CraftingUiTheme.blend(p.background(), p.muted(), 55);
                case REFERENCE -> p.reference();
                case REFERENCE_OVERLAY -> CraftingUiTheme.withAlpha(p.background(), 0x33);
                case SHADOW -> light ? 0x1C000000 : 0x30000000;
                case TEXT_BACKDROP -> CraftingUiTheme.withAlpha(p.background(), 0xE0);
                case HOVER_OVERLAY -> CraftingUiTheme.withAlpha(p.accent(), 0x2E);
                case NODE_BORDER -> light ? p.border() : CraftingUiTheme.blend(p.border(), p.accent(), 22);
                case ACTIVE_BORDER -> CraftingUiTheme.blend(p.border(), p.accent(), 65);
                case WARNING_SURFACE -> CraftingUiTheme.blend(p.surface(), p.warning(), light ? 12 : 16);
                case WARNING_BORDER -> CraftingUiTheme.blend(p.border(), p.warning(), 55);
                case PRIMARY -> p.primary();
                case GRID -> CraftingUiTheme.blend(p.background(), p.border(), light ? 28 : 34);
            };
        }

        public int value(CraftingUiTheme theme) {
            return theme == null || theme == CraftingUiTheme.CUSTOM
                    ? defaultColor : THEME_TABLE[theme.ordinal()][ordinal()];
        }

        public int value() {
            CraftingUiTheme theme = CraftingUiTheme.current();
            if (theme != CraftingUiTheme.CUSTOM) return THEME_TABLE[theme.ordinal()][ordinal()];
            if (PalettePreview.active()) return PalettePreview.plan(ordinal());
            String text = SPEC.isLoaded() ? config.get() : config.getDefault();
            if (!text.equals(cachedText)) {
                cachedColor = parseColor(text, defaultColor);
                cachedText = text;
            }
            return cachedColor;
        }

    }

    public static final ForgeConfigSpec SPEC;
    private static final ForgeConfigSpec.BooleanValue LAST_VIEW_MATERIALS;
    public static final ForgeConfigSpec.IntValue PANEL_WIDTH;
    public static final ForgeConfigSpec.IntValue LIST_ROW_HEIGHT;
    public static final ForgeConfigSpec.IntValue CONNECTOR_WIDTH;
    private static final ForgeConfigSpec.BooleanValue REDUCE_EFFECTS;
    private static final ForgeConfigSpec.BooleanValue SMOOTH_PREVIEW_FONT;
    public static final ForgeConfigSpec.BooleanValue SHOW_NODE_NAMES;
    public static final ForgeConfigSpec.BooleanValue SHOW_LEAF_NAMES;
    public static final ForgeConfigSpec.IntValue NODE_LABEL_WIDTH;
    public static final ForgeConfigSpec.IntValue MINIMAP_WIDTH;
    public static final ForgeConfigSpec.IntValue MINIMAP_HEIGHT;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
        builder.comment("递归合成树界面布局；尺寸使用 Minecraft GUI 像素。",
                "仅影响本机显示。修改并保存后可在重新打开界面时查看效果。")
                .push("layout");
        LAST_VIEW_MATERIALS = builder.comment("上次手动选择的页签：true 为物料总览，false 为合成树。")
                .define("lastViewMaterials", false);
        REDUCE_EFFECTS = builder.comment("简化合成预览和控制中心的装饰背景、阴影和过渡，保留字体、图标和全部交互。")
                .define("reducePreviewEffects", false);
        SMOOTH_PREVIEW_FONT = builder.comment("可选平滑字体。默认使用游戏字体，原版像素主题始终使用游戏字体。")
                .define("smoothPreviewFont", false);
        PANEL_WIDTH = builder.comment("右侧详情面板期望宽度；小屏幕自动收缩并为树保留空间。")
                .defineInRange("panelWidth", 270, 180, 480);
        LIST_ROW_HEIGHT = builder.comment("材料候选、材料清单和步骤列表的行高。")
                .defineInRange("listRowHeight", 28, 22, 40);
        CONNECTOR_WIDTH = builder.comment("树连线粗细。")
                .defineInRange("connectorWidth", 2, 1, 4);
        SHOW_NODE_NAMES = builder.comment("在树节点内显示物品名称和数量；关闭可恢复紧凑图标布局。")
                .define("showNodeNames", true);
        SHOW_LEAF_NAMES = builder.comment("标准视图中在原材料叶子上同样显示完整卡片；当空间不足时自动切换为图标视图。")
                .define("showLeafNames", true);
        NODE_LABEL_WIDTH = builder.comment("树节点文字区域宽度。")
                .defineInRange("nodeLabelWidth", 78, 60, 180);
        MINIMAP_WIDTH = builder.comment("右下缩略导航期望宽度；小窗口会自动缩小。")
                .defineInRange("minimapWidth", 160, 100, 300);
        MINIMAP_HEIGHT = builder.comment("右下缩略导航期望高度。")
                .defineInRange("minimapHeight", 100, 70, 200);
        builder.pop();
        builder.comment("颜色支持 #RRGGBB（不透明）或 #AARRGGBB（含透明度）。",
                "AA 为透明度：00 完全透明，FF 完全不透明。",
                "client.toml 的 craftingUi.theme 为 CUSTOM 时使用这些颜色；预设模式不改写这些值。")
                .push("colors");
        for (Color color : Color.values()) {
            color.config = builder.comment(color.label).define(color.key,
                    String.format(Locale.ROOT, "#%08X", color.defaultColor),
                    value -> value instanceof String text && isColor(text));
        }
        builder.pop();
        SPEC = builder.build();
    }

    private PlanUiConfig() {}

    public static boolean reduceEffects() {
        return SPEC.isLoaded() && REDUCE_EFFECTS.get();
    }

    public static boolean smoothPreviewFont() {
        return SPEC.isLoaded() && SMOOTH_PREVIEW_FONT.get();
    }

    public static int primaryText() {
        return CraftingUiTheme.isLightColor(Color.PRIMARY.value()) ? 0xFF181628 : 0xFFFFFFFF;
    }

    public static boolean renderingMoonlight() { return usesMoonlight(); }
    public static boolean usesMoonlight() { return CraftingUiTheme.current() == CraftingUiTheme.MOONLIGHT; }
    public static boolean usesCenterMoonlight() { return usesMoonlight(); }
    public static boolean usesMoonlight(CraftingUiTheme.Scope scope) { return CraftingUiTheme.current(scope) == CraftingUiTheme.MOONLIGHT; }

    public static void withScopedColors(CraftingUiTheme.Scope scope, Runnable draw) {
        CraftingUiTheme.withScope(scope, draw);
    }

    public static void withPreviewColors(Runnable draw) {
        withScopedColors(CraftingUiTheme.Scope.TREE, draw);
    }

    public static void withCenterColors(Runnable draw) {
        withScopedColors(CraftingUiTheme.Scope.MONITOR, draw);
    }

    public static boolean selectMoonlightFor(CraftingUiTheme.Scope scope) {
        return CraftingUiTheme.select(scope, CraftingUiTheme.MOONLIGHT);
    }

    public static boolean selectThemeFor(CraftingUiTheme.Scope scope, CraftingUiTheme theme) {
        return CraftingUiTheme.select(scope, theme);
    }

    public static boolean selectMoonlight() { return CraftingUiTheme.select(CraftingUiTheme.MOONLIGHT); }
    public static boolean selectCenterMoonlight() { return selectMoonlight(); }
    public static boolean selectSharedTheme(CraftingUiTheme theme) { return CraftingUiTheme.select(theme); }
    public static boolean selectCenterSharedTheme(CraftingUiTheme theme) { return selectSharedTheme(theme); }

    public static boolean lastViewMaterials() {
        return SPEC.isLoaded() ? LAST_VIEW_MATERIALS.get() : LAST_VIEW_MATERIALS.getDefault();
    }

    public static void rememberView(boolean materials) {
        if (SPEC.isLoaded() && LAST_VIEW_MATERIALS.get() != materials) {
            LAST_VIEW_MATERIALS.set(materials);
            SPEC.save();
        }
    }

    public static int panelWidth() { return SPEC.isLoaded() ? PANEL_WIDTH.get() : PANEL_WIDTH.getDefault(); }
    public static int rowHeight() { return SPEC.isLoaded() ? LIST_ROW_HEIGHT.get() : LIST_ROW_HEIGHT.getDefault(); }
    public static int connectorWidth() { return SPEC.isLoaded() ? CONNECTOR_WIDTH.get() : CONNECTOR_WIDTH.getDefault(); }
    public static int minimapWidth() { return SPEC.isLoaded() ? MINIMAP_WIDTH.get() : MINIMAP_WIDTH.getDefault(); }
    public static int minimapHeight() { return SPEC.isLoaded() ? MINIMAP_HEIGHT.get() : MINIMAP_HEIGHT.getDefault(); }
    public static boolean showNodeNames() { return SPEC.isLoaded() ? SHOW_NODE_NAMES.get() : SHOW_NODE_NAMES.getDefault(); }
    public static boolean showLeafNames() { return SPEC.isLoaded() ? SHOW_LEAF_NAMES.get() : SHOW_LEAF_NAMES.getDefault(); }
    public static int nodeLabelWidth() { return showNodeNames() ? SPEC.isLoaded() ? NODE_LABEL_WIDTH.get() : NODE_LABEL_WIDTH.getDefault() : 0; }

    public static boolean isColor(String text) {
        return text != null && text.matches("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?");
    }

    public static int parseColor(String text, int fallback) {
        if (!isColor(text)) return fallback;
        long value = Long.parseLong(text.substring(1), 16);
        return (int) (text.length() == 7 ? value | 0xFF000000L : value);
    }
}
