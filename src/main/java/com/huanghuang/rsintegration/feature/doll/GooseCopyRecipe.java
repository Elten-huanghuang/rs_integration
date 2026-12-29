package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiItems;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraftforge.eventbus.api.IEventBus;

import java.util.Set;

/** 大鹅复制仍兼容任意羊毛标签和原版各色羊毛。 */
final class GooseCopyRecipe extends DollCopyRecipe {
    private static final RecipeSerializer<GooseCopyRecipe> SERIALIZER =
            serializer(() -> RsiItems.GOOSE_DOLL.get(), GooseCopyRecipe::new);
    private static final Set<Item> VANILLA_WOOL = Set.of(
            Items.WHITE_WOOL, Items.ORANGE_WOOL, Items.MAGENTA_WOOL, Items.LIGHT_BLUE_WOOL,
            Items.YELLOW_WOOL, Items.LIME_WOOL, Items.PINK_WOOL, Items.GRAY_WOOL,
            Items.LIGHT_GRAY_WOOL, Items.CYAN_WOOL, Items.PURPLE_WOOL, Items.BLUE_WOOL,
            Items.BROWN_WOOL, Items.GREEN_WOOL, Items.RED_WOOL, Items.BLACK_WOOL
    );

    static void register(IEventBus modBus) {
        register(modBus, "goose_doll", SERIALIZER);
    }

    GooseCopyRecipe(ResourceLocation id, Item doll, boolean client) {
        super(id, doll, client, ItemTags.WOOL);
    }

    @Override protected boolean active() { return GooseService.activeForRecipe(client); }

    @Override protected boolean acceptsOuter(ItemStack stack) {
        return !stack.isEmpty() && (stack.is(ItemTags.WOOL) || VANILLA_WOOL.contains(stack.getItem()));
    }

    @Override public RecipeSerializer<?> getSerializer() { return SERIALIZER; }
}
