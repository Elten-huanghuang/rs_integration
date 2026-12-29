package com.huanghuang.rsintegration.feature.goety.brewing;

import com.Polarice3.Goety.common.blocks.entities.BrewCauldronBlockEntity;
import com.huanghuang.rsintegration.mods.historystages.HistoryStagesCompat;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

/** 可选的新版本坩埚 API 统一通过此适配层访问。 */
public final class GoetyCauldronCompat {
    private static final ResourceLocation TYPE = ResourceLocation.parse("goety:cauldron");
    private static final Field IS_CRAFTING = optionalField("isCrafting");
    private static final Field RECIPE_ID = optionalField("recipeId");
    private static final Method BREW_FOR_PLAYER = optionalMethod("brew", Player.class);
    private static final Method GET_RECIPE = optionalMethod("getRecipe");
    private static final Class<?> CRAFT_RECIPE = optionalClass("com.Polarice3.Goety.common.crafting.CauldronRecipe");
    private static final Method GET_TAKE_WITH = optionalMethod(CRAFT_RECIPE, "getTakeWith");
    private static final Method GET_SOUL_COST = optionalMethod(CRAFT_RECIPE, "getSoulCost");
    private static final Method GET_LEVEL_LEFT = optionalMethod(CRAFT_RECIPE, "getLevelLeft");
    private static final Method GET_CRAFT_CONTAINER = optionalMethod("getCraftContainer");
    private static final Method GET_CRAFTED_ITEM = optionalMethod("getCraftedItem");
    private static final Field TAKE_BREW_COUNT = optionalField("takeBrew");

    private GoetyCauldronCompat() {}

    // 优先读取新字段，并用状态枚举兼容没有该字段的旧版本。
    public static boolean isCrafting(BrewCauldronBlockEntity cauldron) {
        return booleanField(IS_CRAFTING, cauldron)
                || hasMode(cauldron, "CRAFTING");
    }

    public static boolean isBusy(BrewCauldronBlockEntity cauldron) {
        return cauldron.isBrewing || isCrafting(cauldron) || hasMode(cauldron, "BREWING");
    }

    public static boolean isRunning(BrewCauldronBlockEntity cauldron) {
        return cauldron.isBrewing || booleanField(IS_CRAFTING, cauldron);
    }

    @SuppressWarnings("unchecked") // 旧版 Goety 没有 CauldronRecipe 类型，仅按已注册的配方类型访问。
    public static Map<ResourceLocation, CauldronCraft> discover(ServerPlayer player) {
        Map<ResourceLocation, CauldronCraft> crafts = new LinkedHashMap<>();
        if (!supportsCrafts()) return crafts;
        var type = BuiltInRegistries.RECIPE_TYPE.getOptional(TYPE).orElse(null);
        var level = player.serverLevel();
        if (type == null) return crafts;
        var recipes = level.getRecipeManager().getAllRecipesFor((RecipeType<Recipe<Container>>) type);
        for (var recipe : recipes) {
            if (HistoryStagesCompat.isRecipeLocked(recipe, player)) continue;
            var craft = describe(recipe, recipe.getResultItem(level.registryAccess()));
            if (craft != null && craft.souls() >= 0 && craft.portions() > 0) crafts.put(craft.id(), craft);
        }
        return crafts;
    }

    public static boolean supportsCrafts() {
        return GET_RECIPE != null && GET_TAKE_WITH != null && GET_SOUL_COST != null
                && GET_LEVEL_LEFT != null && GET_CRAFTED_ITEM != null && GET_CRAFT_CONTAINER != null && IS_CRAFTING != null
                && TAKE_BREW_COUNT != null && TAKE_BREW_COUNT.getType() == int.class;
    }

