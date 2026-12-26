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

import java.util.Set;

/**
 * 大鹅玩偶 3×3 复制配方：中心 1 个大鹅玩偶、外圈任意 8 个 {@link ItemTags#WOOL} 羊毛 → 2 个大鹅玩偶。
 * 外圈统一使用羊毛标签，保证手动摆放、JEI/RS 填料、模组羊毛与自动合成一致通过。
 */
final class GooseCopyRecipe extends ShapedRecipe {
    private static final Serializer SERIALIZER = new Serializer();
    private static final Set<Item> VANILLA_WOOL = Set.of(
            Items.WHITE_WOOL, Items.ORANGE_WOOL, Items.MAGENTA_WOOL, Items.LIGHT_BLUE_WOOL,
            Items.YELLOW_WOOL, Items.LIME_WOOL, Items.PINK_WOOL, Items.GRAY_WOOL,
            Items.LIGHT_GRAY_WOOL, Items.CYAN_WOOL, Items.PURPLE_WOOL, Items.BLUE_WOOL,
            Items.BROWN_WOOL, Items.GREEN_WOOL, Items.RED_WOOL, Items.BLACK_WOOL
    );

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
        NonNullList<Ingredient> result = NonNullList.withSize(9, Ingredient.of(ItemTags.WOOL));
        result.set(4, Ingredient.of(doll));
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
        for (int i = 0; i < 9; i++) {
            ItemStack stack = input.getItem(i);
            if (i == 4 ? stack.isEmpty() || !stack.is(doll) : !isWool(stack)) return false;
        }
        return true;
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
