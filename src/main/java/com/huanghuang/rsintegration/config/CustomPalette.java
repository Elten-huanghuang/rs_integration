package com.huanghuang.rsintegration.config;

import net.minecraftforge.common.ForgeConfigSpec;
import com.mojang.logging.LogUtils;

import java.util.Locale;

/** 编辑两套调色板的副本，拖动和预览期间不写配置。 */
public final class CustomPalette {
    private static final CraftingUiColors[] SHARED = CraftingUiColors.values();
    private static final PlanUiConfig.Color[] PLAN = PlanUiConfig.Color.values();
    private final int[] colors = new int[SHARED.length + PLAN.length];
    private final PalettePreview preview = new PalettePreview(colors, SHARED.length);
    private final int[] original;

    public CustomPalette() {
        boolean client = CraftingUiTheme.isClientLoaded();
        boolean plan = PlanUiConfig.SPEC.isLoaded();
        for (int i = 0; i < size(); i++) {
            int fallback = preset(i, CraftingUiTheme.CUSTOM);
            colors[i] = (group(i) == 0 ? client : plan)
                    ? PlanUiConfig.parseColor(setting(i).get().trim(), fallback) : fallback;
        }
        original = colors.clone();
    }

    public int size() { return colors.length; }
    public int group(int i) { return i < SHARED.length ? 0 : 1; }
    public PlanUiConfig.Color planColor(int i) { return group(i) == 1 ? PLAN[i - SHARED.length] : null; }
    public String label(int i) { return group(i) == 0 ? SHARED[i].displayLabel() : PLAN[i - SHARED.length].displayLabel(); }
    public int color(int i) { return colors[i]; }
    public void set(int i, int argb) { colors[i] = argb; }
    public void reset(int i) { colors[i] = preset(i, CraftingUiTheme.CUSTOM); }
    public void resetAll() { for (int i = 0; i < size(); i++) reset(i); }
    public void cancel() { System.arraycopy(original, 0, colors, 0, size()); }
    public void preview(Runnable draw) { preview.render(draw); }

    public void load(CraftingUiTheme theme) {
        if (theme == CraftingUiTheme.CUSTOM) cancel();
        else for (int i = 0; i < size(); i++) colors[i] = preset(i, theme);
    }

    private int preset(int i, CraftingUiTheme theme) {
        return group(i) == 0 ? SHARED[i].argb(theme) : PLAN[i - SHARED.length].value(theme);
    }

    private ForgeConfigSpec.ConfigValue<String> setting(int i) {
        return group(i) == 0 ? SHARED[i].setting() : PLAN[i - SHARED.length].setting();
    }

    public boolean save() {
        return save(CraftingUiTheme.Scope.TREE);
    }

    public boolean save(CraftingUiTheme.Scope scope) {
        if (!CraftingUiTheme.isClientLoaded() || !PlanUiConfig.SPEC.isLoaded()) return false;
        String[] prior = new String[size()];
        boolean planChanged = false;
        try {
            boolean anyChanged = false;
            for (int i = 0; i < size(); i++) {
                if (original[i] == colors[i]) continue;
                anyChanged = true;
                prior[i] = setting(i).get();
                setting(i).set(String.format(Locale.ROOT, "#%08X", colors[i]));
                if (group(i) == 1) planChanged = true;
            }
            if (planChanged) PlanUiConfig.SPEC.save();
            if (CraftingUiTheme.current(scope) == CraftingUiTheme.CUSTOM) {
                CraftingUiTheme.saveClientColors();
                if (anyChanged) CraftingUiTheme.notifyThemeSaved();
            } else if (!CraftingUiTheme.select(scope, CraftingUiTheme.CUSTOM)) throw new IllegalStateException();
            System.arraycopy(colors, 0, original, 0, size());
            return true;
        } catch (RuntimeException failure) {
            for (int i = 0; i < size(); i++) if (prior[i] != null) setting(i).set(prior[i]);
            try {
                if (planChanged) PlanUiConfig.SPEC.save();
                CraftingUiTheme.saveClientColors();
            } catch (RuntimeException rollback) {
                failure.addSuppressed(rollback);
            }
            LogUtils.getLogger().error("Cannot save custom palette", failure);
            return false;
        }
    }
}