    public static void pause(BrewCauldronBlockEntity cauldron) {
        cauldron.isBrewing = false;
        try {
            if (IS_CRAFTING != null) IS_CRAFTING.setBoolean(cauldron, false);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public static Recipe<?> currentRecipe(BrewCauldronBlockEntity cauldron) {
        if (!supportsCrafts()) return null;
        try {
            return (Recipe<?>) GET_RECIPE.invoke(cauldron);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public static CauldronCraft describe(Recipe<?> recipe, ItemStack output) {
        if (!supportsCrafts() || !CRAFT_RECIPE.isInstance(recipe) || output.isEmpty()
                || recipe.getIngredients().isEmpty() || recipe.getIngredients().size() > 32) return null;
        try {
            return new CauldronCraft(recipe.getId(), output.copy(), recipe.getIngredients(),
                    (Ingredient) GET_TAKE_WITH.invoke(recipe), (int) GET_SOUL_COST.invoke(recipe),
                    (int) GET_LEVEL_LEFT.invoke(recipe));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /**
     * 原生 getRecipe 持有已完成批次的旧配方，但 getCraftedItem 会用现行 RecipeManager
     * 重新匹配材料。只有批次、当前匹配及实际产物三方一致，并且现行授权通过，才允许领取。
     */
    @SuppressWarnings("unchecked")
    public static CauldronCraft claimableCraft(ServerPlayer player, BrewCauldronBlockEntity cauldron) {
        var level = cauldron.getLevel();
        if (level == null || !isCrafted(cauldron) || !supportsCrafts()) return null;
        var recipe = currentRecipe(cauldron);
        var type = BuiltInRegistries.RECIPE_TYPE.getOptional(TYPE).orElse(null);
        if (recipe == null || type == null) return null;
        try {
            if (!(GET_CRAFT_CONTAINER.invoke(cauldron) instanceof Container container)) return null;
            // 使用与原生 getCraftedItem 相同的匹配入口，不能仅按旧 ID 查配方而漏掉实际匹配者。
            var live = level.getRecipeManager().getRecipeFor((RecipeType<Recipe<Container>>) type,
                    container, level).orElse(null);
            if (live == null || !recipe.getId().equals(live.getId())
                    || HistoryStagesCompat.isRecipeLocked(recipe, player)
                    || HistoryStagesCompat.isRecipeLocked(live, player)) return null;
            var registry = level.registryAccess();
            var original = describe(recipe, recipe.getResultItem(registry));
            var current = describe(live, live.getResultItem(registry));
            if (original == null || current == null || original.souls() < 0 || original.portions() < 1
                    || current.souls() < 0 || current.portions() < 1
                    || !original.matchesClaimOutput(current, craftedOutput(cauldron))) return null;
            return original;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("无法验证 Goety 工艺领取配方", failure);
        }
    }

    public static ItemStack craftedOutput(BrewCauldronBlockEntity cauldron) {
        if (GET_CRAFTED_ITEM == null) return ItemStack.EMPTY;
        try {
            Object value = GET_CRAFTED_ITEM.invoke(cauldron);
            return value instanceof ItemStack stack ? stack.copy() : ItemStack.EMPTY;
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("无法读取 Goety 坩埚工艺产物", exception);
        }
    }

    public static boolean isCrafted(BrewCauldronBlockEntity cauldron) {
        return hasMode(cauldron, "CRAFTED");
    }

    public static boolean hasIngredients(BrewCauldronBlockEntity cauldron) {
        if (cauldron.container.stream().anyMatch(stack -> !stack.isEmpty())
                || cauldron.sacrificed.values().stream().anyMatch(entity -> entity != null)) return true;
        if (GET_CRAFT_CONTAINER == null) return false;
        try {
            Object value = GET_CRAFT_CONTAINER.invoke(cauldron);
            return value instanceof Container container && !container.isEmpty();
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("无法读取 Goety 坩埚工艺材料", exception);
        }
    }

    public static ResourceLocation recipeId(BrewCauldronBlockEntity cauldron) {
        if (isCrafting(cauldron) || isCrafted(cauldron)) {
            var recipe = currentRecipe(cauldron);
            if (recipe != null) return recipe.getId();
        }
        if (RECIPE_ID == null) return null;
        try {
            Object value = RECIPE_ID.get(cauldron);
            return value instanceof ResourceLocation id ? id : null;
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException("无法读取 Goety 坩埚配方 ID", exception);
        }
    }

    public static void brew(BrewCauldronBlockEntity cauldron, Player player) {
        if (BREW_FOR_PLAYER == null) {
            cauldron.brew();
            return;
        }
        try {
            BREW_FOR_PLAYER.invoke(cauldron, player);
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException("无法调用 Goety 玩家版 brew 方法", exception);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtimeException) throw runtimeException;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException("Goety brew 调用失败", cause);
        }
    }

    /** 原生额外产出计数。缺少该字段时不能证明未降液位的领取。 */
    static int takeBrewCount(BrewCauldronBlockEntity cauldron) {
        if (TAKE_BREW_COUNT == null || TAKE_BREW_COUNT.getType() != int.class) return -1;
        try {
            return TAKE_BREW_COUNT.getInt(cauldron);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("无法读取 Goety 领取计数", failure);
        }
    }

    private static boolean hasMode(BrewCauldronBlockEntity cauldron, String name) {
        return cauldron.mode != null && name.equals(cauldron.mode.name());
    }

    private static boolean booleanField(Field field, BrewCauldronBlockEntity cauldron) {
        if (field == null) return false;
        try {
            return field.getBoolean(cauldron);
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException("无法读取 Goety 坩埚状态", exception);
        }
    }

    private static Field optionalField(String name) {
        try {
            return BrewCauldronBlockEntity.class.getField(name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Method optionalMethod(String name, Class<?>... parameterTypes) {
        return optionalMethod(BrewCauldronBlockEntity.class, name, parameterTypes);
    }

    private static Method optionalMethod(Class<?> type, String name, Class<?>... parameterTypes) {
        if (type == null) return null;
        try {
            return type.getMethod(name, parameterTypes);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static Class<?> optionalClass(String name) {
        try {
            return Class.forName(name, false, GoetyCauldronCompat.class.getClassLoader());
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }
}
