package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonObject;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.core.RsiItems;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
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

/** 保持 3×3 有序配方供递归规划识别。旧机器持有的配方也必须重新校验联动和当前标签。 */
final class LovinCopyRecipe extends ShapedRecipe {
    private static final Serializer SERIALIZER = new Serializer();
    private final boolean client;
    private final Item doll;

    static void register(IEventBus modBus) {
        var serializers = DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS, RsiCore.MOD_ID);
        serializers.register("lovin_doll", () -> SERIALIZER);
        serializers.register(modBus);
    }

    LovinCopyRecipe(ResourceLocation id, Item doll, boolean client) {
        super(id, "", CraftingBookCategory.MISC, 3, 3, ingredients(doll), new ItemStack(doll, 2), false);
        this.doll = doll;
        this.client = client;
    }

    private static NonNullList<Ingredient> ingredients(Item doll) {
        var result = NonNullList.withSize(9, Ingredient.of(LovinGate.MAGGOTS));
        result.set(4, Ingredient.of(doll));
        return result;
    }

    private boolean active() {
        return client ? LovinGate.clientActive() : LovinGate.active();
    }

    private boolean accepts(CraftingContainer input) {
        if (!active() || input.getWidth() != 3 || input.getHeight() != 3) return false;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = input.getItem(i);
            if (i == 4 ? stack.isEmpty() || !stack.is(doll) : !LovinGate.tagged(stack)) return false;
        }
        return true;
    }

    @Override public boolean matches(CraftingContainer input, Level level) { return accepts(input); }
    @Override public ItemStack assemble(CraftingContainer input, RegistryAccess registries) {
        return accepts(input) ? new ItemStack(doll, 2) : ItemStack.EMPTY;
    }
    @Override public ItemStack getResultItem(RegistryAccess registries) {
        // The client receives only enabled recipes, before the first per-player state packet.
        // Let its recipe index read the output now. matches and assemble still check live state.
        return client || active() ? super.getResultItem(registries) : ItemStack.EMPTY;
    }
    @Override public boolean isSpecial() { return true; }
    @Override public RecipeSerializer<?> getSerializer() { return SERIALIZER; }

    // 固定材料和产物，客户端跟随服务器同步的物品标签，不传输展开后的旧材料列表。
    private static final class Serializer implements RecipeSerializer<LovinCopyRecipe> {
        @Override public LovinCopyRecipe fromJson(ResourceLocation id, JsonObject json) {
            return new LovinCopyRecipe(id, RsiItems.LOVIN_DOLL.get(), false);
        }
        @Override public LovinCopyRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buffer) {
            return new LovinCopyRecipe(id, RsiItems.LOVIN_DOLL.get(), true);
        }
        @Override public void toNetwork(FriendlyByteBuf buffer, LovinCopyRecipe recipe) {}
    }
}
