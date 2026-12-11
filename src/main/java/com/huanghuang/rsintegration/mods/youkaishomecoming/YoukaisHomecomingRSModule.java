package com.huanghuang.rsintegration.mods.youkaishomecoming;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.youkaishomecoming.common.YoukaiRegistryIds;
import com.huanghuang.rsintegration.mods.youkaishomecoming.common.YoukaisHomecomingRecipeHandler;
import com.huanghuang.rsintegration.mods.youkaishomecoming.ferment.FermentationTankBatchDelegate;
import com.huanghuang.rsintegration.mods.youkaishomecoming.moka.MokaPotBatchDelegate;
import com.huanghuang.rsintegration.mods.youkaishomecoming.steamer.SteamerBatchDelegate;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.ForgeConfigSpec;

import java.lang.reflect.Method;
import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class YoukaisHomecomingRSModule implements IModIntegration {
    public static final YoukaisHomecomingRSModule INSTANCE = new YoukaisHomecomingRSModule();
    private static final String RP = "dev.xkmc.youkaishomecoming.content.pot.";
    private static final String DP = "com.huanghuang.rsintegration.mods.youkaishomecoming.";

    private YoukaisHomecomingRSModule() {}

    private static ModType classifyCookingPotRecipe(Recipe<?> recipe) {
        if (!recipe.getClass().getName().startsWith(RP + "cooking.")) return null;
        try {
            Method getResult = recipe.getClass().getMethod("getResult");
            ItemStack result = (ItemStack) getResult.invoke(recipe);
            if (!result.isEmpty() && result.hasCraftingRemainingItem()) {
                ResourceLocation key = BuiltInRegistries.ITEM.getKey(result.getCraftingRemainingItem().getItem());
                if ("short_iron_pot".equals(key.getPath())) return ModType.byId("youkaishomecoming_cooking_short");
                if ("stockpot".equals(key.getPath())) return ModType.byId("youkaishomecoming_cooking_large");
                if ("small_iron_pot".equals(key.getPath())) return ModType.byId("youkaishomecoming_cooking_small");
            }
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI] Cooking pot recipe classification failed", e);
        }
        return ModType.byId("youkaishomecoming_cooking_small");
    }

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_YOUKAISHOMECOMING; }
    @Override public String modId() { return "youkaishomecoming"; }
    @Override public List<String> modIds() { return YoukaiRegistryIds.MOD_IDS; }

    @Override
    public void registerModType() {
        typeJei("youkaishomecoming_moka", s(RP + "moka.MokaRecipe"), s("moka_pot", "moka"),
                delegateSupplier(DP + "moka.MokaPotBatchDelegate"),
                singles("youkaishomecoming:moka"), pairs(RP + "moka.MokaRecipe", "youkaishomecoming_moka"));

        regPair("youkaishomecoming_ferment", "ferment.SimpleFermentationRecipe", s("fermentation_tank"),
                "ferment.FermentationTankBatchDelegate", "youkaishomecoming:ferment", "youkaisfeasts:ferment");
        regPair("youkaishomecoming_steamer", "steamer.SteamingRecipe", s("steamer_pot", "steamer"),
                "steamer.SteamerBatchDelegate", "youkaishomecoming:steaming", "youkaisfeasts:steaming");
        regPair("youkaishomecoming_kettle", "kettle.KettleRecipe", s("kettle"),
                "kettle.KettleBatchDelegate", "youkaishomecoming:kettle", "youkaisfeasts:kettle");

        // Cooking pots (3 sizes); recipe classification inspects result.getCraftingRemainingItem().
        regPair("youkaishomecoming_cooking_small", "cooking.", s("cooking_small"),
                "cooking.SmallPotBatchDelegate", "youkaishomecoming:pot_cooking", "youkaisfeasts:bowl_cooking");
        regPair("youkaishomecoming_cooking_short", "cooking.", s("cooking_short"),
                "cooking.ShortPotBatchDelegate", "youkaishomecoming:pot_cooking", "youkaisfeasts:pot_cooking");
        regPair("youkaishomecoming_cooking_large", "cooking.", s("cooking_large", "stockpot"),
                "cooking.LargePotBatchDelegate", "youkaishomecoming:pot_cooking", "youkaisfeasts:stock_cooking");
        ModType.registerRecipeClassifier("youkaishomecoming_cooking_pot",
                YoukaisHomecomingRSModule::classifyCookingPotRecipe);

        typeJei("youkaishomecoming_cuisine", s(RP + "table.recipe."), s("cuisine_board"),
                delegateSupplier(DP + "cuisine.CuisineBoardBatchDelegate"),
                pairs("youkaishomecoming:cuisine", "youkaishomecoming_cuisine",
                        "youkaisfeasts:cuisine", "youkaishomecoming_cuisine"),
                pairs(RP + "table.recipe.CuisineRecipe", "youkaishomecoming_cuisine"));

        typeJei("youkaishomecoming", s("dev.xkmc.youkaishomecoming.content."), s("youkaishomecoming"), s(),
                GenericBatchDelegate::new,
                pairs("youkaishomecoming:moka", "youkaishomecoming_moka",
                        "youkaishomecoming:steaming", "youkaishomecoming_steamer",
                        "youkaishomecoming:ferment", "youkaishomecoming_ferment",
                        "youkaishomecoming:pot_cooking", "youkaishomecoming_cooking_small",
                        "youkaishomecoming:kettle", "youkaishomecoming_kettle",
                        "youkaishomecoming:cuisine", "youkaishomecoming_cuisine",
                        "youkaisfeasts:steaming", "youkaishomecoming_steamer",
                        "youkaisfeasts:ferment", "youkaishomecoming_ferment",
                        "youkaisfeasts:bowl_cooking", "youkaishomecoming_cooking_small",
                        "youkaisfeasts:pot_cooking", "youkaishomecoming_cooking_short",
                        "youkaisfeasts:stock_cooking", "youkaishomecoming_cooking_large",
                        "youkaisfeasts:kettle", "youkaishomecoming_kettle",
                        "youkaisfeasts:cuisine", "youkaishomecoming_cuisine"),
                pairs("dev.xkmc.youkaishomecoming.content.", "youkaishomecoming"));
    }

    private static void regPair(String id, String recipeSuffix, String[] keywords,
                                String delegateSuffix, String cat1, String cat2) {
        typeJei(id, s(RP + recipeSuffix), keywords, delegateSupplier(DP + delegateSuffix),
                pairs(cat1, id, cat2, id), pairs(RP + recipeSuffix, id));
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_YOUKAISHOMECOMING;
        bind("youkaishomecoming", "youkaishomecoming_moka", flag, RP + "moka.MokaMakerBlock", true);
        for (String ns : YoukaiRegistryIds.MOD_IDS) {
            bindIds(ns, "youkaishomecoming_steamer", flag, List.of(YoukaiRegistryIds.stringId(ns, "steamer_pot")), false);
            bindIds(ns, "youkaishomecoming_ferment", flag, List.of(YoukaiRegistryIds.stringId(ns, "fermentation_tank")), false);
            bindIds(ns, "youkaishomecoming_cooking_small", flag,
                    List.of(YoukaiRegistryIds.stringId(ns, "cooking_small_iron_pot"),
                            YoukaiRegistryIds.stringId(ns, "small_iron_pot")), false);
            bindIds(ns, "youkaishomecoming_cooking_short", flag,
                    List.of(YoukaiRegistryIds.stringId(ns, "cooking_short_iron_pot"),
                            YoukaiRegistryIds.stringId(ns, "short_iron_pot")), false);
            bindIds(ns, "youkaishomecoming_cooking_large", flag,
                    List.of(YoukaiRegistryIds.stringId(ns, "cooking_stockpot"),
                            YoukaiRegistryIds.stringId(ns, "stockpot")), false);
            bindIds(ns, "youkaishomecoming_kettle", flag, List.of(YoukaiRegistryIds.stringId(ns, "kettle")), true);
            bindIds(ns, "youkaishomecoming_cuisine", flag, List.of(YoukaiRegistryIds.stringId(ns, "cuisine_board")), false);
        }
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(MokaPotBatchDelegate::getPlanWarnings, ModIds.ID_YHK_MOKA);
        CraftPrerequisiteChecks.SERVER.registerAdvisory(SteamerBatchDelegate::getPlanWarnings, ModIds.ID_YHK_STEAMER);
        CraftPrerequisiteChecks.SERVER.registerAdvisory(FermentationTankBatchDelegate::getPlanWarnings, ModIds.ID_YHK_FERMENT);
        registerHandler(new YoukaisHomecomingRecipeHandler());
    }
}
