package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;

/** NBT helpers shared by the Goose service and the placeable model item. */
final class MobModelDollData {
    static final String ENTITY_ID_TAG = "EntityId";

    private MobModelDollData() {}

    @Nullable
    static ResourceLocation entityId(ItemStack stack) {
        if (!stack.hasTag() || !stack.getTag().contains(ENTITY_ID_TAG, 8)) return null;
        return ResourceLocation.tryParse(stack.getTag().getString(ENTITY_ID_TAG));
    }

    static void setEntityId(ItemStack stack, ResourceLocation entityId) {
        stack.getOrCreateTag().putString(ENTITY_ID_TAG, entityId.toString());
    }
}
