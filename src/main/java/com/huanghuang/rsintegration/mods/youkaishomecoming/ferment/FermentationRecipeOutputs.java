package com.huanghuang.rsintegration.mods.youkaishomecoming.ferment;

import com.huanghuang.rsintegration.reflection.probes.YHKReflection;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** 妖怪归家发酵配方的共享产出与输入流体容器语义。 */
public final class FermentationRecipeOutputs {
    private static final ClassValue<RecipeAccessor> RECIPE_ACCESSORS = new ClassValue<>() {
        @Override
        protected RecipeAccessor computeValue(Class<?> type) {
            return new RecipeAccessor(
                    findFieldUp(type, "ingredients"),
                    findFieldUp(type, "results"),
                    findFieldUp(type, "inputFluid"),
                    findFieldUp(type, "outputFluid"),
                    findPublicMethod(type, "isSimple"));
        }
    };

    private static final ClassValue<Field> YH_FLUID_TYPE_FIELD = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> type) {
            try {
                return type.getField("type");
            } catch (NoSuchFieldException ignored) {
                return null;
            }
        }
    };

    private static final ClassValue<FluidHolderAccessor> FLUID_HOLDER_ACCESSORS = new ClassValue<>() {
        @Override
        protected FluidHolderAccessor computeValue(Class<?> type) {
            return new FluidHolderAccessor(
                    findPublicMethod(type, "amount"),
                    findPublicMethod(type, "asStack", int.class),
                    findPublicMethod(type, "getContainer"));
        }
    };

    private FermentationRecipeOutputs() {}

    public record Production(ItemStack primary, List<ItemStack> secondary) {
        public Production {
            primary = primary == null ? ItemStack.EMPTY : primary.copy();
            List<ItemStack> copies = new ArrayList<>();
            if (secondary != null) {
                for (ItemStack stack : secondary) {
                    if (stack != null && !stack.isEmpty()) copies.add(stack.copy());
                }
            }
            secondary = List.copyOf(copies);
        }
    }

    /** 配方非水输入流体对应的物品容器表示。 */
    public record FluidMaterial(FluidStack fluid, ItemStack filledContainers,
                                ItemStack emptyContainers, boolean supported) {
        public FluidMaterial {
            fluid = fluid == null ? FluidStack.EMPTY : fluid.copy();
            filledContainers = filledContainers == null
                    ? ItemStack.EMPTY : filledContainers.copy();
            emptyContainers = emptyContainers == null
                    ? ItemStack.EMPTY : emptyContainers.copy();
        }

        public boolean requiresPlannedContainers() {
            return !filledContainers.isEmpty();
        }
    }

    public static Production fromRecipe(Recipe<?> recipe, int effectiveInputCount) {
        if (recipe == null) return new Production(ItemStack.EMPTY, List.of());
        Production itemProduction = calculate(isSimple(recipe), effectiveInputCount, readResults(recipe));
        if (!itemProduction.primary().isEmpty()) return itemProduction;
        return new Production(readFluidResult(recipe), List.of());
    }

    /**
     * 将配方输入流体转换为递归合成可预留的满容器物品。
     * 水保持原有注水逻辑；妖怪归家流体走原生 holder 接口，普通 Forge 流体按整桶换算。
     */
    public static FluidMaterial inputFluidMaterial(Recipe<?> recipe) {
        return fluidMaterial(readFluidField(recipe, true));
    }

    static FluidMaterial fluidMaterial(FluidStack fluid) {
        if (fluid == null) fluid = FluidStack.EMPTY;
        if (fluid.isEmpty() || fluid.getFluid() == Fluids.WATER) {
            return new FluidMaterial(fluid, ItemStack.EMPTY, ItemStack.EMPTY, true);
        }

        // 普通 Forge 流体不依赖妖怪归家反射探针，未安装该模组时也能按标准桶换算。
        int buckets = exactContainerCount(fluid.getAmount(), 1000);
        Item bucket = fluid.getFluid().getBucket();
        if (buckets > 0 && bucket != Items.AIR) {
            return new FluidMaterial(fluid, new ItemStack(bucket, buckets),
                    new ItemStack(Items.BUCKET, buckets), true);
        }

        if (YHKReflection.yhFluidClass != null
                && YHKReflection.yhFluidClass.isInstance(fluid.getFluid())) {
            try {
                Field typeField = YH_FLUID_TYPE_FIELD.get(YHKReflection.yhFluidClass);
                if (typeField == null) return unsupportedFluid(fluid);
                Object holder = typeField.get(fluid.getFluid());
                if (holder == null || YHKReflection.yhFluidHolderClass == null
                        || !YHKReflection.yhFluidHolderClass.isInstance(holder)) {
                    return unsupportedFluid(fluid);
                }
                FluidHolderAccessor accessor = FLUID_HOLDER_ACCESSORS.get(YHKReflection.yhFluidHolderClass);
                if (accessor.amount() == null || accessor.asStack() == null || accessor.getContainer() == null) {
                    return unsupportedFluid(fluid);
                }
                int perContainer = (int) accessor.amount().invoke(holder);
                int count = exactContainerCount(fluid.getAmount(), perContainer);
                if (count <= 0) return unsupportedFluid(fluid);

                Object filledValue = accessor.asStack().invoke(holder, count);
                if (!(filledValue instanceof ItemStack filled) || filled.isEmpty()) {
                    return unsupportedFluid(fluid);
                }
                ItemStack empty = ItemStack.EMPTY;
                Object containerValue = accessor.getContainer().invoke(holder);
                if (containerValue instanceof Item container && container != Items.AIR) {
                    empty = new ItemStack(container, count);
                }
                return new FluidMaterial(fluid, filled, empty, true);
            } catch (ReflectiveOperationException | ClassCastException e) {
                return unsupportedFluid(fluid);
            }
        }

        return unsupportedFluid(fluid);
    }

    static int exactContainerCount(int fluidAmount, int perContainer) {
        if (fluidAmount <= 0 || perContainer <= 0 || fluidAmount % perContainer != 0) {
            return 0;
        }
        return fluidAmount / perContainer;
    }

    public static int effectiveIngredientCount(Recipe<?> recipe) {
        if (recipe == null) return 0;
        try {
            Field field = RECIPE_ACCESSORS.get(recipe.getClass()).ingredients();
            if (field == null) return 0;
            field.setAccessible(true);
            Object value = field.get(recipe);
            if (!(value instanceof List<?> list)) return 0;
            int count = 0;
            for (Object entry : list) {
                if (entry instanceof Ingredient ingredient && !ingredient.isEmpty()) count++;
            }
            return count;
        } catch (Exception ignored) {
            return 0;
        }
    }

    public static Production calculate(boolean simple, int effectiveInputCount,
                                       List<ItemStack> results) {
        if (results == null || results.isEmpty()) {
            return new Production(ItemStack.EMPTY, List.of());
        }
        ItemStack first = firstNonEmpty(results);
        if (first.isEmpty()) return new Production(ItemStack.EMPTY, List.of());

        if (simple) {
            if (effectiveInputCount <= 0) return new Production(ItemStack.EMPTY, List.of());
            long total = (long) first.getCount() * effectiveInputCount;
            if (total <= 0 || total > Integer.MAX_VALUE) {
                return new Production(ItemStack.EMPTY, List.of());
            }
            return new Production(first.copyWithCount((int) total), List.of());
        }

        List<ItemStack> groups = new ArrayList<>();
        for (ItemStack result : results) {
            if (result == null || result.isEmpty()) continue;
            merge(groups, result);
        }
        if (groups.isEmpty()) return new Production(ItemStack.EMPTY, List.of());
        ItemStack primary = groups.remove(0);
        return new Production(primary, groups);
    }

    public static List<ItemStack> readResults(Recipe<?> recipe) {
        if (recipe == null) return List.of();
        try {
            Field field = RECIPE_ACCESSORS.get(recipe.getClass()).results();
            if (field == null) return List.of();
            field.setAccessible(true);
            Object value = field.get(recipe);
            if (!(value instanceof List<?> list)) return List.of();
            List<ItemStack> results = new ArrayList<>();
            for (Object entry : list) {
                if (entry instanceof ItemStack stack && !stack.isEmpty()) results.add(stack.copy());
            }
            return List.copyOf(results);
        } catch (Exception ignored) {
            return List.of();
        }
    }

    public static boolean isSimple(Recipe<?> recipe) {
        if (recipe == null) return false;
        try {
            Method method = RECIPE_ACCESSORS.get(recipe.getClass()).isSimple();
            if (method == null) return false;
            Object value = method.invoke(recipe);
            return value instanceof Boolean simple && simple;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static ItemStack readFluidResult(Recipe<?> recipe) {
        FluidStack fluid = readFluidField(recipe, false);
        if (fluid.isEmpty() || YHKReflection.yhFluidClass == null
                || YHKReflection.yhFluidHolderClass == null) return ItemStack.EMPTY;
        try {
            if (!YHKReflection.yhFluidClass.isInstance(fluid.getFluid())) {
                return ItemStack.EMPTY;
            }

            Field typeField = YH_FLUID_TYPE_FIELD.get(YHKReflection.yhFluidClass);
            if (typeField == null) return ItemStack.EMPTY;
            Object holder = typeField.get(fluid.getFluid());
            if (holder == null || !YHKReflection.yhFluidHolderClass.isInstance(holder)) {
                return ItemStack.EMPTY;
            }
            FluidHolderAccessor accessor = FLUID_HOLDER_ACCESSORS.get(YHKReflection.yhFluidHolderClass);
            if (accessor.amount() == null || accessor.asStack() == null) return ItemStack.EMPTY;
            Object amountValue = accessor.amount().invoke(holder);
            if (!(amountValue instanceof Integer amount) || amount <= 0
                    || fluid.getAmount() <= 0 || fluid.getAmount() % amount != 0) {
                return ItemStack.EMPTY;
            }
            Object result = accessor.asStack().invoke(holder, fluid.getAmount() / amount);
            return result instanceof ItemStack stack && !stack.isEmpty()
                    ? stack.copy() : ItemStack.EMPTY;
        } catch (Exception ignored) {
            return ItemStack.EMPTY;
        }
    }

    private static FluidStack readFluidField(Recipe<?> recipe, boolean input) {
        if (recipe == null) return FluidStack.EMPTY;
        try {
            RecipeAccessor accessor = RECIPE_ACCESSORS.get(recipe.getClass());
            Field field = input ? accessor.inputFluid() : accessor.outputFluid();
            if (field == null) return FluidStack.EMPTY;
            field.setAccessible(true);
            Object value = field.get(recipe);
            return value instanceof FluidStack fluid ? fluid.copy() : FluidStack.EMPTY;
        } catch (Exception ignored) {
            return FluidStack.EMPTY;
        }
    }

    private static FluidMaterial unsupportedFluid(FluidStack fluid) {
        return new FluidMaterial(fluid, ItemStack.EMPTY, ItemStack.EMPTY, false);
    }

    private static void merge(List<ItemStack> groups, ItemStack incoming) {
        for (ItemStack group : groups) {
            if (ItemStack.isSameItemSameTags(group, incoming)) {
                long total = (long) group.getCount() + incoming.getCount();
                group.setCount((int) Math.min(Integer.MAX_VALUE, total));
                return;
            }
        }
        groups.add(incoming.copy());
    }

    private static ItemStack firstNonEmpty(List<ItemStack> results) {
        for (ItemStack result : results) {
            if (result != null && !result.isEmpty()) return result.copy();
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    private static Field findFieldUp(Class<?> clazz, String name) {
        Class<?> scan = clazz;
        while (scan != null && scan != Object.class) {
            try {
                return scan.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                scan = scan.getSuperclass();
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    @Nullable
    private static Method findPublicMethod(Class<?> type, String name, Class<?>... params) {
        try {
            return type.getMethod(name, params);
        } catch (NoSuchMethodException | RuntimeException ignored) {
            return null;
        }
    }

    private record RecipeAccessor(
            @Nullable Field ingredients,
            @Nullable Field results,
            @Nullable Field inputFluid,
            @Nullable Field outputFluid,
            @Nullable Method isSimple) {}

    private record FluidHolderAccessor(
            @Nullable Method amount,
            @Nullable Method asStack,
            @Nullable Method getContainer) {}
}
