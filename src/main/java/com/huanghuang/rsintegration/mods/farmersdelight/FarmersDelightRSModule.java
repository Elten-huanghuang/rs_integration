package com.huanghuang.rsintegration.mods.farmersdelight;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Preview;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.mods.goetydelight.GoetyDelightCookingPotSupport;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ModList;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public final class FarmersDelightRSModule implements IModIntegration {

    public static final FarmersDelightRSModule INSTANCE = new FarmersDelightRSModule();

    private FarmersDelightRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_FARMERSDELIGHT;
    }

    @Override
    public String modId() {
        return "farmersdelight";
    }

    @Override
    public void registerModType() {
        boolean farmersSpell = ModList.get().isLoaded(ModIds.FARMERS_SPELL);
        boolean goetyDelight = ModList.get().isLoaded(ModIds.GOETYDELIGHT);
        String cookingRecipe = "vectorwing.farmersdelight.common.crafting.CookingPotRecipe";
        List<String> potRecipes = new ArrayList<>(List.of(cookingRecipe));
        List<String[]> potCategories = new ArrayList<>();
        potCategories.add(new String[]{"farmersdelight:cooking"});
        if (farmersSpell) {
            potRecipes.add(FarmersSpellPotSupport.RECIPE_CLASS);
            potCategories.add(new String[]{FarmersSpellPotSupport.RECIPE_TYPE_ID});
        }
        if (goetyDelight) {
            potRecipes.add(GoetyDelightCookingPotSupport.WORKSTATION_RECIPE_CLASS);
            potCategories.addAll(List.of(
                    new String[]{"goetydelight:cursed_cooking"},
                    new String[]{"goetydelight:cursed_brazier"},
                    new String[]{"goetydelight:apocalyptium_cooking"},
                    new String[]{"goetydelight:apocalyptium_brazier"}));
        }
        // Specific: Cooking Pot recipes
        BatchDelegateRegistry.register("farmersdelight_cooking_pot",
                potRecipes.toArray(String[]::new),
                new String[]{"cooking_pot"},
                new String[]{"farmersdelight_cooking_pot"},
                CookingPotBatchDelegate::new);
        ModType.configureJei("farmersdelight_cooking_pot",
                potCategories.toArray(String[][]::new),
                potRecipes.stream().map(name -> new String[]{name}).toArray(String[][]::new));

        if (ModList.get().isLoaded(ModIds.MINERS_DELIGHT)) {
            BatchDelegateRegistry.register(ModIds.ID_MD_COPPER_POT,
                    new String[0],
                    new String[]{"copper_pot"},
                    new String[]{ModIds.ID_MD_COPPER_POT},
                    MinersDelightCopperPotBatchDelegate::new);
            ModType.configureJei(ModIds.ID_MD_COPPER_POT,
                    new String[][]{{"miners_delight:cooking", ModIds.ID_MD_COPPER_POT}},
                    null);
        }

        // Twilight Delight 炽铁锅：与农夫乐事烹饪锅同构（同槽位、同配方、同容器），
        // 仅热源判定不同（自供热）。配方前缀故意留空，避免抢走 twilightdelight
        // 自己的 SimpleFrozenRecipe（冰霜配方，非锅具）；分类沿用 FD 烹饪锅配方。
        if (ModList.get().isLoaded(ModIds.TWILIGHTDELIGHT)) {
            BatchDelegateRegistry.register(ModIds.ID_TD_FIERY_POT,
                    new String[0],
                    new String[]{"fiery_cooking_pot", "fiery_pot"},
                    new String[]{ModIds.ID_TD_FIERY_POT},
                    TwilightDelightFieryPotBatchDelegate::new)
                    .confirmPureProjection("炽铁锅食材与容器由共享账本预留，成品在独占机器槽内结算");
            ModType.configureJei(ModIds.ID_TD_FIERY_POT,
                    new String[][]{{"farmersdelight:cooking", ModIds.ID_TD_FIERY_POT}},
                    null);
        }

        // Specific: Skillet (campfire-like recipes)
        // Registered after vanilla_machine (modules run in onCommonSetup, after
        // constructor).  With >= in classifyRecipe, this takes priority over
        // vanilla_machine for CampfireCookingRecipe classification.
        // vanilla_campfire blockKey prefix is included as an alias so that old
        // campfire bindings (created before FD support was added) still resolve
        // to farmersdelight_skillet and match CampfireCookingRecipe recipes.
        BatchDelegateRegistry.register("farmersdelight_skillet",
                new String[]{"net.minecraft.world.item.crafting.CampfireCookingRecipe"},
                new String[]{"skillet"},
                new String[]{"farmersdelight_skillet", "vanilla_campfire"},
                SkilletBatchDelegate::new);
        ModType.configureJei("farmersdelight_skillet",
                new String[][]{{"minecraft:campfire", "farmersdelight_skillet"}},
                new String[][]{{"net.minecraft.world.item.crafting.CampfireCookingRecipe", "farmersdelight_skillet"}});

        // Specific: Cutting Board. Its outputs may be independently randomized and
        // its knife/shears tool loses durability, so keep execution serial and
        // let the delegate return the exact rolled stacks to the network.
        ModType cuttingBoard = BatchDelegateRegistry.register(ModIds.ID_FD_CUTTING_BOARD,
                new String[]{"vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe"},
                new String[]{"cutting_board", "cuttingboard"},
                new String[]{ModIds.ID_FD_CUTTING_BOARD},
                CuttingBoardBatchDelegate::new);
        // 按配方判断主产物是否必出，概率副产物不计入递归所需产量。
        cuttingBoard.allowDeterministicProjection(
                "砧板仅投影必出的主产物，工具按实际耐久结算");
        ModType.configureJei(ModIds.ID_FD_CUTTING_BOARD,
                new String[][]{{"farmersdelight:cutting", ModIds.ID_FD_CUTTING_BOARD}},
                new String[][]{{"vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe",
                        ModIds.ID_FD_CUTTING_BOARD}});

        // General fallback for any future Farmer's Delight recipe types
        BatchDelegateRegistry.register("farmersdelight",
                new String[]{"vectorwing.farmersdelight."},
                new String[]{"farmersdelight"},
                new String[0],
                GenericBatchDelegate::new);
        // The generic fallback has no bindable machine. Do not expose it to JEI:
        // a broad class-prefix mapping would put cooking-pot buttons on cutting
        // board and decomposition recipes even when those machines are unbound.
    }

    @Override
    public void registerBindingTargets() {
        // Cooking Pot — has GUI (MenuProvider)
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "farmersdelight", ModType.byId("farmersdelight_cooking_pot"),
                RSIntegrationConfig.ENABLE_FARMERSDELIGHT,
                List.of("vectorwing.farmersdelight.common.block.CookingPotBlock"),
                "farmersdelight_cooking_pot", true
        ));

        if (ModList.get().isLoaded(ModIds.FARMERS_SPELL)) {
            BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                    ModIds.FARMERS_SPELL, ModType.byId(ModIds.ID_FD_COOKING_POT),
                    RSIntegrationConfig.ENABLE_FARMERSDELIGHT, List.of(FarmersSpellPotSupport.BLOCK_CLASS),
                    List.of(FarmersSpellPotSupport.BLOCK_ID), ModIds.ID_FD_COOKING_POT, true));
        }

        if (ModList.get().isLoaded(ModIds.GOETYDELIGHT)) {
            BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                    ModIds.GOETYDELIGHT, ModType.byId(ModIds.ID_FD_COOKING_POT),
                    RSIntegrationConfig.ENABLE_FARMERSDELIGHT,
                    List.of("net.v_black_cat.goetydelight.block.CursedIngotPotBlock",
                            "net.v_black_cat.goetydelight.compat.goetyrevelation.block.ApocalyptiumCookingPotBlock"),
                    List.of("goetydelight:cursed_ingot_pot", "goetydelight:apocalyptium_cooking_pot"),
                    ModIds.ID_FD_COOKING_POT, true
            ));
        }

        // Skillet — no GUI, world-interaction (QUICK)
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "farmersdelight", ModType.byId("farmersdelight_skillet"),
                RSIntegrationConfig.ENABLE_FARMERSDELIGHT,
                List.of("vectorwing.farmersdelight.common.block.SkilletBlock"),
                "farmersdelight_skillet", false
        ));

        // Iron's Spell's Delight Arcane Stove uses the same CampfireCookingRecipe
        // contract as a skillet, but needs a player mana/essence interaction to
        // start burning. The delegate detects this BE and invokes that native
        // interaction with a temporary empty hand.
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "irons_spells_delight", ModType.byId("farmersdelight_skillet"),
                RSIntegrationConfig.ENABLE_FARMERSDELIGHT,
                List.of("com.inolia_zaicek.irons_spells_delight.blocks.ArcaneStoveBlock"),
                List.of("irons_spells_delight:arcane_stove"),
                "farmersdelight_skillet", false
        ));

        if (ModList.get().isLoaded(ModIds.MINERS_DELIGHT)) {
            BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                    ModIds.MINERS_DELIGHT, ModType.byId(ModIds.ID_MD_COPPER_POT),
                    RSIntegrationConfig.ENABLE_FARMERSDELIGHT,
                    List.of("com.sammy.minersdelight.content.block.copper_pot.CopperPotBlock"),
                    ModIds.ID_MD_COPPER_POT, true
            ));
        }

        if (ModList.get().isLoaded(ModIds.TWILIGHTDELIGHT)) {
            BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                    ModIds.TWILIGHTDELIGHT, ModType.byId(ModIds.ID_TD_FIERY_POT),
                    RSIntegrationConfig.ENABLE_TWILIGHT_DELIGHT,
                    List.of("dev.xkmc.twilightdelight.content.block.FieryCookingPotBlock"),
                    ModIds.ID_TD_FIERY_POT, true
            ));
        }

        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "farmersdelight", ModType.byId(ModIds.ID_FD_CUTTING_BOARD),
                RSIntegrationConfig.ENABLE_FARMERSDELIGHT,
                List.of("vectorwing.farmersdelight.common.block.CuttingBoardBlock"),
                ModIds.ID_FD_CUTTING_BOARD, false
        ));

        // Campfire — also registered under farmersdelight_skillet so that
        // vanilla campfires continue to work after CampfireCookingRecipe
        // classification is taken over by this module.
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "minecraft", ModType.byId("farmersdelight_skillet"),
                RSIntegrationConfig.ENABLE_FARMERSDELIGHT,
                List.of("net.minecraft.world.level.block.CampfireBlock"),
                "farmersdelight_skillet", false
        ));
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
        ModRecipeHandlers.register(new FarmersDelightRecipeHandler());
        ModRecipeHandlers.register(new CuttingBoardRecipeHandler());
    }

    @Override
    public void registerNetworkPackets() {}

    @Override
    public void initCommon() {
        if (ModList.get().isLoaded(ModIds.MINERS_DELIGHT)) {
            MinersDelightCopperPotSupport.register();
        }
    }

    @Override
    public Supplier<DistExecutor.SafeRunnable> clientInitSupplier() {
        return () -> () -> {};
    }
}
