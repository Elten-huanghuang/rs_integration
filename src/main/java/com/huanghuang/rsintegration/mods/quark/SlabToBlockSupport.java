package com.huanghuang.rsintegration.mods.quark;

import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraftforge.server.ServerLifecycleHooks;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Quark 台阶转方块配方的共享台阶映射。
 *
 * <p>Quark 在配方巡览时把“3 个相同方块横排合成 6 个台阶”的形状配方收进
 * {@code SlabsToBlocksModule.recipes}，再用该表判断两个相同台阶可以合回哪个方块。
 * 这里按同一套形状规则从当前 {@link RecipeManager} 重建映射，既覆盖原版台阶，
 * 也覆盖整合包新增的台阶，同时不把 Quark 的类名或私有字段带进公共路由。</p>
 */
final class SlabToBlockSupport {
    static final ResourceLocation SERIALIZER_ID =
            new ResourceLocation("quark", "slab_to_block");
    private static final Object LOCK = new Object();
    private static volatile Catalog published;

    private SlabToBlockSupport() {}

    private record Catalog(RecipeManager manager, long revision,
                           Map<Item, Item> blockToSlab) {}

    /** 配方是否由 Quark 的台阶转方块序列化器生成。 */
    static boolean hasSlabToBlockSerializer(Recipe<?> recipe) {
        if (recipe == null) return false;
        try {
            RecipeSerializer<?> serializer = recipe.getSerializer();
            return serializer != null && SERIALIZER_ID.equals(
                    BuiltInRegistries.RECIPE_SERIALIZER.getKey(serializer));
        } catch (RuntimeException | LinkageError ignored) {
            // 合成展示配方可能没有可查询的序列化器；这类配方不属于本切片。
            return false;
        }
    }

    /** 查找能合回 {@code output} 的台阶；执行入口没有 Level 时沿用最近一次目录。 */
    @Nullable
    static Item slabFor(@Nullable Level level, ItemStack output) {
        if (output == null || output.isEmpty()) return null;
        Catalog current = catalog(manager(level));
        return current == null ? null : current.blockToSlab().get(output.getItem());
    }

    /** 两次相同台阶：与 Quark 配方实际匹配两个非空格子一致。 */
    static List<IngredientSpec> ingredients(Item slab) {
        Ingredient ingredient = Ingredient.of(slab);
        return List.of(new IngredientSpec(ingredient, 1),
                new IngredientSpec(ingredient, 1));
    }

    @Nullable
    private static Catalog catalog(@Nullable RecipeManager manager) {
        if (manager == null) return published;
        long revision = CraftPlanningRevision.current();
        Catalog current = published;
        if (current != null && current.manager() == manager
                && current.revision() == revision) {
            return current;
        }
        synchronized (LOCK) {
            current = published;
            if (current != null && current.manager() == manager
                    && current.revision() == revision) {
                return current;
            }
            Map<Item, Item> slabToBlock = scan(manager.getRecipes());
            Catalog built = new Catalog(manager, revision,
                    reverse(slabToBlock));
            published = built;
            return built;
        }
    }

    @Nullable
    private static RecipeManager manager(@Nullable Level level) {
        if (level != null) return level.getRecipeManager();
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return null;
        ServerLevel overworld = server.overworld();
        return overworld == null ? null : overworld.getRecipeManager();
    }

    /**
     * 复刻 Quark 的配方巡览条件：3×1 横排、6 个台阶产物、三个原料槽必须是同一种非空气方块。
     * 返回“台阶物品 → 原方块物品”的映射。
     */
    static Map<Item, Item> scan(Collection<? extends Recipe<?>> recipes) {
        Map<Item, Item> slabToBlock = new LinkedHashMap<>();
        for (Recipe<?> recipe : recipes) {
            try {
                if (!(recipe instanceof ShapedRecipe shaped)) continue;
                // 原版台阶配方是 "###" 横排；竖排是旧实现误判，不能用来建立映射。
                if (shaped.getWidth() != 3 || shaped.getHeight() != 1) continue;
                List<Ingredient> ingredients = shaped.getIngredients();
                if (ingredients.size() != 3) continue;

                ItemStack result = shaped.getResultItem(RegistryAccess.EMPTY);
                if (result.getCount() != 6 || result.isEmpty()) continue;
                if (!(result.getItem() instanceof BlockItem blockItem)
                        || !(blockItem.getBlock() instanceof SlabBlock)) {
                    continue;
                }

                Item base = firstItem(ingredients.get(0));
                if (base == null || base == Items.AIR) continue;
                if (firstItem(ingredients.get(1)) != base
                        || firstItem(ingredients.get(2)) != base) {
                    continue;
                }
                slabToBlock.put(result.getItem(), base);
            } catch (RuntimeException | LinkageError ignored) {
                // 单个第三方形状配方读取失败不能阻断整张映射重建。
            }
        }
        return Map.copyOf(slabToBlock);
    }

    @Nullable
    private static Item firstItem(Ingredient ingredient) {
        ItemStack[] items;
        try {
            items = ingredient.getItems();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        if (items == null || items.length == 0 || items[0].isEmpty()) return null;
        return items[0].getItem();
    }

    /** 同一方块出现多个台阶来源时按物品 ID 固定选择，避免依赖配方遍历顺序。 */
    private static Map<Item, Item> reverse(Map<Item, Item> slabToBlock) {
        List<Map.Entry<Item, Item>> entries = new ArrayList<>(slabToBlock.entrySet());
        entries.sort(Comparator.comparing(entry -> itemId(entry.getKey())));
        Map<Item, Item> blockToSlab = new LinkedHashMap<>();
        for (Map.Entry<Item, Item> entry : entries) {
            blockToSlab.putIfAbsent(entry.getValue(), entry.getKey());
        }
        return Map.copyOf(blockToSlab);
    }

    private static String itemId(Item item) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        return id == null ? "" : id.toString();
    }
}
