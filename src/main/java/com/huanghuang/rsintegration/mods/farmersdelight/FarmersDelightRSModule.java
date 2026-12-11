package com.huanghuang.rsintegration.mods.farmersdelight;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Preview;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.goetydelight.GoetyDelightCookingPotSupport;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.ArrayList;
import java.util.List;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class FarmersDelightRSModule implements IModIntegration {
    public static final FarmersDelightRSModule INSTANCE = new FarmersDelightRSModule();
    private FarmersDelightRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_FARMERSDELIGHT; }
    @Override public String modId() { return "farmersdelight"; }

    @Override
    public void registerModType() {
        List<String> potRecipes = new ArrayList<>(List.of("vectorwing.farmersdelight.common.crafting.CookingPotRecipe"));
        List<String> potCategories = new ArrayList<>(List.of("farmersdelight:cooking"));
        if (isLoaded(ModIds.FARMERS_SPELL)) {
            potRecipes.add(FarmersSpellPotSupport.RECIPE_CLASS);
            potCategories.add(FarmersSpellPotSupport.RECIPE_TYPE_ID);
        }
        if (isLoaded(ModIds.GOETYDELIGHT)) {
            potRecipes.add(GoetyDelightCookingPotSupport.WORKSTATION_RECIPE_CLASS);
            potCategories.addAll(List.of("goetydelight:cursed_cooking", "goetydelight:cursed_brazier",
                    "goetydelight:apocalyptium_cooking", "goetydelight:apocalyptium_brazier"));
        }
        String[] recipes = potRecipes.toArray(String[]::new);
        typeJei("farmersdelight_cooking_pot", recipes, s("cooking_pot"), CookingPotBatchDelegate::new,
                singles(potCategories.toArray(String[]::new)), singles(recipes));

        if (isLoaded(ModIds.MINERS_DELIGHT)) {
            typeJei(ModIds.ID_MD_COPPER_POT, s(), s("copper_pot"), MinersDelightCopperPotBatchDelegate::new,
                    pairs("miners_delight:cooking", ModIds.ID_MD_COPPER_POT), null);
        }

        // Twilight Delight 炽铁锅：与农夫乐事烹饪锅同构，配方前缀故意留空避免抢走 SimpleFrozenRecipe。
        if (isLoaded(ModIds.TWILIGHTDELIGHT)) {
            typeJei(ModIds.ID_TD_FIERY_POT, s(), s("fiery_cooking_pot", "fiery_pot"),
                    TwilightDelightFieryPotBatchDelegate::new,
                    pairs("farmersdelight:cooking", ModIds.ID_TD_FIERY_POT), null)
                    .confirmPureProjection("炽铁锅食材与容器由共享账本预留，成品在独占机器槽内结算");
        }

        typeJei("farmersdelight_skillet", s("net.minecraft.world.item.crafting.CampfireCookingRecipe"),
                s("skillet"), s("farmersdelight_skillet", "vanilla_campfire"), SkilletBatchDelegate::new,
                pairs("minecraft:campfire", "farmersdelight_skillet"),
                pairs("net.minecraft.world.item.crafting.CampfireCookingRecipe", "farmersdelight_skillet"));

        typeJei(ModIds.ID_FD_CUTTING_BOARD, s("vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe"),
                s("cutting_board", "cuttingboard"), CuttingBoardBatchDelegate::new,
                pairs("farmersdelight:cutting", ModIds.ID_FD_CUTTING_BOARD),
                pairs("vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe", ModIds.ID_FD_CUTTING_BOARD))
                .allowDeterministicProjection("砧板仅投影必出的主产物，工具按实际耐久结算");

        // Generic fallback has no bindable machine; intentionally not exposed to JEI.
        type("farmersdelight", s("vectorwing.farmersdelight."), s("farmersdelight"), s(), GenericBatchDelegate::new);
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_FARMERSDELIGHT;
        bind("farmersdelight", "farmersdelight_cooking_pot", flag,
                "vectorwing.farmersdelight.common.block.CookingPotBlock", true);
        if (isLoaded(ModIds.FARMERS_SPELL)) {
            bindIds(ModIds.FARMERS_SPELL, ModIds.ID_FD_COOKING_POT, flag,
                    List.of(FarmersSpellPotSupport.BLOCK_CLASS), List.of(FarmersSpellPotSupport.BLOCK_ID),
                    ModIds.ID_FD_COOKING_POT, true);
        }
        if (isLoaded(ModIds.GOETYDELIGHT)) {
            bindIds(ModIds.GOETYDELIGHT, ModIds.ID_FD_COOKING_POT, flag,
                    List.of("net.v_black_cat.goetydelight.block.CursedIngotPotBlock",
                            "net.v_black_cat.goetydelight.compat.goetyrevelation.block.ApocalyptiumCookingPotBlock"),
                    List.of("goetydelight:cursed_ingot_pot", "goetydelight:apocalyptium_cooking_pot"),
                    ModIds.ID_FD_COOKING_POT, true);
        }
        bind("farmersdelight", "farmersdelight_skillet", flag,
                "vectorwing.farmersdelight.common.block.SkilletBlock", false);
        bindIds("irons_spells_delight", "farmersdelight_skillet", flag,
                List.of("com.inolia_zaicek.irons_spells_delight.blocks.ArcaneStoveBlock"),
                List.of("irons_spells_delight:arcane_stove"), "farmersdelight_skillet", false);
        if (isLoaded(ModIds.MINERS_DELIGHT)) {
            bind(ModIds.MINERS_DELIGHT, ModIds.ID_MD_COPPER_POT, flag,
                    "com.sammy.minersdelight.content.block.copper_pot.CopperPotBlock", true);
        }
        if (isLoaded(ModIds.TWILIGHTDELIGHT)) {
            bind(ModIds.TWILIGHTDELIGHT, ModIds.ID_TD_FIERY_POT, RSIntegrationConfig.ENABLE_TWILIGHT_DELIGHT,
                    "dev.xkmc.twilightdelight.content.block.FieryCookingPotBlock", true);
        }
        bind("farmersdelight", ModIds.ID_FD_CUTTING_BOARD, flag,
                "vectorwing.farmersdelight.common.block.CuttingBoardBlock", false);
        bind("minecraft", "farmersdelight_skillet", flag, "net.minecraft.world.level.block.CampfireBlock", false);
    }

    @Override
    public void registerRecipeHandler() {
        VirtualRecipeCatalogs.server().registerLookup("cosmopolitan tisane",
                (level, id) -> CosmopolitanTisaneRecipeResolver.resolve(id));
        CraftPrerequisiteChecks.SERVER.registerAdvisory(CookingPotBatchDelegate::getPlanWarnings, ModIds.ID_FD_COOKING_POT);
        CraftPrerequisiteChecks.SERVER.registerAdvisory(SkilletBatchDelegate::getPlanWarnings, ModIds.ID_FD_SKILLET);
        CraftPrerequisiteChecks.SERVER.registerAdvisory((player, recipe, dim, pos) ->
                MinersDelightCopperPotSupport.getPlanWarnings(player, recipe), ModIds.ID_MD_COPPER_POT);
        CraftPrerequisiteChecks.SERVER.registerPreview((binding, steps) -> {
            var check = CuttingBoardBatchDelegate.getPlanCheck(binding.player(), binding.recipe(),
                    binding.endpoint(), steps);
            return Preview.of(check.warnings(), check.blocksExecution());
        }, false, ModIds.ID_FD_CUTTING_BOARD);
        registerHandler(new FarmersDelightRecipeHandler());
        registerHandler(new CuttingBoardRecipeHandler());
    }

    @Override
    public void initCommon() {
        if (isLoaded(ModIds.MINERS_DELIGHT)) MinersDelightCopperPotSupport.register();
    }
}
