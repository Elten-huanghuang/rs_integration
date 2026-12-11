package com.huanghuang.rsintegration.mods.botania;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.TotalsContext;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.TotalsResult;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.network.chat.Component;
import java.util.ArrayList;
import com.huanghuang.rsintegration.magic.MagicResourceCostCatalog;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

public final class BotaniaRSModule implements IModIntegration {
    public static final BotaniaRSModule INSTANCE = new BotaniaRSModule();
    private BotaniaRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_BOTANIA; }
    @Override public String modId() { return "botania"; }

    @Override public void registerModType() {
        BatchDelegateRegistry.register("botania_mana_pool",
                new String[]{"vazkii.botania.common.crafting.ManaInfusionRecipe"},
                new String[]{"conjuration_catalyst", "alchemy_catalyst", "mana_pool"},
                new String[]{"conjuration_catalyst", "alchemy_catalyst", "mana_pool"},
                BatchDelegateRegistry.delegateSupplier(
                        "com.huanghuang.rsintegration.mods.botania.ManaPoolBatchDelegate"));
        configureJei("botania_mana_pool", "botania:mana_pool", "ManaInfusionRecipe", "mana_pool");
        register("botania_apothecary", "PetalsRecipe", "apothecary", "PetalApothecaryBatchDelegate");
        configureJei("botania_apothecary", "botania:petals", "PetalsRecipe", "apothecary");
        register("botania_runic_altar", "RunicAltarRecipe", "runic_altar", "RunicAltarBatchDelegate");
        configureJei("botania_runic_altar", "botania:runic_altar", "RunicAltarRecipe", "runic_altar");
        register("botania_brewery", "BotanicalBreweryRecipe", "brewery", "BotanicalBreweryBatchDelegate");
        configureJei("botania_brewery", "botania:brewery", "BotanicalBreweryRecipe", "brewery");
        register("botania_elven_trade", "ElvenTradeRecipe", "alfheim_portal", "ElvenTradeBatchDelegate");
        configureJei("botania_elven_trade", "botania:elven_trade", "ElvenTradeRecipe", "alfheim_portal");
        register("botania_terra_plate", "RecipeTerraPlate", "terra_plate", "TerraPlateBatchDelegate");
        configureJei("botania_terra_plate", "botania:terra_plate", "RecipeTerraPlate", "terra_plate");
        register("botania_pure_daisy", "PureDaisyRecipe", "pure_daisy", "PureDaisyBlockConversionDelegate");
        configureJei("botania_pure_daisy", "botania:pure_daisy", "PureDaisyRecipe", "pure_daisy");

        BatchDelegateRegistry.register("mythicbotany_mana_infuser",
                new String[]{"mythicbotany.infuser.InfuserRecipe"},
                new String[]{"mana_infuser"}, new String[]{"mana_infuser"},
                BatchDelegateRegistry.delegateSupplier(
                        "com.huanghuang.rsintegration.mods.botania.MythicBotanyManaInfuserBatchDelegate"));
        ModType.configureJei("mythicbotany_mana_infuser",
                new String[][]{{"mythicbotany:infuser", "mana_infuser"}},
                new String[][]{{"mythicbotany.infuser.InfuserRecipe", "mana_infuser"}});
        ModType.registerRecipeClassifier("mythicbotany_infuser", recipe -> {
            try {
                ResourceLocation serializerId = BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer());
                if (new ResourceLocation("mythicbotany", "infuser").equals(serializerId)) {
                    return ModType.findById("mythicbotany_mana_infuser");
                }
            } catch (UnsupportedOperationException ignored) {
            }
            return null;
        });
    }

    private static void configureJei(String id, String uid, String recipeClass,
                                     String bindingFilter) {
        ModType.configureJei(id,
                new String[][]{{uid, bindingFilter}},
                new String[][]{{"vazkii.botania.common.crafting." + recipeClass, bindingFilter}});
    }
    private static void register(String id, String recipeClass, String blockKey, String delegate) {
        BatchDelegateRegistry.register(id,
                new String[]{"vazkii.botania.common.crafting." + recipeClass},
                new String[]{blockKey}, new String[]{blockKey},
                BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.botania." + delegate));
    }

    @Override public void registerBindingTargets() {
        // ConjurationCatalystBlock extends AlchemyCatalystBlock; register the leaf first so binding uses the concrete key.
        target("botania_mana_pool", "conjuration_catalyst", "vazkii.botania.common.block.mana.ConjurationCatalystBlock");
        target("botania_mana_pool", "alchemy_catalyst", "vazkii.botania.common.block.mana.AlchemyCatalystBlock");
        target("botania_mana_pool", "mana_pool", "vazkii.botania.common.block.mana.ManaPoolBlock");
        // Improved Botania Pools uses a different block class, but its pool tile
        // extends Botania's ManaPoolBlockEntity and exposes the same infusion API.
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "improved_botania_pools", ModType.byId("botania_mana_pool"),
                RSIntegrationConfig.ENABLE_BOTANIA,
                List.of(),
                List.of(
                        "improved_botania_pools:alfheim_mana_pool",
                        "improved_botania_pools:asgard_mana_pool",
                        "improved_botania_pools:muspelheim_mana_pool",
                        "improved_botania_pools:nilfheim_mana_pool"),
                "mana_pool", false));
        target("botania_apothecary", "apothecary", "vazkii.botania.common.block.PetalApothecaryBlock");
        target("botania_runic_altar", "runic_altar", "vazkii.botania.common.block.mana.RunicAltarBlock");
        target("botania_brewery", "brewery", "vazkii.botania.common.block.mana.BotanicalBreweryBlock");
        target("botania_elven_trade", "alfheim_portal", "vazkii.botania.common.block.AlfheimPortalBlock");
        target("botania_terra_plate", "terra_plate", "vazkii.botania.common.block.mana.TerrestrialAgglomerationPlateBlock");
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "mythicbotany", ModType.byId("mythicbotany_mana_infuser"),
                RSIntegrationConfig.ENABLE_BOTANIA,
                List.of("mythicbotany.infuser.BlockManaInfuser"),
                "mana_infuser", false));
        // 浮空白雏菊与白雏菊共用同一个方块实体（PureDaisyBlockEntity），转化能力完全一致，
        // 因此按方块注册名一并允许绑定；浮空特种花共用 FloatingSpecialFlowerBlock，
        // 无法按类名区分，只能逐个列出注册名。
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "botania", ModType.byId("botania_pure_daisy"), RSIntegrationConfig.ENABLE_BOTANIA,
                List.of(), List.of("botania:pure_daisy", "botania:floating_pure_daisy"), "pure_daisy", false));
    }

    private static void target(String type, String key, String blockClass) {
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "botania", ModType.byId(type), RSIntegrationConfig.ENABLE_BOTANIA,
                List.of(blockClass), key, false));
    }

    @Override public void registerNetworkPackets() {}
    @Override public void initCommon() {}

    @Override public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerTotals(MagicResourceKind.MANA, BotaniaRSModule::planManaTotals);
        ModRecipeHandlers.register(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.MANA_POOL, "botania_mana_pool"));
        ModRecipeHandlers.register(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.APOTHECARY, "botania_apothecary"));
        ModRecipeHandlers.register(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.RUNIC_ALTAR, "botania_runic_altar"));
        ModRecipeHandlers.register(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.BREWERY, "botania_brewery"));
        ModRecipeHandlers.register(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.ELVEN_TRADE, "botania_elven_trade"));
        ModRecipeHandlers.register(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.TERRA_PLATE, "botania_terra_plate"));
        ModRecipeHandlers.register(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.PURE_DAISY, "botania_pure_daisy"));
        ModRecipeHandlers.register(new MythicBotanyInfuserRecipeHandler());
    }

    static TotalsResult planManaTotals(TotalsContext context) {
        List<Component> warnings = new ArrayList<>();
        long totalBotaniaMana =
                context.plannedCosts().getOrDefault(MagicResourceKind.MANA, -1L);
        if (totalBotaniaMana < 0L) {
            totalBotaniaMana = 0L;
            for (PlanStep step : context.steps()) {
                Recipe<?> stepRecipe = context.recipe(step);
                int manaPerBatch = stepRecipe == null
                        ? 0 : MagicResourceCostCatalog.botaniaManaCost(stepRecipe);
                if (manaPerBatch > 0) {
                    totalBotaniaMana = Math.min(Long.MAX_VALUE,
                            totalBotaniaMana
                                    + (long) manaPerBatch
                                    * Math.max(1, step.batches()));
                }
            }
        }
        if (totalBotaniaMana > 0) {
            warnings.add(Component.translatable(
                    "rsi.botania.warn.total_mana_required",
                    String.format("%,d", totalBotaniaMana)));
        }
        return new TotalsResult(warnings, false);
    }
}
