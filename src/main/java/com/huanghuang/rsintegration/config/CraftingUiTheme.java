package com.huanghuang.rsintegration.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import net.minecraftforge.common.ForgeConfigSpec;

import javax.annotation.Nullable;
import java.util.Locale;
import java.util.Objects;

/** 合成计划、合成树与控制中心共用一套本地主题；默认使用石英终端，预设不改写玩家的自定义色值。 */
public enum CraftingUiTheme {
    // ── 第 1 页：明亮工业终端、经典质感与透光霜玻 ───────────────────────────────
    QUARTZ(new Palette(
            0xFFF6F6F8, 0xFFE2E3EB, 0xFFF0F0F4, 0xFFDADBE4, 0xFFE2E2EB, 0xFFCECEDF, 0xFF8B8FA4,
            0xFF54536E, 0xFF30313F, 0xFF5C5F72, 0xFF9497A8, 0xFFD6D6E0,
            0xFF355F43, 0xFF77501A, 0xFF9C3E42, 0xFF415E87, 0xFF7E5095)),
    VANILLA(new Palette(
            0xFFD8D8D8, 0xFFB0B0B0, 0xFFC6C6C6, 0xFFD2D2D2, 0xFFDFDFDF, 0xFFBCCBB6, 0xFF555555,
            0xFF285431, 0xFF1F1F1F, 0xFF4A4A4A, 0xFF7A7A7A, 0xFF3E6947,
            0xFF19522B, 0xFF663E00, 0xFF8A1E24, 0xFF1D426E, 0xFF5A2F6E),
            true, false, false, Decoration.NONE),
    PARCHMENT(new Palette(
            0xFFFBF6EC, 0xFFE4D7BE, 0xFFF4ECDC, 0xFFE9DEC8, 0xFFDFD1B5, 0xFFD9C49F, 0xFF967F5E,
            0xFF6E431B, 0xFF2E2318, 0xFF5A4937, 0xFF918069, 0xFF6E431B,
            0xFF225C3C, 0xFF7A4B0A, 0xFF9C2C32, 0xFF26527E, 0xFF693B7E)),
    ARCTIC_BLUEPRINT(new Palette(
            0xFFF2F7FB, 0xFFD2E0EC, 0xFFE6EFF6, 0xFFDCE8F2, 0xFFCDDDE9, 0xFFBDD4E6, 0xFF7893A8,
            0xFF1A4F73, 0xFF1B2B38, 0xFF445B6E, 0xFF8498A8, 0xFF1A4F73,
            0xFF1D5E41, 0xFF784B0E, 0xFF9E2B38, 0xFF215285, 0xFF653E85)),
    CELADON(new Palette(
            0xFFF2F7F4, 0xFFD3E2D9, 0xFFE6F0EA, 0xFFDCE9E1, 0xFFCDE0D4, 0xFFBDD7C8, 0xFF7B9887,
            0xFF1E5A42, 0xFF1B2D24, 0xFF445D50, 0xFF83998D, 0xFF1E5A42,
            0xFF1B5E3A, 0xFF784D0C, 0xFF9C2E3A, 0xFF235480, 0xFF663E82)),
    SAKURA_PORCELAIN(new Palette(
            0xFFFAF4F5, 0xFFE4D4D9, 0xFFF3E9EC, 0xFFECE0E4, 0xFFE1CFD5, 0xFFD9BFC8, 0xFFA4828E,
            0xFF7A2A46, 0xFF332028, 0xFF614752, 0xFF9B838D, 0xFF7A2A46,
            0xFF235D41, 0xFF7A4C0E, 0xFF9E2538, 0xFF2A5282, 0xFF6E3B84)),
    FROSTED_GLASS(new Palette(
            0x52EAF3FA, 0x34CBE0EC, 0x62F0F7FC, 0x7EEAF3FA, 0x98D8EAF5, 0xB2C2DDF0, 0x96607D8F,
            0xFF144259, 0xFF11232E, 0xFF2D4756, 0xFF5D7685, 0xDC1C516B,
            0xFF165238, 0xFF6B4208, 0xFF8F2032, 0xFF1B4778, 0xFF5B347A),
            false, true, true, Decoration.NONE),
    CUSTOM(null),

