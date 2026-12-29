package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import net.minecraft.world.item.ItemStack;

public final class MachineTabRenderer {

    private MachineTabRenderer() {}

    /**
     * Resolves a block item icon from the binding's blockKey.
     * blockKey is a description ID (e.g. "block.goety.dark_altar") or
     * "{prefix}||block.modid.name".  Convert it to a registry key to
     * look up the block, falling back to the crafting table icon.
     */
    public static ItemStack resolveIcon(BindingInfo info) {
        return BindingEventHandler.resolveBlockIcon(
                info.blockRegKey(), info.blockKey(), info.displayStack());
    }
}
