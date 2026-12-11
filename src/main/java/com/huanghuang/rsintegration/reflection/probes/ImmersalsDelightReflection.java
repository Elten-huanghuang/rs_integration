package com.huanghuang.rsintegration.reflection.probes;


import com.huanghuang.rsintegration.reflection.contract.ContractRegistry;
import com.huanghuang.rsintegration.util.ModIds;

@ModReflection(modId = ModIds.IMMORTERS_DELIGHT, description = "Immersal's Delight enchantal cooler system")
public final class ImmersalsDelightReflection {

    private static final String MOD = ModIds.IMMORTERS_DELIGHT;

    public static volatile Class<?> enchantalCoolerBEClass;


    static {
        register("com.renyigesai.immortalers_delight.block.enchantal_cooler.EnchantalCoolerBlockEntity", "enchantalCoolerBEClass");
    }

    private static void register(String className, String fieldName) {
        ContractRegistry.registerClass(MOD, ImmersalsDelightReflection.class, className, fieldName, true);
    }

    public static boolean isAvailable() { return enchantalCoolerBEClass != null; }
}
