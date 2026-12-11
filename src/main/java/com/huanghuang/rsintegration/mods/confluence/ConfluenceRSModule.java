package com.huanghuang.rsintegration.mods.confluence;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class ConfluenceRSModule implements IModIntegration {
    public static final ConfluenceRSModule INSTANCE = new ConfluenceRSModule();
    private ConfluenceRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_CONFLUENCE; }
    @Override public String modId() { return ModIds.CONFLUENCE; }
    @Override public List<String> modIds() { return List.of(ModIds.CONFLUENCE, ModIds.TERRA_CURIO); }

    @Override
    public void registerModType() {
        typeJei("confluence", s("org.confluence.mod.recipe.", "org.confluence.terra_curio.recipe."),
                s("confluence", "terra_curio"), s(),
                delegateSupplier("com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate"),
                singles("confluence:workshop", "terra_curio:workshop"), null);
    }

    @Override public void registerBindingTargets() {}
    @Override public void registerRecipeHandler() { registerHandler(new WorkshopRecipeHandler()); }
}
