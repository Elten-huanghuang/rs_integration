package com.huanghuang.rsintegration.feature.patchouli.client;

import com.huanghuang.rsintegration.feature.patchouli.PatchouliCompat;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * 客户端安全的 Patchouli 门面，不直接引用 Patchouli API 类型，
 * 供控制中心等客户端界面在未安装 Patchouli 时安全调用。
 */
@OnlyIn(Dist.CLIENT)
public final class PatchouliClientBridge {
    private PatchouliClientBridge() {}

    public static boolean isAvailable() {
        return PatchouliCompat.isLoaded() && PatchouliClientAccess.isReady();
    }

    public static void openJournal() {
        if (!PatchouliCompat.isLoaded()) return;
        PatchouliClientAccess.openJournal();
    }

    public static ItemStack journalStack() {
        if (!PatchouliCompat.isLoaded()) return ItemStack.EMPTY;
        return PatchouliClientAccess.journalStack();
    }
}
