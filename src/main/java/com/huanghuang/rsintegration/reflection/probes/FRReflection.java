package com.huanghuang.rsintegration.reflection.probes;


import com.huanghuang.rsintegration.reflection.contract.ContractRegistry;
import com.huanghuang.rsintegration.util.ModIds;

@ModReflection(modId = ModIds.FARMERSRESPITE, description = "Farmer's Respite kettle system")
public final class FRReflection {

    private static final String MOD = ModIds.FARMERSRESPITE;

    public static volatile Class<?> kettleBEClass;
    public static volatile Class<?> kettleRecipeClass;
    public static volatile Class<?> kettlePouringRecipeClass;


    static {
        register("umpaz.farmersrespite.common.block.entity.KettleBlockEntity", "kettleBEClass");
        register("umpaz.farmersrespite.common.crafting.KettleRecipe", "kettleRecipeClass");
        register("umpaz.farmersrespite.common.crafting.KettlePouringRecipe", "kettlePouringRecipeClass");
    }

    private static void register(String className, String fieldName) {
        ContractRegistry.registerClass(MOD, FRReflection.class, className, fieldName, true);
    }

    public static boolean isAvailable() { return kettleBEClass != null; }
}
