package com.huanghuang.rsintegration.mods.ironfurnaces.client;

import com.huanghuang.rsintegration.mixin.jei.RecipesGuiMixin;
import net.minecraft.client.Minecraft;

public final class IronFurnaceJeiRefresh {

    private IronFurnaceJeiRefresh() {}

    public static void refreshIfOpen() {
        var screen = Minecraft.getInstance().screen;
        if (screen instanceof RecipesGuiMixin invoker) {
            invoker.rsi$invokeUpdateLayout();
        }
    }
}
