package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonObject;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.core.RsiItems;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.HashSet;
import java.util.Set;

/**
 * 3x3 copy recipe for the Goose Doll: 8 distinct wool colors surrounding 1 Goose Doll -> 2 Goose Dolls.
 * Uses rotated vanilla wool ingredients so JEI/EMI always previews 8 different colors at once while
 * still accepting any 8 distinct items in {@link ItemTags#WOOL}.
 */
final class GooseCopyRecipe extends ShapedRecipe {
    private static final Serializer SERIALIZER = new Serializer();
    private static final Item[] WOOL_COLORS = {
            Items.WHITE_WOOL, Items.ORANGE_WOOL, Items.MAGENTA_WOOL, Items.LIGHT_BLUE_WOOL,
            Items.YELLOW_WOOL, Items.LIME_WOOL, Items.PINK_WOOL, Items.GRAY_WOOL,
            Items.LIGHT_GRAY_WOOL, Items.CYAN_WOOL, Items.PURPLE_WOOL, Items.BLUE_WOOL,
            Items.BROWN_WOOL, Items.GREEN_WOOL, Items.RED_WOOL, Items.BLACK_WOOL
    };
    private static final Set<Item> VANILLA_WOOL = Set.of(WOOL_COLORS);

    private final boolean client;
    private final Item doll;

    static void register(IEventBus modBus) {
        var serializers = DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS, RsiCore.MOD_ID);
        serializers.register("goose_doll", () -> SERIALIZER);
        serializers.register(modBus);
    }

    GooseCopyRecipe(ResourceLocation id, Item doll, boolean client) {
        super(id, "", CraftingBookCategory.MISC, 3, 3, ingredients(doll), new ItemStack(doll, 2), false);
        this.doll = doll;
        this.client = client;
    }

    private static NonNullList<Ingredient> ingredients(Item doll) {
        NonNullList<Ingredient> result = NonNullList.withSize(9, Ingredient.EMPTY);
        int outer = 0;
        for (int slot = 0; slot < 9; slot++) {
            if (slot == 4) {
                result.set(slot, Ingredient.of(doll));
                continue;
            }
            ItemStack[] rotated = new ItemStack[WOOL_COLORS.length];
            int shift = outer * 2;
            for (int j = 0; j < WOOL_COLORS.length; j++) {
                rotated[j] = new ItemStack(WOOL_COLORS[(shift + j) % WOOL_COLORS.length]);
            }
            result.set(slot, Ingredient.of(rotated));
            outer++;
        }
        return result;
    }

    private boolean active() {
        return GooseService.activeForRecipe(client);
    }

    private static boolean isWool(ItemStack stack) {
        return !stack.isEmpty() && (stack.is(ItemTags.WOOL) || VANILLA_WOOL.contains(stack.getItem()));
    }

    private boolean accepts(CraftingContainer input) {
        if (!active() || input.getWidth() != 3 || input.getHeight() != 3) return false;
        Set<Item> seen = new HashSet<>(8);
        for (int i = 0; i < 9; i++) {
            ItemStack stack = input.getItem(i);
            if (i == 4) {
                if (stack.isEmpty() || !stack.is(doll)) return false;
            } else {
                if (!isWool(stack) || !seen.add(stack.getItem())) return false;
            }
        }
        return seen.size() == 8;
    }

    @Override
    public boolean matches(CraftingContainer input, Level level) {
        return accepts(input);
    }

    @Override
    public ItemStack assemble(CraftingContainer input, RegistryAccess registries) {
        return accepts(input) ? new ItemStack(doll, 2) : ItemStack.EMPTY;
    }

    @Override
    public ItemStack getResultItem(RegistryAccess registries) {
        return client || active() ? super.getResultItem(registries) : ItemStack.EMPTY;
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return SERIALIZER;
    }

    private static final class Serializer implements RecipeSerializer<GooseCopyRecipe> {
        @Override
        public GooseCopyRecipe fromJson(ResourceLocation id, JsonObject json) {
            return new GooseCopyRecipe(id, RsiItems.GOOSE_DOLL.get(), false);
        }

        @Override
        public GooseCopyRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buffer) {
            return new GooseCopyRecipe(id, RsiItems.GOOSE_DOLL.get(), true);
        }

        @Override
        public void toNetwork(FriendlyByteBuf buffer, GooseCopyRecipe recipe) {}
    }
}
