package com.huanghuang.rsintegration.reflection.probes;


import com.huanghuang.rsintegration.reflection.contract.ContractRegistry;
import com.huanghuang.rsintegration.util.ModIds;

@ModReflection(modId = ModIds.CRABBERS_DELIGHT, description = "Crabber's Delight crab trap system")
public final class CrabbersDelightReflection {

    private static final String MOD = ModIds.CRABBERS_DELIGHT;

    public static volatile Class<?> crabTrapBEClass;


    static {
        register("alabaster.crabbersdelight.common.block.entity.CrabTrapBlockEntity", "crabTrapBEClass");
    }

    private static void register(String className, String fieldName) {
        ContractRegistry.registerClass(MOD, CrabbersDelightReflection.class, className, fieldName, true);
    }

    public static boolean isAvailable() { return crabTrapBEClass != null; }
}
