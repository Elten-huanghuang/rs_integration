package com.huanghuang.rsintegration.mods.jei;

import com.huanghuang.rsintegration.core.RsiItems;
import mezz.jei.api.registration.IRecipeCatalystRegistration;
import net.minecraft.world.item.ItemStack;
import vazkii.botania.client.integration.jei.ManaPoolRecipeCategory;

/** 仅在该可选类被加载时，把共振池加入 Botania 的原生 JEI 机器列表。 */
public final class BotaniaManaPoolJeiWorkstations {
    private BotaniaManaPoolJeiWorkstations() {}

    public static void register(IRecipeCatalystRegistration registration) {
        registration.addRecipeCatalyst(
                new ItemStack(RsiItems.RESONANT_MANA_POOL.get()),
                ManaPoolRecipeCategory.TYPE);
    }
}
