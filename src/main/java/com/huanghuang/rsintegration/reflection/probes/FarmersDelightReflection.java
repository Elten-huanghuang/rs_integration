package com.huanghuang.rsintegration.reflection.probes;


import com.huanghuang.rsintegration.reflection.contract.ContractRegistry;
import com.huanghuang.rsintegration.util.ModIds;

@ModReflection(modId = ModIds.FARMERSDELIGHT, description = "Farmer's Delight cooking system")
public final class FarmersDelightReflection {

    private static final String MOD = ModIds.FARMERSDELIGHT;

    public static volatile Class<?> cookingPotBEClass;
    public static volatile Class<?> cookingPotRecipeClass;
    public static volatile Class<?> skilletBEClass;
    public static volatile Class<?> cuttingBoardBEClass;
    public static volatile Class<?> stoveBEClass;


    static {
        register("vectorwing.farmersdelight.common.block.entity.CookingPotBlockEntity", "cookingPotBEClass");
        register("vectorwing.farmersdelight.common.crafting.CookingPotRecipe", "cookingPotRecipeClass");
        register("vectorwing.farmersdelight.common.block.entity.SkilletBlockEntity", "skilletBEClass");
        register("vectorwing.farmersdelight.common.block.entity.CuttingBoardBlockEntity", "cuttingBoardBEClass");
        register("vectorwing.farmersdelight.common.block.entity.StoveBlockEntity", "stoveBEClass");
    }

    private static void register(String className, String fieldName) {
        ContractRegistry.registerClass(MOD, FarmersDelightReflection.class, className, fieldName, true);
    }

    public static boolean isAvailable() { return cookingPotBEClass != null; }
}
