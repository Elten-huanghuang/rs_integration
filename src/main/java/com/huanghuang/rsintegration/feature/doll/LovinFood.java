package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.List;

/** Persistent collection order. Keep the vanilla challenge separate from the configurable materials tag. */
public final class LovinFood {
    public static final List<ResourceLocation> IDS = List.of(
            ResourceLocation.fromNamespaceAndPath("born_in_chaos_v1", "corpse_maggot"),
            food("stewed_maggot"), food("maggot_1"), food("maggot_2"), food("maggot_3"),
            food("maggot_4"), food("maggot_5"), food("maggot_6"), food("maggot_7"),
            food("maggot_8"), food("maggot_9"), food("chaos_fly"), food("maggot_0"));
    static final int ORDINARY = 0xfff;
    static final int COSMIC = 1 << 12;
    static final int ALL = ORDINARY | COSMIC;

    private LovinFood() {}

    private static ResourceLocation food(String id) {
        return ResourceLocation.fromNamespaceAndPath("yuusha", id);
    }

    public static int index(ItemStack stack) {
        if (stack.isEmpty()) return -1;
        ResourceLocation item = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return item == null ? -1 : IDS.indexOf(item);
    }
}
