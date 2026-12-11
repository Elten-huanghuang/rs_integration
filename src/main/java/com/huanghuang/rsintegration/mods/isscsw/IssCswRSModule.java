package com.huanghuang.rsintegration.mods.isscsw;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class IssCswRSModule implements IModIntegration {
    public static final IssCswRSModule INSTANCE = new IssCswRSModule();
    public static final String SPELL_FORGE_TYPE = IssCswRecipeHandler.SPELL_FORGE_TYPE;
    static final String RECIPE_CLASS = IssCswRecipeHandler.RECIPE_CLASS;

    private IssCswRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_ISS_CSW; }
    @Override public String modId() { return ModIds.ISS_CSW; }

    @Override
    public void registerModType() {
        typeJei(SPELL_FORGE_TYPE, s(RECIPE_CLASS), s("spell_forge"),
                delegateSupplier(IssCswSpellForgeBatchDelegate.class.getName()),
                pairs("iss_csw:spell_forge", SPELL_FORGE_TYPE), pairs(RECIPE_CLASS, SPELL_FORGE_TYPE));
    }

    @Override
    public void registerBindingTargets() {
        bindIds(ModIds.ISS_CSW, SPELL_FORGE_TYPE, RSIntegrationConfig.ENABLE_ISS_CSW,
                List.of("org.xszb.interlace_spellweaves.block.spell_forge.SpellForgeBlock"),
                List.of("iss_csw:spell_forge"), SPELL_FORGE_TYPE, true);
    }

    @Override public void registerRecipeHandler() { registerHandler(new IssCswRecipeHandler()); }
}