    // ── 第 2 页：深色工程控制台、材质工坊与氛围美学 ──────────────────────────────
    OBSIDIAN(new Palette(
            0xFF1D222B, 0xFF0F1319, 0xFF161B23, 0xFF212834, 0xFF2B3444, 0xFF21374A, 0xFF3E4B5E,
            0xFF6AC8E8, 0xFFECF1F7, 0xFF9BA9BC, 0xFF627083, 0xFF226685,
            0xFF6EE09F, 0xFFF2C96B, 0xFFF58B94, 0xFF7CC0F8, 0xFFC9A4F5)),
    MIDNIGHT_CAD(new Palette(
            0xFF172133, 0xFF0B1220, 0xFF121B2B, 0xFF1B2840, 0xFF243554, 0xFF1E3B63, 0xFF3A5076,
            0xFF7EC2FF, 0xFFEAF2FF, 0xFF93ACD0, 0xFF5B7194, 0xFF245C99,
            0xFF6EE0A8, 0xFFF2CA70, 0xFFF58E9A, 0xFF8CC8FF, 0xFFCBA8FA)),
    EMERALD_PINE(new Palette(
            0xFF16231D, 0xFF0B1410, 0xFF111D17, 0xFF1B2C24, 0xFF243B30, 0xFF1E3E2F, 0xFF395747,
            0xFF73DEA2, 0xFFE8F4ED, 0xFF95B4A3, 0xFF5C7868, 0xFF236647,
            0xFF7EE6A8, 0xFFF0CC72, 0xFFF29296, 0xFF82C4EC, 0xFFC8A8F0)),
    BRASS_WORKS(new Palette(
            0xFF261E16, 0xFF140F0B, 0xFF1E1711, 0xFF2F241A, 0xFF3D2F21, 0xFF45341E, 0xFF735A3C,
            0xFFECC26B, 0xFFF6ECDC, 0xFFC2AE8E, 0xFF827057, 0xFF78541F,
            0xFF8CD99B, 0xFFF4C86A, 0xFFF29688, 0xFF92C4E8, 0xFFD2AAE6),
            false, false, false, Decoration.BRASS_RIVETS),
    FORGE_BASALT(new Palette(
            0xFF241D1B, 0xFF120E0D, 0xFF1B1615, 0xFF2B2220, 0xFF382C29, 0xFF452D24, 0xFF6B534B,
            0xFFF3A26D, 0xFFF8EEE8, 0xFFC2ABA0, 0xFF836E65, 0xFF8C4422,
            0xFF82DB9C, 0xFFF5C96C, 0xFFF78E8E, 0xFF8CC4F0, 0xFFD4A8EC)),
    ARCANE_CODEX(new Palette(
            0xFF211829, 0xFF110B17, 0xFF1A1221, 0xFF2A1E35, 0xFF372845, 0xFF3E2A52, 0xFF6A5280,
            0xFFE9C77A, 0xFFF4EEF9, 0xFFBCACC9, 0xFF7D6C8C, 0xFF5E3A7A,
            0xFF82DFA8, 0xFFF4CB74, 0xFFF593AC, 0xFF9BC6FA, 0xFFDAAEF5),
            false, false, false, Decoration.RUNE_SIGIL),
    DEEP_COSMOS(new Palette(
            0xFF12182B, 0xFF080C18, 0xFF0D1323, 0xFF18213A, 0xFF212E4F, 0xFF25345E, 0xFF425482,
            0xFF94C5FF, 0xFFECF2FF, 0xFF9BAED4, 0xFF607299, 0xFF2F4E8A,
            0xFF7BE0B8, 0xFFF2CE7A, 0xFFF593B0, 0xFF9EC2FF, 0xFFD2AEFA),
            false, false, false, Decoration.STARFIELD),
    SMOKED_GLASS(new Palette(
            0x5C0D1520, 0x38080E16, 0x6C121C29, 0x86192636, 0xA024364B, 0xB622415C, 0x965A748A,
            0xFF8CE0F5, 0xFFF2F8FC, 0xFFB0C5D6, 0xFF72899C, 0xDC225B73,
            0xFF7CE6AB, 0xFFF4D078, 0xFFFF98A6, 0xFF90CAFC, 0xFFD5B0FA),
            false, true, true, Decoration.NONE);

