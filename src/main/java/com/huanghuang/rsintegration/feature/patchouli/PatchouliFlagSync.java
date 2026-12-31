package com.huanghuang.rsintegration.feature.patchouli;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.feature.doll.LovinConfig;
import com.huanghuang.rsintegration.feature.doll.PhoebeJourney;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternConfigRevision;
import com.huanghuang.rsintegration.storage.disk.UnifiedDiskVisibility;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.fml.ModList;
import vazkii.patchouli.api.PatchouliAPI;

/** 将 RSI 关键配置开关同步至 Patchouli Config Flags，供《共振手札》条目动态显隐。 */
final class PatchouliFlagSync {
    private PatchouliFlagSync() {}

    static void syncAll() {
        var api = PatchouliAPI.get();
        if (api == null || api.isStub()) return;

        ModList mods = ModList.get();
        boolean hasRs = mods != null && mods.isLoaded(ModIds.REFINED_STORAGE);
        boolean hasBd = mods != null && mods.isLoaded(ModIds.BEYOND_DIMENSIONS);
        boolean hasGoety = mods != null && mods.isLoaded(ModIds.GOETY);
        boolean hasYuusha = mods != null && mods.isLoaded("yuusha");

        api.setConfigFlag(ResonanceJournalIds.FLAG_STORAGE_BACKENDS, hasRs || hasBd);
        api.setConfigFlag(ResonanceJournalIds.FLAG_UNIFIED_DISK, hasRs && UnifiedDiskVisibility.visible());
        // 样板选材、流体与外部供料、工具复用和同网取料说明共用原生预览开关，不依赖 JEI / EMI 按钮。
        boolean nativePattern = hasRs && PatternConfigRevision.enabled();
        api.setConfigFlag(ResonanceJournalIds.FLAG_NATIVE_PATTERN, nativePattern);
        api.setConfigFlag(ResonanceJournalIds.FLAG_GOETY_CAULDRON,
                hasGoety && RSIntegrationConfig.isGoetyCauldronEnabled());
        // 机械手选机、粉碎轮批量投料和动力合成器出料说明共用机械动力联动开关，无需开启原生样板。
        boolean createEnabled = mods != null && mods.isLoaded(ModIds.CREATE)
                && RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_CREATE);
        api.setConfigFlag(ResonanceJournalIds.FLAG_CREATE, createEnabled);
        // 绑定管理和同种机器的优先级说明共用机器绑定开关。
        api.setConfigFlag(ResonanceJournalIds.FLAG_BINDING,
                RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_BINDING));
        api.setConfigFlag(ResonanceJournalIds.FLAG_FOOD_ORDER,
                RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_FOOD_ORDER));
        api.setConfigFlag(ResonanceJournalIds.FLAG_AUTO_EAT,
                RSIntegrationConfig.COMMON_SPEC.isLoaded()
                        ? Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_AUTO_EAT.get())
                        : true);
        api.setConfigFlag(ResonanceJournalIds.FLAG_CONTAINER_TRANSFER,
                RSIntegrationConfig.COMMON_SPEC.isLoaded()
                        ? Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_CONTAINER_TRANSFER.get())
                        : true);
        boolean hasJeiOrEmi = mods != null && (mods.isLoaded(ModIds.JEI) || mods.isLoaded(ModIds.EMI));
        api.setConfigFlag(ResonanceJournalIds.FLAG_DISK_MANIPULATOR,
                hasRs && RSStorageConfig.enabled(RSStorageConfig.FAST_DISK_MANIPULATOR));
        api.setConfigFlag(ResonanceJournalIds.FLAG_SIDE_PANEL,
                hasRs && RSIntegrationConfig.COMMON_SPEC.isLoaded()
                        && Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_RS_SIDE_PANEL.get()));
        boolean recipeButtons = hasJeiOrEmi && RSIntegrationConfig.enabled(
                RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_JEI);
        api.setConfigFlag(ResonanceJournalIds.FLAG_JEI_INTEGRATION, recipeButtons);
        api.setConfigFlag(ResonanceJournalIds.FLAG_PATTERN_BUTTON, nativePattern && recipeButtons
                && RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_AUTO_CRAFTING));
        api.setConfigFlag(ResonanceJournalIds.FLAG_UPDATE_CHECK,
                !RSIntegrationConfig.CLIENT_SPEC.isLoaded()
                        || Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_UPDATE_CHECK.get()));
        // 自定义底板只影响悬停插画，关闭时仍可阅读 Phoebe 手札并在预览区查看插画。
        api.setConfigFlag(ResonanceJournalIds.FLAG_PHOEBE, PhoebeJourney.loaded());
        api.setConfigFlag(ResonanceJournalIds.FLAG_LOVIN_ACTIVE, hasYuusha && LovinConfig.enabled());
    }
}
