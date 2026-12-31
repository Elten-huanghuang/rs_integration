package com.huanghuang.rsintegration.feature.patchouli;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.resources.ResourceLocation;

/** 《共振手札》公共标识与动态配置标志常量，不引用任何 Patchouli 或客户端类。 */
public final class ResonanceJournalIds {
    public static final ResourceLocation BOOK_ID =
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "resonance_journal");

    public static final String FLAG_UNIFIED_DISK = RsiCore.MOD_ID + ":unified_disk";
    public static final String FLAG_PATTERN_BUTTON = RsiCore.MOD_ID + ":pattern_button";
    public static final String FLAG_NATIVE_PATTERN = RsiCore.MOD_ID + ":native_pattern";
    public static final String FLAG_GOETY_CAULDRON = RsiCore.MOD_ID + ":goety_cauldron";
    public static final String FLAG_CREATE = RsiCore.MOD_ID + ":create";
    public static final String FLAG_BINDING = RsiCore.MOD_ID + ":binding";
    public static final String FLAG_FOOD_ORDER = RsiCore.MOD_ID + ":food_order";
    public static final String FLAG_AUTO_EAT = RsiCore.MOD_ID + ":auto_eat";
    public static final String FLAG_CONTAINER_TRANSFER = RsiCore.MOD_ID + ":container_transfer";
    public static final String FLAG_DISK_MANIPULATOR = RsiCore.MOD_ID + ":disk_manipulator";
    public static final String FLAG_SIDE_PANEL = RsiCore.MOD_ID + ":side_panel";
    public static final String FLAG_JEI_INTEGRATION = RsiCore.MOD_ID + ":jei_integration";
    public static final String FLAG_UPDATE_CHECK = RsiCore.MOD_ID + ":update_check";
    public static final String FLAG_STORAGE_BACKENDS = RsiCore.MOD_ID + ":has_storage_mod";
    public static final String FLAG_PHOEBE = RsiCore.MOD_ID + ":phoebe";
    public static final String FLAG_LOVIN_ACTIVE = RsiCore.MOD_ID + ":lovin_active";

    private ResonanceJournalIds() {}
}
