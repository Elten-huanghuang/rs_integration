package com.huanghuang.rsintegration.mods.botania;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.TotalsContext;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.TotalsResult;
import com.huanghuang.rsintegration.magic.MagicResourceCostCatalog;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.ArrayList;
import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class BotaniaRSModule implements IModIntegration {
    public static final BotaniaRSModule INSTANCE = new BotaniaRSModule();
    private BotaniaRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_BOTANIA; }
    @Override public String modId() { return "botania"; }

    @Override
    public void registerModType() {
        String manaInfusion = "vazkii.botania.common.crafting.ManaInfusionRecipe";
        String[] poolKeys = s("conjuration_catalyst", "alchemy_catalyst", "mana_pool");
        typeJei("botania_mana_pool", s(manaInfusion), poolKeys, poolKeys,
                delegateSupplier("com.huanghuang.rsintegration.mods.botania.ManaPoolBatchDelegate"),
                pairs("botania:mana_pool", "mana_pool"), pairs(manaInfusion, "mana_pool"));
        regBotania("botania_apothecary", "PetalsRecipe", "apothecary", "PetalApothecaryBatchDelegate", "botania:petals");
        regBotania("botania_runic_altar", "RunicAltarRecipe", "runic_altar", "RunicAltarBatchDelegate", "botania:runic_altar");
        regBotania("botania_brewery", "BotanicalBreweryRecipe", "brewery", "BotanicalBreweryBatchDelegate", "botania:brewery");
        regBotania("botania_elven_trade", "ElvenTradeRecipe", "alfheim_portal", "ElvenTradeBatchDelegate", "botania:elven_trade");
        regBotania("botania_terra_plate", "RecipeTerraPlate", "terra_plate", "TerraPlateBatchDelegate", "botania:terra_plate");
        regBotania("botania_pure_daisy", "PureDaisyRecipe", "pure_daisy", "PureDaisyBlockConversionDelegate", "botania:pure_daisy");

        typeJei("mythicbotany_mana_infuser", s("mythicbotany.infuser.InfuserRecipe"), s("mana_infuser"), s("mana_infuser"),
                delegateSupplier("com.huanghuang.rsintegration.mods.botania.MythicBotanyManaInfuserBatchDelegate"),
                pairs("mythicbotany:infuser", "mana_infuser"),
                pairs("mythicbotany.infuser.InfuserRecipe", "mana_infuser"));
        ModType.registerRecipeClassifier("mythicbotany_infuser", recipe -> {
            try {
                ResourceLocation serializerId = BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer());
                if (new ResourceLocation("mythicbotany", "infuser").equals(serializerId)) {
                    return ModType.findById("mythicbotany_mana_infuser");
                }
            } catch (UnsupportedOperationException ignored) {}
            return null;
        });
    }

    private static void regBotania(String id, String recipeClass, String blockKey, String delegate, String uid) {
        String rc = "vazkii.botania.common.crafting." + recipeClass;
        typeJei(id, s(rc), s(blockKey), s(blockKey),
                delegateSupplier("com.huanghuang.rsintegration.mods.botania." + delegate),
                pairs(uid, blockKey), pairs(rc, blockKey));
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_BOTANIA;
        // ConjurationCatalystBlock extends AlchemyCatalystBlock; register leaf first.
        target("botania_mana_pool", "conjuration_catalyst", "vazkii.botania.common.block.mana.ConjurationCatalystBlock");
        target("botania_mana_pool", "alchemy_catalyst", "vazkii.botania.common.block.mana.AlchemyCatalystBlock");
        target("botania_mana_pool", "mana_pool", "vazkii.botania.common.block.mana.ManaPoolBlock");
        bindIds("improved_botania_pools", "botania_mana_pool", flag, List.of(),
                List.of("improved_botania_pools:alfheim_mana_pool", "improved_botania_pools:asgard_mana_pool",
                        "improved_botania_pools:muspelheim_mana_pool", "improved_botania_pools:nilfheim_mana_pool"),
                "mana_pool", false);
        target("botania_apothecary", "apothecary", "vazkii.botania.common.block.PetalApothecaryBlock");
        target("botania_runic_altar", "runic_altar", "vazkii.botania.common.block.mana.RunicAltarBlock");
        target("botania_brewery", "brewery", "vazkii.botania.common.block.mana.BotanicalBreweryBlock");
        target("botania_elven_trade", "alfheim_portal", "vazkii.botania.common.block.AlfheimPortalBlock");
        target("botania_terra_plate", "terra_plate", "vazkii.botania.common.block.mana.TerrestrialAgglomerationPlateBlock");
        bind("mythicbotany", "mythicbotany_mana_infuser", flag,
                List.of("mythicbotany.infuser.BlockManaInfuser"), "mana_infuser", false);
        bindIds("botania", "botania_pure_daisy", flag, List.of(),
                List.of("botania:pure_daisy", "botania:floating_pure_daisy"), "pure_daisy", false);
    }

    private static void target(String typeId, String key, String blockClass) {
        bind("botania", typeId, RSIntegrationConfig.ENABLE_BOTANIA, List.of(blockClass), key, false);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerTotals(MagicResourceKind.MANA, BotaniaRSModule::planManaTotals);
        registerHandler(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.MANA_POOL, "botania_mana_pool"));
        registerHandler(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.APOTHECARY, "botania_apothecary"));
        registerHandler(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.RUNIC_ALTAR, "botania_runic_altar"));
        registerHandler(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.BREWERY, "botania_brewery"));
        registerHandler(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.ELVEN_TRADE, "botania_elven_trade"));
        registerHandler(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.TERRA_PLATE, "botania_terra_plate"));
        registerHandler(new BotaniaRecipeHandler(BotaniaRecipeHandler.Kind.PURE_DAISY, "botania_pure_daisy"));
        registerHandler(new MythicBotanyInfuserRecipeHandler());
    }

    static TotalsResult planManaTotals(TotalsContext context) {
        List<Component> warnings = new ArrayList<>();
        long totalBotaniaMana = context.plannedCosts().getOrDefault(MagicResourceKind.MANA, -1L);
        if (totalBotaniaMana < 0L) {
            totalBotaniaMana = 0L;
            for (PlanStep step : context.steps()) {
                Recipe<?> stepRecipe = context.recipe(step);
                int manaPerBatch = stepRecipe == null ? 0 : MagicResourceCostCatalog.botaniaManaCost(stepRecipe);
                if (manaPerBatch > 0) {
                    totalBotaniaMana = Math.min(Long.MAX_VALUE,
                            totalBotaniaMana + (long) manaPerBatch * Math.max(1, step.batches()));
                }
            }
        }
        if (totalBotaniaMana > 0) {
            warnings.add(Component.translatable("rsi.botania.warn.total_mana_required",
                    String.format("%,d", totalBotaniaMana)));
        }
        return new TotalsResult(warnings, false);
    }
}
