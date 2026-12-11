package com.huanghuang.rsintegration.reflection.probes;


import com.huanghuang.rsintegration.reflection.contract.ContractRegistry;
import com.huanghuang.rsintegration.util.ModIds;

@ModReflection(modId = ModIds.TOUHOU_LITTLE_MAID, description = "Touhou Little Maid altar system")
public final class TLMReflection {

    private static final String MOD = ModIds.TOUHOU_LITTLE_MAID;

    public static volatile Class<?> altarBEClass;
    public static volatile Class<?> blockAltarClass;
    public static volatile Class<?> altarRecipeClass;
    public static volatile Class<?> powerCapProviderClass;
    public static volatile Class<?> initRecipesClass;


    static {
        register("com.github.tartaricacid.touhoulittlemaid.tileentity.TileEntityAltar", "altarBEClass");
        register("com.github.tartaricacid.touhoulittlemaid.block.BlockAltar", "blockAltarClass");
        register("com.github.tartaricacid.touhoulittlemaid.crafting.AltarRecipe", "altarRecipeClass");
        register("com.github.tartaricacid.touhoulittlemaid.capability.PowerCapabilityProvider", "powerCapProviderClass");
        register("com.github.tartaricacid.touhoulittlemaid.init.InitRecipes", "initRecipesClass");
    }

    private static void register(String className, String fieldName) {
        ContractRegistry.registerClass(MOD, TLMReflection.class, className, fieldName, true);
    }

    public static boolean isAvailable() { return altarBEClass != null; }
}
