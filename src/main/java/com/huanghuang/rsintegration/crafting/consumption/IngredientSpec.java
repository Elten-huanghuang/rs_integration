package com.huanghuang.rsintegration.crafting.consumption;

import net.minecraft.world.item.crafting.Ingredient;

import java.util.Objects;

/** 单配方槽位数量；跨批次总量必须由图或计划层使用 long 聚合。 */
public record IngredientSpec(Ingredient ingredient, int count, InputConsumption consumption) {

    public static final IngredientSpec EMPTY = new IngredientSpec(Ingredient.EMPTY, 0);

    public IngredientSpec(Ingredient ingredient, int count) {
        this(ingredient, count, InputConsumption.consumed());
    }

    public IngredientSpec(Ingredient ingredient, int count, DemandRole role) {
        this(ingredient, count, InputConsumption.fromDemandRole(role));
    }

    public IngredientSpec {
        Objects.requireNonNull(ingredient, "ingredient");
        Objects.requireNonNull(consumption, "consumption");
    }

    public boolean isEmpty() {
        return count <= 0 || isEmptySlot(ingredient);
    }

    /** 自定义谓词即使没有展示物品，也可能需要验证实物。 */
    public static boolean isEmptySlot(Ingredient ingredient) {
        return ingredient == Ingredient.EMPTY || ingredient.getClass() == Ingredient.class && ingredient.isEmpty();
    }

    public DemandRole role() {
        return consumption.demandRole();
    }
}