    private static ForgeConfigSpec.EnumValue<CraftingUiTheme> config;
    public enum Scope { TREE, MONITOR }
    public enum Decoration { NONE, RUNE_SIGIL, STARFIELD, BRASS_RIVETS }

    private final boolean vanillaEdges;
    private final boolean glass;
    private final boolean frostBlur;
    private final Decoration decoration;
    private final boolean lightTheme;
    private final int[] treeColors;
    private final int[] craftingColors;

    CraftingUiTheme(Palette palette) {
        this(palette, false, false, false, Decoration.NONE);
    }

    CraftingUiTheme(Palette palette, boolean vanillaEdges, boolean glass, boolean frostBlur, Decoration decoration) {
        this.vanillaEdges = vanillaEdges;
        this.glass = glass;
        this.frostBlur = frostBlur;
        this.decoration = decoration;
        this.lightTheme = palette != null && isLightColor(palette.panel);
        // 预先展开完整色板，绘制每个节点和材料格时只做数组查询。
        this.treeColors = new int[PlanUiConfig.Color.values().length];
        this.craftingColors = new int[CraftingUiColors.values().length];
        if (palette != null) {
            for (PlanUiConfig.Color color : PlanUiConfig.Color.values()) {
                treeColors[color.ordinal()] = palette.treeColor(color, lightTheme);
            }
            for (CraftingUiColors color : CraftingUiColors.values()) {
                craftingColors[color.ordinal()] = palette.craftingColor(color, vanillaEdges, lightTheme);
            }
        }
        // 玻璃主题保持线条与投影通透，同时确保文字与主按钮具备清晰对比度。
        if (glass && palette != null) {
            treeColors[PlanUiConfig.Color.SHADOW.ordinal()] = 0x18000000;
            treeColors[PlanUiConfig.Color.GRID.ordinal()] = withAlpha(palette.border, 0x26);
            treeColors[PlanUiConfig.Color.NODE_BORDER.ordinal()] = lightTheme
                    ? withAlpha(0xFFFFFFFF, 0xA8)
                    : withAlpha(0xFFC2E4FF, 0x62);
            treeColors[PlanUiConfig.Color.TEXT_BACKDROP.ordinal()] = withAlpha(palette.background, 0xB8);
            craftingColors[CraftingUiColors.PANEL_SHADOW.ordinal()] = 0x1A000000;
            craftingColors[CraftingUiColors.GRID_LINE.ordinal()] = withAlpha(palette.border, 0x2C);
            craftingColors[CraftingUiColors.HIGHLIGHT.ordinal()] = lightTheme
                    ? withAlpha(0xFFFFFFFF, 0x8C)
                    : withAlpha(0xFFC2E4FF, 0x4C);
        }
        // 完整保留石英终端的标志性亮白机壳、灰紫槽位与深色按钮文字，作为默认配色。
        if (name().equals("QUARTZ")) {
            treeColors[PlanUiConfig.Color.FRAME.ordinal()] = 0xFFF6F6F8;
            treeColors[PlanUiConfig.Color.GRID.ordinal()] = 0xFFCFD0DA;
            treeColors[PlanUiConfig.Color.NODE_BORDER.ordinal()] = palette.border;
            treeColors[PlanUiConfig.Color.CONNECTOR.ordinal()] = 0xFF7C7F98;
            treeColors[PlanUiConfig.Color.PRIMARY.ordinal()] = blend(palette.surface, palette.accent, 20);
            treeColors[PlanUiConfig.Color.SHADOW.ordinal()] = 0x50000000;
            craftingColors[CraftingUiColors.BUTTON_TEXT.ordinal()] = palette.text;
            craftingColors[CraftingUiColors.HIGHLIGHT.ordinal()] = 0xFFFFFFFF;
            craftingColors[CraftingUiColors.PANEL_TOP_EDGE.ordinal()] = 0xFFFFFFFF;
            craftingColors[CraftingUiColors.PANEL_LEFT_EDGE.ordinal()] = 0xFFFFFFFF;
            craftingColors[CraftingUiColors.EDGE_SHADOW.ordinal()] = 0xFF9294A8;
            craftingColors[CraftingUiColors.GRID_LINE.ordinal()] = 0xFFCACBD7;
            craftingColors[CraftingUiColors.INPUT.ordinal()] = 0xFFD0D1DF;
            craftingColors[CraftingUiColors.PANEL_SHADOW.ordinal()] = 0x18000000;
        }
    }

