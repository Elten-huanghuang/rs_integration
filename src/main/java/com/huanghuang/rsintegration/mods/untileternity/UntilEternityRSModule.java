package com.huanghuang.rsintegration.mods.untileternity;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class UntilEternityRSModule implements IModIntegration {
    public static final UntilEternityRSModule INSTANCE = new UntilEternityRSModule();
    public static final String TYPE_ID = EndCraftingRecipeHandler.TYPE_ID;
    private static final String RECIPE_CLASS = "com.carrot123.until_eternity.recipe.EndCraftingRecipe";

    private UntilEternityRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_UNTIL_ETERNITY; }
    @Override public String modId() { return ModIds.UNTIL_ETERNITY; }

    @Override
    public void registerModType() {
        typeJei(TYPE_ID, s(RECIPE_CLASS), s("until_eternity.end_crafting_table"), EndCraftingBatchDelegate::new,
                pairs("until_eternity:end_crafting", TYPE_ID), pairs(RECIPE_CLASS, TYPE_ID));
    }

    @Override
    public void registerBindingTargets() {
        bindIds(ModIds.UNTIL_ETERNITY, TYPE_ID, RSIntegrationConfig.ENABLE_UNTIL_ETERNITY,
                List.of("com.carrot123.until_eternity.block.EndCraftingTableBlock"),
                List.of("until_eternity:end_crafting_table"), TYPE_ID, true);
    }

    @Override public void registerRecipeHandler() { registerHandler(new EndCraftingRecipeHandler()); }
}
