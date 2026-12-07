package com.huanghuang.rsintegration.crafting.consumption;

import com.huanghuang.rsintegration.crafting.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.IngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.DemandRole;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.ForgeHooks;

import javax.annotation.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

/** 换算配方次数、燃烧值、耐久和余物所需的物料数量。 */
public final class RecipeConsumption {
    private RecipeConsumption() {}

    /**
     * 「不可损坏的工具」在规划阶段的单件容量。运行时这类工具可以无限次使用，
     * 因此折算数量时不能按每件 1 点耐久来算。
     */
    private static final long UNLIMITED_USES = Integer.MAX_VALUE;

    public static int requiredCount(IngredientSpec spec, int executions) {
        return (int) Math.min(Integer.MAX_VALUE,
                requiredCountLong(spec, Math.max(1, executions)));
    }

    public static long requiredCount(IngredientSpec spec, long executions) {
        return requiredCountLong(spec, Math.max(1L, executions));
    }

    private static long requiredCountLong(IngredientSpec spec, long executions) {
        return spec.consumption().requiredPhysicalAmount(
                executions, spec.count(), capacityPerItemForPlanning(spec));
    }

    /** 规划阶段对未知具体变体采用保守的最小容量。 */
    public static long capacityPerItemForPlanning(IngredientSpec spec) {
        InputConsumption.Kind kind = spec.consumption().kind();
        if (kind != InputConsumption.Kind.DURABILITY
                && kind != InputConsumption.Kind.FUEL) {
            return 1L;
        }

        long minimum = Long.MAX_VALUE;
        ItemStack[] candidates = spec.ingredient().getItems();
        for (ItemStack candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) continue;
            if (kind == InputConsumption.Kind.DURABILITY) {
                if (!candidate.isDamageableItem()) continue;
                long remaining = Math.max(0L,
                        (long) candidate.getMaxDamage() - candidate.getDamageValue());
                if (remaining > 0L) minimum = Math.min(minimum, remaining);
            } else {
                int burnTime = ForgeHooks.getBurnTime(candidate, null);
                if (burnTime > 0) minimum = Math.min(minimum, burnTime);
            }
        }
        if (minimum != Long.MAX_VALUE) {
            return minimum;
        }
        // 候选里没有任何可损坏的物品时，运行时只能把它当作「不可损坏的工具」，
        // 即可以反复使用（砧板的剪切工具就是这种情况）。此时若按「每件顶 1 点耐久」
        // 折算，批量 N 次会要求 N 件工具，和实际行为矛盾。
        return kind == InputConsumption.Kind.DURABILITY ? UNLIMITED_USES : 1L;
    }

    public static int remainderExecutions(ItemStack remainder, List<IngredientSpec> specs,
                                          int executions) {
        for (IngredientSpec spec : specs) {
            if (spec.role() == DemandRole.CATALYST
                    && IngredientMatcher.test(spec.ingredient(), remainder)) {
                return 1;
            }
        }
        return Math.max(1, executions);
    }

    /** 估算一次或多次配方操作需要消耗多少燃烧值。 */
    public static long estimatedFuelBurnUnits(@Nullable Recipe<?> recipe, int executions) {
        int perOperation = fuelBurnUnitsPerOperation(recipe);
        return SaturatingLongMath.multiply(
                Math.max(1, executions), Math.max(1, perOperation));
    }

    private static int fuelBurnUnitsPerOperation(@Nullable Recipe<?> recipe) {
        if (recipe == null) return 200;
        // 直接类型化读取避免生产环境只有 SRG 方法名时误回退到 200 刻。
        if (recipe instanceof AbstractCookingRecipe cookingRecipe) {
            int cookingTime = cookingRecipe.getCookingTime();
            if (cookingTime > 0) return cookingTime;
        }
        for (String methodName : List.of(
                "getCookTime", "getCookingTime", "getIncubationTime", "m_43753_")) {
            try {
                Method method = recipe.getClass().getMethod(methodName);
                method.trySetAccessible();
                Object value = method.invoke(recipe);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        for (String fieldName : List.of(
                "cookingTime", "cookTime", "incubationTime", "f_43732_")) {
            Optional<Field> field = Reflect.findField(recipe.getClass(), fieldName);
            if (field.isEmpty()) continue;
            try {
                field.get().setAccessible(true);
                Object value = field.get().get(recipe);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (IllegalAccessException | RuntimeException ignored) {
            }
        }
        return 200;
    }
}
