package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiItems;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraftforge.eventbus.api.IEventBus;

/** 保持 3×3 有序配方供递归规划识别，实时检查联动与当前标签。 */
final class LovinCopyRecipe extends DollCopyRecipe {
    private static final RecipeSerializer<LovinCopyRecipe> SERIALIZER =
            serializer(() -> RsiItems.LOVIN_DOLL.get(), LovinCopyRecipe::new);

    static void register(IEventBus modBus) {
        register(modBus, "lovin_doll", SERIALIZER);
    }

    LovinCopyRecipe(ResourceLocation id, Item doll, boolean client) {
        super(id, doll, client, LovinGate.MAGGOTS);
    }

    @Override protected boolean active() { return client ? LovinGate.clientActive() : LovinGate.active(); }
    @Override protected boolean acceptsOuter(ItemStack stack) { return LovinGate.tagged(stack); }
    @Override public boolean isSpecial() { return true; }
    @Override public RecipeSerializer<?> getSerializer() { return SERIALIZER; }
}