    static void define(ForgeConfigSpec.Builder builder) {
        config = builder.comment("界面主题（默认 QUARTZ：石英终端）",
                        "统一应用于合成计划、合成树、计划列表、运行监控与绑定机器界面，无需重启。",
                        "明亮与经典：QUARTZ（石英终端·默认）、VANILLA（原版石板）、PARCHMENT（羊皮卷轴）、",
                        "  ARCTIC_BLUEPRINT（极地蓝图）、CELADON（青瓷工坊）、SAKURA_PORCELAIN（绯樱瓷韵）、",
                        "  FROSTED_GLASS（霜雾玻璃）、CUSTOM（自定义配色，使用下方颜色和 plan_ui.toml）。",
                        "深色与氛围：OBSIDIAN（黑曜终端）、MIDNIGHT_CAD（深海蓝图）、EMERALD_PINE（幽林翠松）、",
                        "  BRASS_WORKS（机械黄铜）、FORGE_BASALT（熔炉玄武）、ARCANE_CODEX（星月秘典）、",
                        "  DEEP_COSMOS（沉星深空）、SMOKED_GLASS（熏黑玻璃）。",
                        "预设模式下暂不使用自定义颜色；切回 CUSTOM 即可恢复，布局不受影响。")
                .defineEnum("theme", QUARTZ);
    }

    public static CraftingUiTheme current() {
        if (config == null || !RSIntegrationConfig.CLIENT_SPEC.isLoaded()) return QUARTZ;
        return config.get();
    }

    public static CraftingUiTheme current(Scope scope) {
        return current();
    }

    static boolean migrateLegacyTheme(CommentedConfig data) {
        boolean hasTreeTheme = data.contains("craftingUi.treeTheme");
        boolean hasVersion = data.contains("craftingUi.themeSchema");
        Object saved = data.get("craftingUi.theme");
        CraftingUiTheme theme = readTheme(saved);
        if (theme == null && hasTreeTheme) theme = readTheme(data.get("craftingUi.treeTheme"));
        if (!hasTreeTheme && !hasVersion
                && (theme == null || saved == theme || theme.name().equalsIgnoreCase(String.valueOf(saved)))) {
            return false;
        }
        data.set("craftingUi.theme", (theme == null ? QUARTZ : theme).name());
        data.remove("craftingUi.treeTheme");
        data.remove("craftingUi.themeSchema");
        return true;
    }

