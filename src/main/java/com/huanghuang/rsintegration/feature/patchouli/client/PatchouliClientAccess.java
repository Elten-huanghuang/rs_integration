package com.huanghuang.rsintegration.feature.patchouli.client;

import com.huanghuang.rsintegration.feature.patchouli.ResonanceJournalIds;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import vazkii.patchouli.api.PatchouliAPI;

/** 隔离持有 PatchouliAPI 调用的客户端实现类。 */
@OnlyIn(Dist.CLIENT)
final class PatchouliClientAccess {
    private PatchouliClientAccess() {}

    static boolean isReady() {
        var api = PatchouliAPI.get();
        return api != null && !api.isStub();
    }

    static void openJournal() {
        var api = PatchouliAPI.get();
        if (api == null || api.isStub()) return;
        api.openBookGUI(ResonanceJournalIds.BOOK_ID);
    }

    static ItemStack journalStack() {
        var api = PatchouliAPI.get();
        if (api == null || api.isStub()) return ItemStack.EMPTY;
        ItemStack stack = api.getBookStack(ResonanceJournalIds.BOOK_ID);
        return stack == null ? ItemStack.EMPTY : stack;
    }
}
