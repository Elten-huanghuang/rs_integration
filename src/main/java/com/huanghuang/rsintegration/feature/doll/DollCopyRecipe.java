package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonObject;
import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.function.Supplier;

/** 已有的两种 3×3 玩偶复制配方共用形状和逐格验证；活动门控、材料标签及序列化 ID 各自保留。 */
abstract class DollCopyRecipe extends ShapedRecipe {
    protected final boolean client;
    private final Item doll;

    DollCopyRecipe(ResourceLocation id, Item doll, boolean client, TagKey<Item> outer) {
        super(id, "", CraftingBookCategory.MISC, 3, 3, ingredients(doll, outer), new ItemStack(doll, 2), false);
        this.doll = doll;
        this.client = client;
    }

    private static NonNullList<Ingredient> ingredients(Item doll, TagKey<Item> outer) {
        var result = NonNullList.withSize(9, Ingredient.of(outer));
        result.set(4, Ingredient.of(doll));
        return result;
    }

    protected abstract boolean active();
    protected abstract boolean acceptsOuter(ItemStack stack);

    private boolean accepts(CraftingContainer input) {
        if (!active() || input.getWidth() != 3 || input.getHeight() != 3) return false;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = input.getItem(i);
            if (i == 4 ? stack.isEmpty() || !stack.is(doll) : !acceptsOuter(stack)) return false;
        }
        return true;
    }

    @Override public boolean matches(CraftingContainer input, Level level) { return accepts(input); }

    @Override public ItemStack assemble(CraftingContainer input, RegistryAccess registries) {
        return accepts(input) ? new ItemStack(doll, 2) : ItemStack.EMPTY;
    }

    @Override public ItemStack getResultItem(RegistryAccess registries) {
        // 客户端先展示索引，真正匹配与合成仍要求实时活动状态。
        return client || active() ? super.getResultItem(registries) : ItemStack.EMPTY;
    }

    static void register(IEventBus bus, String name, RecipeSerializer<?> serializer) {
        var serializers = DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS, RsiCore.MOD_ID);
        serializers.register(name, () -> serializer);
        serializers.register(bus);
    }

    @FunctionalInterface
    interface Factory<T extends DollCopyRecipe> {
        T create(ResourceLocation id, Item doll, boolean client);
    }

    /** 固定配方从服务器同步标签；沿用原有空网络载荷。 */
    static <T extends DollCopyRecipe> RecipeSerializer<T> serializer(Supplier<Item> doll, Factory<T> factory) {
        return new RecipeSerializer<>() {
            @Override public T fromJson(ResourceLocation id, JsonObject json) {
                return factory.create(id, doll.get(), false);
            }

            @Override public T fromNetwork(ResourceLocation id, FriendlyByteBuf buffer) {
                return factory.create(id, doll.get(), true);
            }

            @Override public void toNetwork(FriendlyByteBuf buffer, T recipe) {}
        };
    }
}
