package com.huanghuang.rsintegration.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import net.minecraftforge.common.ForgeConfigSpec;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/** 合成计划、合成树与控制中心共用一套本地主题；默认使用原版像素，预设不改写玩家的自定义色值。 */
public enum CraftingUiTheme {
    // ── 第 1 页：明亮工业终端、经典质感与透光霜玻 ───────────────────────────────
    QUARTZ(new Palette(
            0xFFF6F6F8, 0xFFE2E3EB, 0xFFF0F0F4, 0xFFDADBE4, 0xFFE2E2EB, 0xFFCECEDF, 0xFF8B8FA4,
            0xFF52516B, 0xFF30313F, 0xFF515465, 0xFF6D6F7C, 0xFFD6D6E0,
            0xFF335C40, 0xFF734D19, 0xFF8D383B, 0xFF3B567C, 0xFF6B447F)),
    VANILLA(new Palette(
            0xFFD8D8D8, 0xFFB8B8B8, 0xFFC6C6C6, 0xFFD2D2D2, 0xFFDFDFDF, 0xFFF0F0F0, 0xFF555555,
            0xFF303030, 0xFF1F1F1F, 0xFF484848, 0xFF626262, 0xFF515151,
            0xFF184523, 0xFF663E00, 0xFF8A1E24, 0xFF1D426E, 0xFF5A2F6E),
            true, false, false, Decoration.NONE),
    PARCHMENT(new Palette(
            0xFFFBF6EC, 0xFFE4D7BE, 0xFFF4ECDC, 0xFFE9DEC8, 0xFFDFD1B5, 0xFFD9C49F, 0xFF967F5E,
            0xFF6E431B, 0xFF2E2318, 0xFF5A4937, 0xFF786A57, 0xFF6E431B,
            0xFF225C3C, 0xFF764809, 0xFF972A30, 0xFF26527E, 0xFF693B7E)),
    ARCTIC_BLUEPRINT(new Palette(
            0xFFF2F7FB, 0xFFD2E0EC, 0xFFE6EFF6, 0xFFDCE8F2, 0xFFCDDDE9, 0xFFBDD4E6, 0xFF7893A8,
            0xFF1A4F73, 0xFF1B2B38, 0xFF445B6E, 0xFF667683, 0xFF1A4F73,
            0xFF1D5E41, 0xFF784B0E, 0xFF9E2B38, 0xFF215285, 0xFF653E85)),
    CELADON(new Palette(
            0xFFF2F7F4, 0xFFD3E2D9, 0xFFE6F0EA, 0xFFDCE9E1, 0xFFCDE0D4, 0xFFBDD7C8, 0xFF7B9887,
            0xFF1E5A42, 0xFF1B2D24, 0xFF445D50, 0xFF67786F, 0xFF1E5A42,
            0xFF1B5E3A, 0xFF784D0C, 0xFF9C2E3A, 0xFF235480, 0xFF663E82)),
    SAKURA_PORCELAIN(new Palette(
            0xFFFAF4F5, 0xFFE4D4D9, 0xFFF3E9EC, 0xFFECE0E4, 0xFFE1CFD5, 0xFFD9BFC8, 0xFFA4828E,
            0xFF7A2A46, 0xFF332028, 0xFF614752, 0xFF7A676F, 0xFF7A2A46,
            0xFF225B3F, 0xFF73480D, 0xFF9A2436, 0xFF2A5282, 0xFF6E3B84)),
    FROSTED_GLASS(new Palette(
            0x70EAF3FA, 0x70CBE0EC, 0x80F0F7FC, 0x98EAF3FA, 0xA8D8EAF5, 0xBCC2DDF0, 0x96607D8F,
            0xFF144259, 0xFF11232E, 0xFF2D4756, 0xFF5D7685, 0xDC1C516B,
            0xFF165238, 0xFF6B4208, 0xFF8F2032, 0xFF1B4778, 0xFF5B347A),
            false, true, true, Decoration.NONE),
    CUSTOM(null),

