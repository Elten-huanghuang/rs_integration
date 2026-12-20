package com.huanghuang.rsintegration.feature.goety.client;

import com.huanghuang.rsintegration.feature.goety.menu.WitchCauldronMenu;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

public final class WitchCauldronScreen extends BrewNotebookScreen<WitchCauldronMenu> {
    public WitchCauldronScreen(WitchCauldronMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
    }
}
