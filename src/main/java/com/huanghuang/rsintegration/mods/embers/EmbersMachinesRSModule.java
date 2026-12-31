package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

/** 余烬物理加工机器各自只接受对应的配方和绑定方块。 */
public final class EmbersMachinesRSModule implements IModIntegration {
    public static final EmbersMachinesRSModule INSTANCE = new EmbersMachinesRSModule();
    private EmbersMachinesRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_EMBERS_MACHINES; }
    @Override public String modId() { return ModIds.EMBERS; }

    @Override
    public void registerModType() {
        register(ModIds.ID_EMBERS_MELTER, "MeltingRecipe", "melter", "melting", EmbersMelterBatchDelegate.class);
        register(ModIds.ID_EMBERS_MIXER, "MixingRecipe", "mixer_centrifuge", "mixing", EmbersMixerBatchDelegate.class);
        register(ModIds.ID_EMBERS_STAMPER, "StampingRecipe", "stamper", "stamping", EmbersStamperBatchDelegate.class)
                .withContextualInputs();
        register(ModIds.ID_EMBERS_MINI_BOILER, "BoilingRecipe", "mini_boiler", "boiling", EmbersMiniBoilerBatchDelegate.class);
    }

    private static ModType register(String id, String implName, String blockName, String jeiName, Class<?> delegate) {
        String impl = "com.rekindled.embers.recipe." + implName;
        return typeJei(id, s(impl), s(blockName), delegateSupplier(delegate.getName()),
                pairs("embers:" + jeiName, id), pairs(impl, id))
                .rejectPureProjection("余烬机器与外部流体罐、印模和物理产物共用状态");
    }

    @Override
    public void registerBindingTargets() {
        target(ModIds.ID_EMBERS_MELTER, "MelterBlock");
        target(ModIds.ID_EMBERS_MIXER, "MixerCentrifugeBlock");
        target(ModIds.ID_EMBERS_STAMPER, "StamperBlock");
        target(ModIds.ID_EMBERS_MINI_BOILER, "MiniBoilerBlock");
    }

    private static void target(String type, String block) {
        bind(ModIds.EMBERS, type, RSIntegrationConfig.ENABLE_EMBERS_MACHINES, "com.rekindled.embers.block." + block, false);
    }

    @Override
    public void registerRecipeHandler() {
        registerHandler(new EmbersMeltingRecipeHandler());
        registerHandler(new EmbersMixingRecipeHandler());
        registerHandler(new EmbersStampingRecipeHandler());
        registerHandler(new EmbersBoilingRecipeHandler());
    }

    @Override public void initCommon() { EmbersMachineHints.register(); }
}