    @Nullable
    private static CraftingUiTheme readTheme(@Nullable Object value) {
        if (value instanceof CraftingUiTheme theme) return theme;
        if (!(value instanceof String text)) return null;
        return switch (text.toUpperCase(Locale.ROOT)) {
            case "FOREST" -> EMERALD_PINE;
            case "OCEAN" -> ARCTIC_BLUEPRINT;
            case "AMETHYST" -> SAKURA_PORCELAIN;
            case "WARM_PAPER" -> PARCHMENT;
            case "BRASS" -> BRASS_WORKS;
            case "ARCANE" -> ARCANE_CODEX;
            case "ROSE" -> SAKURA_PORCELAIN;
            case "EMBER" -> FORGE_BASALT;
            case "GRAPHITE" -> OBSIDIAN;
            case "BLACK_GLASS" -> SMOKED_GLASS;
            case "DEEP_SPACE" -> DEEP_COSMOS;
            default -> {
                CraftingUiTheme match = null;
                for (CraftingUiTheme theme : values()) {
                    if (theme.name().equalsIgnoreCase(text)) {
                        match = theme;
                        break;
                    }
                }
                yield match;
            }
        };
    }

    public boolean isGlass() { return glass; }
    public boolean isLightGlass() { return glass && lightTheme; }
    public boolean isDarkGlass() { return glass && !lightTheme; }
    public boolean usesFrostBlur() { return frostBlur; }
    public boolean usesVanillaEdges() { return vanillaEdges; }
    public Decoration decoration() { return decoration; }

    public int swatch() { return this == CUSTOM ? 0xFFE7C88E : treeColors[PlanUiConfig.Color.SURFACE.ordinal()] | 0xFF000000; }
    public int swatchAccent() { return this == CUSTOM ? 0xFF8861BA : treeColors[PlanUiConfig.Color.ACCENT.ordinal()]; }

    public CraftingUiTheme next() {
        CraftingUiTheme[] themes = values();
        return themes[(ordinal() + 1) % themes.length];
    }

    public CraftingUiTheme previous() {
        CraftingUiTheme[] themes = values();
        return themes[(ordinal() + themes.length - 1) % themes.length];
    }

    /** 界面快捷切换立即保存；失败时恢复原主题，不修改任何自定义色值。 */
    public static boolean select(CraftingUiTheme theme) {
        Objects.requireNonNull(theme, "主题不能为空");
        if (config == null || !RSIntegrationConfig.CLIENT_SPEC.isLoaded()) return false;
        CraftingUiTheme previous = config.get();
        if (previous == theme) return true;
        config.set(theme);
        try {
            RSIntegrationConfig.saveClientConfig();
        } catch (RuntimeException failure) {
            config.set(previous);
            throw failure;
        }
        return true;
    }

    public static boolean select(Scope scope, CraftingUiTheme theme) {
        Objects.requireNonNull(scope, "界面不能为空");
        return select(theme);
    }

    int treeColor(PlanUiConfig.Color color) { return treeColors[color.ordinal()]; }
    int craftingColor(CraftingUiColors color) { return craftingColors[color.ordinal()]; }

