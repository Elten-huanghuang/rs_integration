package com.huanghuang.rsintegration.mods.farmandcharm;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

/** 田园乐事（farm_and_charm）、烛火晚宴（candlelight）与烘焙屋（bakery）锅具及烘焙机接入。 */
public final class FarmAndCharmRSModule implements IModIntegration {
    public static final FarmAndCharmRSModule INSTANCE = new FarmAndCharmRSModule();
    private FarmAndCharmRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_FARM_AND_CHARM; }
    @Override public String modId() { return ModIds.FARM_AND_CHARM; }
    @Override public List<String> modIds() { return List.of(ModIds.FARM_AND_CHARM, ModIds.CANDLELIGHT, ModIds.BAKERY); }

    @Override
    public void registerModType() {
        String potRecipe = LetsDoCookingPotRecipeHandler.RECIPE_CLASS;
        String roasterRecipe = LetsDoRoasterRecipeHandler.RECIPE_CLASS;
        String pkg = "com.huanghuang.rsintegration.mods.farmandcharm.";

        typeJei(ModIds.ID_FC_COOKING_POT, s(potRecipe), s("cooking_pot"),
                delegateSupplier(pkg + "FarmAndCharmCookingPotBatchDelegate"),
                pairs("farm_and_charm:cooking_pot", ModIds.ID_FC_COOKING_POT),
                pairs(potRecipe, ModIds.ID_FC_COOKING_POT));
        typeJei(ModIds.ID_FC_ROASTER, s(roasterRecipe), s("roaster"),
                delegateSupplier(pkg + "RoasterBlockBatchDelegate"),
                pairs("farm_and_charm:roaster", ModIds.ID_FC_ROASTER),
                pairs(roasterRecipe, ModIds.ID_FC_ROASTER));
        typeJei(ModIds.ID_CANDLELIGHT_COOKING_POT, s(potRecipe), s("cooking_pot"),
                delegateSupplier(pkg + "CandlelightCookingPotBatchDelegate"),
                pairs("farm_and_charm:cooking_pot", ModIds.ID_CANDLELIGHT_COOKING_POT),
                pairs(potRecipe, ModIds.ID_CANDLELIGHT_COOKING_POT));
        typeJei(ModIds.ID_BAKERY_COOKING_POT, s(potRecipe), s("small_cooking_pot"),
                delegateSupplier(pkg + "BakeryCookingPotBatchDelegate"),
                pairs("farm_and_charm:cooking_pot", ModIds.ID_BAKERY_COOKING_POT),
                pairs(potRecipe, ModIds.ID_BAKERY_COOKING_POT));
        ModType.registerClassClassifier("farm_and_charm_cooking_pot", className ->
                className.startsWith(potRecipe) ? ModType.findById(ModIds.ID_FC_COOKING_POT) : null);
    }

    @Override
    public void registerBindingTargets() {
        bind(ModIds.FARM_AND_CHARM, ModIds.ID_FC_COOKING_POT, RSIntegrationConfig.ENABLE_FARM_AND_CHARM,
                "net.satisfy.farm_and_charm.block.CookingPotBlock", true);
        bind(ModIds.FARM_AND_CHARM, ModIds.ID_FC_ROASTER, RSIntegrationConfig.ENABLE_FARM_AND_CHARM,
                "net.satisfy.farm_and_charm.block.RoasterBlock", true);
        bind(ModIds.CANDLELIGHT, ModIds.ID_CANDLELIGHT_COOKING_POT, RSIntegrationConfig.ENABLE_CANDLELIGHT,
                "net.satisfy.candlelight.block.LargeCookingPotBlock", true);
        bind(ModIds.BAKERY, ModIds.ID_BAKERY_COOKING_POT, RSIntegrationConfig.ENABLE_BAKERY,
                "net.satisfy.bakery.block.SmallCookingPotBlock", true);
    }

    @Override
    public void registerRecipeHandler() {
        registerHandler(new LetsDoCookingPotRecipeHandler());
        registerHandler(new LetsDoRoasterRecipeHandler());
    }
}
