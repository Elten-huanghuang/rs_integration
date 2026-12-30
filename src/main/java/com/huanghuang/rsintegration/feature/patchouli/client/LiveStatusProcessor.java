package com.huanghuang.rsintegration.feature.patchouli.client;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.level.Level;
import net.minecraftforge.fml.ModList;
import vazkii.patchouli.api.IComponentProcessor;
import vazkii.patchouli.api.IVariable;
import vazkii.patchouli.api.IVariableProvider;

import java.util.ArrayList;
import java.util.List;

/**
 * 动态展示当前存档实时生效的补水名单、核心功能开关与可选模组运行参数。
 */
public final class LiveStatusProcessor implements IComponentProcessor {
    private String title = "";
    private String body = "";

    @Override
    public void setup(Level level, IVariableProvider variables) {
        String titleKey = variables.has("title")
                ? variables.get("title").asString("patchouli.rs_integration.template.live_status.title")
                : "patchouli.rs_integration.template.live_status.title";
        this.title = I18n.exists(titleKey) ? I18n.get(titleKey) : titleKey;
        this.body = buildConfigBody();
    }

    @Override
    public IVariable process(Level level, String key) {
        return switch (key) {
            case "title" -> IVariable.wrap(title);
            case "body" -> IVariable.wrap(body);
            default -> IVariable.empty();
        };
    }

    private static String buildConfigBody() {
        List<String> lines = new ArrayList<>();
        List<? extends String> freeWater = RSIntegrationConfig.SERVER_SPEC.isLoaded()
                ? RSIntegrationConfig.FREE_WATER_MACHINES.get()
                : RSIntegrationConfig.DEFAULT_FREE_WATER_MACHINES;
        lines.add("$(li)" + I18n.get("patchouli.rs_integration.template.live_status.free_water", freeWater.size()));

        boolean binding = !RSIntegrationConfig.COMMON_SPEC.isLoaded()
                || Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_BINDING.get());
        boolean autoEat = !RSIntegrationConfig.COMMON_SPEC.isLoaded()
                || Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_AUTO_EAT.get());
        boolean transfer = !RSIntegrationConfig.COMMON_SPEC.isLoaded()
                || Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_CONTAINER_TRANSFER.get());
        lines.add("$(li)" + I18n.get("patchouli.rs_integration.template.live_status.features",
                onOff(binding), onOff(transfer), onOff(autoEat)));

        ModList mods = ModList.get();
        if (mods != null && mods.isLoaded(ModIds.CREATE)) {
            boolean create = RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_CREATE);
            lines.add("$(li)" + I18n.get("patchouli.rs_integration.template.live_status.create", onOff(create)));
        }
        if (mods != null && mods.isLoaded(ModIds.GOETY)) {
            int candles = RSIntegrationConfig.COMMON_SPEC.isLoaded()
                    ? RSIntegrationConfig.GOETY_BRAZIER_VIRTUAL_CANDLE_COUNT.get()
                    : RSIntegrationConfig.GOETY_BRAZIER_VIRTUAL_CANDLE_COUNT.getDefault();
            String cauldronState = onOff(RSIntegrationConfig.isGoetyCauldronEnabled());
            lines.add("$(li)" + I18n.get("patchouli.rs_integration.template.live_status.goety", cauldronState, candles));
        }
        if (mods != null && mods.isLoaded(ModIds.REFINED_STORAGE)) {
            String manipState = onOff(RSStorageConfig.enabled(RSStorageConfig.FAST_DISK_MANIPULATOR));
            int itemTypes = RSStorageConfig.diskLimit(RSStorageConfig.DISK_ITEM_ENTRIES);
            int fluidTypes = RSStorageConfig.diskLimit(RSStorageConfig.DISK_FLUID_ENTRIES);
            lines.add("$(li)" + I18n.get("patchouli.rs_integration.template.live_status.rs_storage",
                    manipState, itemTypes, fluidTypes));
        }
        return String.join("", lines) + "$(br2)" + I18n.get("patchouli.rs_integration.template.live_status.hint");
    }

    private static String onOff(boolean enabled) {
        return I18n.get(enabled
                ? "patchouli.rs_integration.template.live_status.on"
                : "patchouli.rs_integration.template.live_status.off");
    }
}