    // ── 第 2 页：深色工程控制台、材质工坊与氛围美学 ──────────────────────────────
    OBSIDIAN(new Palette(
            0xFF1D222B, 0xFF0F1319, 0xFF161B23, 0xFF212834, 0xFF2B3444, 0xFF21374A, 0xFF3E4B5E,
            0xFF6AC8E8, 0xFFECF1F7, 0xFFA1AFC0, 0xFF828E9D, 0xFF226685,
            0xFF6EE09F, 0xFFF2C96B, 0xFFF5919A, 0xFF7CC0F8, 0xFFC9A4F5)),
    MIDNIGHT_CAD(new Palette(
            0xFF172133, 0xFF0B1220, 0xFF121B2B, 0xFF1B2840, 0xFF243554, 0xFF1E3B63, 0xFF3A5076,
            0xFF7EC2FF, 0xFFEAF2FF, 0xFF97AFD1, 0xFF7D8EAA, 0xFF245C99,
            0xFF6EE0A8, 0xFFF2CA70, 0xFFF5929E, 0xFF8CC8FF, 0xFFCBA8FA)),
    EMERALD_PINE(new Palette(
            0xFF16231D, 0xFF0B1410, 0xFF111D17, 0xFF1B2C24, 0xFF243B30, 0xFF1E3E2F, 0xFF395747,
            0xFF73DEA2, 0xFFE8F4ED, 0xFF98B6A5, 0xFF7E9487, 0xFF236647,
            0xFF7EE6A8, 0xFFF0CC72, 0xFFF2969A, 0xFF82C4EC, 0xFFC8A8F0)),
    BRASS_WORKS(new Palette(
            0xFF261E16, 0xFF140F0B, 0xFF1E1711, 0xFF2F241A, 0xFF3D2F21, 0xFF45341E, 0xFF735A3C,
            0xFFECC26B, 0xFFF6ECDC, 0xFFC2AE8E, 0xFF998B76, 0xFF78541F,
            0xFF8CD99B, 0xFFF4C86A, 0xFFF29688, 0xFF92C4E8, 0xFFD2AAE6),
            false, false, false, Decoration.BRASS_RIVETS),
    FORGE_BASALT(new Palette(
            0xFF241D1B, 0xFF120E0D, 0xFF1B1615, 0xFF2B2220, 0xFF382C29, 0xFF452D24, 0xFF6B534B,
            0xFFF3A26D, 0xFFF8EEE8, 0xFFC2ABA0, 0xFF98867F, 0xFF8C4422,
            0xFF82DB9C, 0xFFF5C96C, 0xFFF78E8E, 0xFF8CC4F0, 0xFFD4A8EC)),
    ARCANE_CODEX(new Palette(
            0xFF211829, 0xFF110B17, 0xFF1A1221, 0xFF2A1E35, 0xFF372845, 0xFF3E2A52, 0xFF6A5280,
            0xFFE9C77A, 0xFFF4EEF9, 0xFFBCACC9, 0xFF91839E, 0xFF5E3A7A,
            0xFF82DFA8, 0xFFF4CB74, 0xFFF593AC, 0xFF9BC6FA, 0xFFDAAEF5),
            false, false, false, Decoration.RUNE_SIGIL),
    DEEP_COSMOS(new Palette(
            0xFF12182B, 0xFF080C18, 0xFF0D1323, 0xFF18213A, 0xFF212E4F, 0xFF25345E, 0xFF425482,
            0xFF94C5FF, 0xFFECF2FF, 0xFF9BAED4, 0xFF7988A9, 0xFF2F4E8A,
            0xFF7BE0B8, 0xFFF2CE7A, 0xFFF593B0, 0xFF9EC2FF, 0xFFD2AEFA),
            false, false, false, Decoration.STARFIELD),
    SMOKED_GLASS(new Palette(
            0x700D1520, 0x70080E16, 0x80121C29, 0x98192636, 0xA824364B, 0xBC22415C, 0x965A748A,
            0xFF8CE0F5, 0xFFF2F8FC, 0xFFB0C5D6, 0xFF798EA0, 0xDC225B73,
            0xFF7CE6AB, 0xFFF4D078, 0xFFFF98A6, 0xFF90CAFC, 0xFFD5B0FA),
            false, true, true, Decoration.NONE),
    CLASSIC(new Palette(
            0xFFC6C6C6, 0xFFBCBCBC, 0xFFC6C6C6, 0xFFC6C6C6, 0xFFEAEAEA, 0xFFA8A8A8, 0xFF373737,
            0xFF202020, 0xFF252525, 0xFF3D3D3D, 0xFF565656, 0xFF606060,
            0xFF254328, 0xFF583500, 0xFF76191E, 0xFF1B3E68, 0xFF542C67),
            true, false, false, Decoration.NONE),
    MOONLIGHT(new Palette(
            0xFF191C2B, 0xFF121522, 0xFF191C2B, 0xFF242839, 0xFF30354B, 0xFF373450, 0xFF35394E,
            0xFFB6A2FF, 0xFFF0F1FF, 0xFFA7ADC4, 0xFF858CA5, 0xFFA78AFF,
            0xFF64DFBA, 0xFFF4C46F, 0xFFFF9687, 0xFFC4CCDF, 0xFFFF9687));