    private record Palette(int frame, int background, int panel, int surface, int hover, int selected, int border,
                           int accent, int text, int muted, int disabled, int primary,
                           int success, int warning, int danger, int reference, int stopping) {
        int treeColor(PlanUiConfig.Color color, boolean light) {
            return switch (color) {
                case FRAME -> frame;
                case BACKGROUND -> background;
                case PANEL, HEADER -> panel;
                case SURFACE, ROOT, STEP, BUTTON -> surface;
                case LEAF -> blend(background, surface, 72);
                case HOVER -> hover;
                case SELECTED -> selected;
                case BORDER -> border;
                case ACCENT, PRIMARY_BORDER -> accent;
                case TEXT -> text;
                case MUTED -> muted;
                case DISABLED -> disabled;
                case READY -> success;
                case WARNING -> warning;
                case ERROR -> danger;
                case ERROR_SURFACE -> blend(surface, danger, light ? 12 : 18);
                case CONNECTOR -> blend(border, accent, 55);
                case CONNECTOR_PENDING -> blend(background, muted, 55);
                case REFERENCE -> reference;
                case REFERENCE_OVERLAY -> withAlpha(background, 0x33);
                case SHADOW -> light ? 0x1C000000 : 0x50000000;
                case TEXT_BACKDROP -> withAlpha(background, 0xE0);
                case HOVER_OVERLAY -> withAlpha(accent, 0x2E);
                case NODE_BORDER -> light ? border : blend(border, accent, 22);
                case ACTIVE_BORDER -> blend(border, accent, 65);
                case WARNING_SURFACE -> blend(surface, warning, light ? 12 : 16);
                case WARNING_BORDER -> blend(border, warning, 55);
                case PRIMARY -> primary;
                case GRID -> blend(background, border, light ? 28 : 34);
            };
        }

        int craftingColor(CraftingUiColors color, boolean vanillaEdges, boolean light) {
            return switch (color) {
                case PANEL -> panel;
                case CANVAS, MATERIAL_STORED -> background;
                case BORDER, SCROLLBAR_DISABLED_BORDER -> border;
                case TEXT -> text;
                case MUTED, HINT -> muted;
                case ACCENT -> accent;
                case SUCCESS -> success;
                case WARNING -> warning;
                case DANGER -> danger;
                case HIGHLIGHT, PANEL_TOP_EDGE, PANEL_LEFT_EDGE -> vanillaEdges
                        ? 0xFFFFFFFF
                        : (light ? blend(panel, 0xFFFFFFFF, 68) : blend(surface, accent, 18));
                case GRID_LINE -> blend(background, border, light ? 36 : 48);
                case PANEL_SHADOW -> light ? 0x1C000000 : 0x50000000;
                case EDGE_SHADOW -> light ? blend(border, background, 25) : background;
                case ICON_PAPER, MONITOR_ICON_PAPER, ROW -> surface;
                case INPUT -> light ? blend(background, surface, 45) : blend(background, surface, 65);
                case BUTTON -> primary;
                case BUTTON_HOVER, BUTTON_PRIMARY_HOVER -> blend(primary, 0xFFFFFFFF, 12);
                case BUTTON_DISABLED -> blend(panel, border, 35);
                case BUTTON_TEXT -> isLightColor(primary) ? text : 0xFFF7F7FA;
                case SIDE_BUTTON_HOVER, ROW_HOVER -> hover;
                case SELECTED_ROW -> selected;
                case SCROLLBAR -> blend(border, accent, 32);
                case SCROLLBAR_HOVER -> blend(border, accent, 62);
                case SCROLLBAR_DISABLED -> blend(panel, border, 35);
                case SCROLLBAR_GRIP -> isLightColor(blend(border, accent, 32)) ? text : 0xFFF2F6FA;
                case SCROLLBAR_DISABLED_GRIP -> disabled;
                case MATERIAL_RUNNING -> blend(background, reference, 30);
                case MATERIAL_SCHEDULED -> blend(background, warning, 30);
                case MATERIAL_BLOCKED -> blend(background, danger, 30);
                case MATERIAL_STOPPING -> blend(background, stopping, 30);
                case MATERIAL_COMPLETED -> blend(background, success, 30);
            };
        }
    }

    private static boolean isLightColor(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return (r * 299 + g * 587 + b * 114) / 1000 > 138;
    }

    private static int withAlpha(int color, int alpha) { return color & 0x00FFFFFF | alpha << 24; }

    private static int blend(int base, int tint, int percent) {
        int inverse = 100 - percent;
        int red = ((base >>> 16 & 255) * inverse + (tint >>> 16 & 255) * percent) / 100;
        int green = ((base >>> 8 & 255) * inverse + (tint >>> 8 & 255) * percent) / 100;
        int blue = ((base & 255) * inverse + (tint & 255) * percent) / 100;
        int alpha = ((base >>> 24) * inverse + (tint >>> 24) * percent) / 100;
        return alpha << 24 | red << 16 | green << 8 | blue;
    }
}
