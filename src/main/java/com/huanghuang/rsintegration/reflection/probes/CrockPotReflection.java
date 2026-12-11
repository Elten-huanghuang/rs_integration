package com.huanghuang.rsintegration.reflection.probes;


import com.huanghuang.rsintegration.reflection.contract.ContractRegistry;
import com.huanghuang.rsintegration.util.ModIds;

@ModReflection(modId = ModIds.CROCKPOT, description = "Crock Pot cooking system")
public final class CrockPotReflection {

    private static final String MOD = ModIds.CROCKPOT;

    public static volatile Class<?> crockPotBEClass;
    public static volatile Class<?> foodCategoryClass;
    public static volatile Class<?> foodValuesClass;
    public static volatile Class<?> foodValuesDefinitionClass;
    public static volatile Class<?> birdcageBlockEntityClass;
    public static volatile Class<?> parrotFeedingRecipeClass;


    static {
        register("com.sihenzhang.crockpot.block.entity.CrockPotBlockEntity", "crockPotBEClass", true);
        register("com.sihenzhang.crockpot.base.FoodCategory", "foodCategoryClass", true);
        register("com.sihenzhang.crockpot.base.FoodValues", "foodValuesClass", true);
        // Moved from base to recipe package in CrockPot 1.0.4; still exposes static getFoodValues(ItemStack, Level).
        register("com.sihenzhang.crockpot.recipe.FoodValuesDefinition", "foodValuesDefinitionClass", true);
        register("com.sihenzhang.crockpot.block.entity.BirdcageBlockEntity", "birdcageBlockEntityClass", true);
        register("com.sihenzhang.crockpot.recipe.ParrotFeedingRecipe", "parrotFeedingRecipeClass", true);
    }

    private static void register(String className, String fieldName, boolean required) {
        ContractRegistry.registerClass(MOD, CrockPotReflection.class, className, fieldName, required);
    }

    public static boolean isAvailable() { return crockPotBEClass != null; }
}