    private static ForgeConfigSpec.EnumValue<CraftingUiTheme> config;
    private static final ThreadLocal<CraftingUiTheme> RENDER_THEME = new ThreadLocal<>();
    private static final Map<Scope, ForgeConfigSpec.EnumValue<CraftingUiTheme>> SCOPED_CONFIGS =
            new EnumMap<>(Scope.class);
    private static volatile BooleanSupplier clientLoaded = () -> false;
    private static volatile Runnable clientSaver = () -> {};
    private static final List<Runnable> THEME_SAVED_LISTENERS = new CopyOnWriteArrayList<>();

    public enum Scope {
        TREE(null, null), MONITOR(null, null),
        APOTH_SPAWNER("apothSpawnerTheme", "神化刷怪笼升级弹窗独立主题（默认 QUARTZ）"),
        AETHERWORKS_ANVIL("aetherworksAnvilTheme", "天华砧配置弹窗独立主题（默认 QUARTZ）"),
        AUTO_EAT("autoEatTheme", "自动进食黑名单弹窗独立主题（默认 QUARTZ）");
        @Nullable private final String configKey;
        @Nullable private final String comment;
        Scope(@Nullable String configKey, @Nullable String comment) { this.configKey = configKey; this.comment = comment; }
        boolean isDedicated() { return configKey != null; }
    }
    public enum Decoration { NONE, RUNE_SIGIL, STARFIELD, BRASS_RIVETS }

    private final Palette palette;
    private final boolean vanillaEdges;
    private final boolean glass;
    private final boolean frostBlur;
    private final Decoration decoration;
    private final boolean lightTheme;

    static void attachClientConfig(BooleanSupplier loaded, Runnable saver) {
        if (loaded != null) clientLoaded = loaded;
        if (saver != null) clientSaver = saver;
    }

    static void saveClientColors() { clientSaver.run(); }

    public static void addThemeSavedListener(Runnable listener) {
        if (listener != null) THEME_SAVED_LISTENERS.add(listener);
    }

    static void notifyThemeSaved() {
        for (Runnable listener : THEME_SAVED_LISTENERS) listener.run();
    }

    static boolean isClientLoaded() {
        return clientLoaded.getAsBoolean();
    }

    CraftingUiTheme(Palette palette) {
        this(palette, false, false, false, Decoration.NONE);
    }

    CraftingUiTheme(Palette palette, boolean vanillaEdges, boolean glass, boolean frostBlur, Decoration decoration) {
        this.palette = palette;
        this.vanillaEdges = vanillaEdges;
        this.glass = glass;
        this.frostBlur = frostBlur;
        this.decoration = decoration;
        this.lightTheme = palette != null && isLightColor(palette.panel());
    }

    @Nullable
    Palette palette() { return palette; }

    public boolean isLightTheme() { return lightTheme; }

    static void define(ForgeConfigSpec.Builder builder) {
        config = builder.comment("核心界面主题（默认 CLASSIC：原版像素）",
                        "合成预览、控制中心、监控器和通用附加面板使用此主题。独立弹窗可单独选择。",
                        "明亮与经典：QUARTZ（石英终端）、VANILLA（原版石板）、CLASSIC（原版像素·默认）、PARCHMENT（羊皮卷轴）、",
                        "  ARCTIC_BLUEPRINT（极地蓝图）、CELADON（青瓷工坊）、SAKURA_PORCELAIN（绯樱瓷韵）、",
                        "  FROSTED_GLASS（霜雾玻璃）、CUSTOM（自定义配色，使用下方颜色和 plan_ui.toml）。",
                        "深色与氛围：MOONLIGHT（星月紫）、OBSIDIAN（黑曜终端）、MIDNIGHT_CAD（深海蓝图）、EMERALD_PINE（幽林翠松）、",
                        "  BRASS_WORKS（机械黄铜）、FORGE_BASALT（熔炉玄武）、ARCANE_CODEX（星月秘典）、",
                        "  DEEP_COSMOS（沉星深空）、SMOKED_GLASS（熏黑玻璃）。",
                        "独立弹窗可分别设置主题，预设模式下暂不使用自定义颜色；切回 CUSTOM 即可恢复。")
                .defineEnum("theme", CLASSIC);
        SCOPED_CONFIGS.clear();
        for (Scope scope : Scope.values()) if (scope.isDedicated())
            SCOPED_CONFIGS.put(scope, builder.comment(scope.comment).defineEnum(scope.configKey, QUARTZ));
    }

