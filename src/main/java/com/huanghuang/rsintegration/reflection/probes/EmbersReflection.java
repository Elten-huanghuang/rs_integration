package com.huanghuang.rsintegration.reflection.probes;


import com.huanghuang.rsintegration.reflection.contract.ContractRegistry;
import com.huanghuang.rsintegration.util.ModIds;

@ModReflection(modId = ModIds.EMBERS, description = "Embers Rekindled alchemy system")
public final class EmbersReflection {

    private static final String MOD = ModIds.EMBERS;

    public static volatile Class<?> alchemyTabletBEClass;
    public static volatile Class<?> alchemyPedestalTopBEClass;
    public static volatile Class<?> alchemyPedestalBEClass;
    public static volatile Class<?> alchemyRecipeClass;
    public static volatile Class<?> beamCannonBEClass;
    public static volatile Class<?> ibinClass;
    public static volatile Class<?> isparkableClass;
    public static volatile Class<?> iemberPacketReceiverClass;
    public static volatile Class<?> iemberCapabilityClass;
    public static volatile Class<?> registryManagerClass;


    static {
        register("com.rekindled.embers.blockentity.AlchemyTabletBlockEntity", "alchemyTabletBEClass");
        register("com.rekindled.embers.blockentity.AlchemyPedestalTopBlockEntity", "alchemyPedestalTopBEClass");
        register("com.rekindled.embers.blockentity.AlchemyPedestalBlockEntity", "alchemyPedestalBEClass");
        register("com.rekindled.embers.recipe.AlchemyRecipe", "alchemyRecipeClass");
        register("com.rekindled.embers.blockentity.BeamCannonBlockEntity", "beamCannonBEClass");
        register("com.rekindled.embers.api.tile.IBin", "ibinClass");
        register("com.rekindled.embers.api.tile.ISparkable", "isparkableClass");
        register("com.rekindled.embers.api.power.IEmberPacketReceiver", "iemberPacketReceiverClass");
        register("com.rekindled.embers.api.power.IEmberCapability", "iemberCapabilityClass");
        register("com.rekindled.embers.RegistryManager", "registryManagerClass");
    }

    private static void register(String className, String fieldName) {
        ContractRegistry.registerClass(MOD, EmbersReflection.class, className, fieldName, true);
    }

    public static boolean isAvailable() { return alchemyTabletBEClass != null; }
}
