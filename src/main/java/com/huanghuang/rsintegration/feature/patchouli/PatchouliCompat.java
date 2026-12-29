package com.huanghuang.rsintegration.feature.patchouli;

import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.fml.ModList;

/**
 * Patchouli 可选联动总入口。
 *
 * <p>仅在运行时检测到 Patchouli 存在时才触发 {@link PatchouliFlagSync} 类加载，
 * 未安装 Patchouli 时不加载任何 Patchouli API 字节码。</p>
 */
public final class PatchouliCompat {
    private PatchouliCompat() {}

    public static boolean isLoaded() {
        ModList mods = ModList.get();
        return mods != null && mods.isLoaded(ModIds.PATCHOULI);
    }

    public static void syncConfigFlags() {
        if (!isLoaded()) return;
        PatchouliFlagSync.syncAll();
    }
}