    /** 每轮绘制只读取一次配置，弹窗关闭后恢复外层配色。 */
    public static void withScope(@Nullable Scope scope, Runnable action) {
        current(scope).preview(action);
    }

    /** 临时预览主题，保留已保存的选择和外层作用域。 */
    public void preview(Runnable draw) {
        CraftingUiTheme previous = RENDER_THEME.get();
        RENDER_THEME.set(this);
        try {
            draw.run();
        } finally {
            if (previous == null) RENDER_THEME.remove();
            else RENDER_THEME.set(previous);
        }
    }

    public static CraftingUiTheme current() {
        if (PalettePreview.active()) return CUSTOM;
        CraftingUiTheme rendering = RENDER_THEME.get();
        if (rendering != null) return rendering;
        return config != null && isClientLoaded() ? config.get() : CLASSIC;
    }

    public static CraftingUiTheme current(Scope scope) {
        if (scope != null && scope.isDedicated()) {
            ForgeConfigSpec.EnumValue<CraftingUiTheme> scoped = SCOPED_CONFIGS.get(scope);
            return scoped != null && isClientLoaded() ? scoped.get() : QUARTZ;
        }
        return config != null && isClientLoaded() ? config.get() : CLASSIC;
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
        data.set("craftingUi.theme", (theme == null ? CLASSIC : theme).name());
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

    public int swatch() { return palette == null ? 0xFFE7C88E : palette.surface | 0xFF000000; }
    public int swatchAccent() { return palette == null ? 0xFF8861BA : palette.accent; }

    /** 主题轮盘中的不透明色带，与当前主题无关。 */
    public int swatch(int band) {
        if (palette == null) return switch (band) {
            case 0 -> 0xFF101320;
            case 1 -> 0xFF25293C;
            case 2 -> 0xFF383253;
            case 3 -> swatchAccent();
            default -> swatch();
        };
        return 0xFF000000 | switch (band) {
            case 0 -> palette.background;
            case 1 -> palette.surface;
            case 2 -> palette.selected;
            case 3 -> palette.accent;
            default -> palette.text;
        };
    }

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
        return selectTarget(config, theme);
    }

    public static boolean select(Scope scope, CraftingUiTheme theme) {
        Objects.requireNonNull(scope, "界面不能为空");
        return selectTarget(scope.isDedicated() ? SCOPED_CONFIGS.get(scope) : config, theme);
    }

    private static boolean selectTarget(@Nullable ForgeConfigSpec.EnumValue<CraftingUiTheme> target,
                                        CraftingUiTheme theme) {
        Objects.requireNonNull(theme, "主题不能为空");
        if (target == null || !isClientLoaded()) return false;
        CraftingUiTheme previous = target.get();
        if (previous == theme) return true;
        target.set(theme);
        try {
            clientSaver.run();
        } catch (RuntimeException failure) {
            target.set(previous);
            throw failure;
        }
        notifyThemeSaved();
        return true;
    }

    record Palette(int frame, int background, int panel, int surface, int hover, int selected, int border,
                   int accent, int text, int muted, int disabled, int primary,
                   int success, int warning, int danger, int reference, int stopping) {}

    public static boolean isLightColor(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return (r * 299 + g * 587 + b * 114) / 1000 > 138;
    }

    static int withAlpha(int color, int alpha) { return color & 0x00FFFFFF | alpha << 24; }

    public static int blend(int base, int tint, int percent) {
        int inverse = 100 - percent;
        int red = ((base >>> 16 & 255) * inverse + (tint >>> 16 & 255) * percent) / 100;
        int green = ((base >>> 8 & 255) * inverse + (tint >>> 8 & 255) * percent) / 100;
        int blue = ((base & 255) * inverse + (tint & 255) * percent) / 100;
        int alpha = ((base >>> 24) * inverse + (tint >>> 24) * percent) / 100;
        return alpha << 24 | red << 16 | green << 8 | blue;
    }
}
