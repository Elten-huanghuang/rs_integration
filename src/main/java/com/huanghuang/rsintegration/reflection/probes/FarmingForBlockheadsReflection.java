package com.huanghuang.rsintegration.reflection.probes;


import com.huanghuang.rsintegration.reflection.contract.ContractRegistry;
import com.huanghuang.rsintegration.util.ModIds;

@ModReflection(modId = ModIds.FARMINGFORBLOCKHEADS, description = "Farming for Blockheads market system")
public final class FarmingForBlockheadsReflection {

    private static final String MOD = ModIds.FARMINGFORBLOCKHEADS;

    public static volatile Class<?> marketRegistryClass;
    public static volatile Class<?> marketBEClass;


    static {
        register("net.blay09.mods.farmingforblockheads.registry.MarketRegistry", "marketRegistryClass");
        register("net.blay09.mods.farmingforblockheads.block.entity.MarketBlockEntity", "marketBEClass");
    }

    private static void register(String className, String fieldName) {
        ContractRegistry.registerClass(MOD, FarmingForBlockheadsReflection.class, className, fieldName, true);
    }

    public static boolean isAvailable() { return marketBEClass != null; }
}
