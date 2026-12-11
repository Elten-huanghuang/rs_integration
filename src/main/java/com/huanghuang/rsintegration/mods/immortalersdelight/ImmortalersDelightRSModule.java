package com.huanghuang.rsintegration.mods.immortalersdelight;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.HandlerVirtualExchangeBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.Map;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class ImmortalersDelightRSModule implements IModIntegration {
    public static final ImmortalersDelightRSModule INSTANCE = new ImmortalersDelightRSModule();
    public static final String HOT_SPRING_TYPE_ID = ImmortalersDelightHotSpringRecipeHandler.HOT_SPRING_TYPE_ID;

    private ImmortalersDelightRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_IMMORTERS_DELIGHT; }
    @Override public String modId() { return "immortalers_delight"; }

    @Override
    public void registerModType() {
        String rp = "com.renyigesai.immortalers_delight.recipe.";
        typeJei("immortalers_delight",
                s(rp + "EnchantalCoolerRecipe", rp + "PillagerKnifeAddPotionRecipe"),
                s("enchantal_cooler"), s(), EnchantalCoolerBatchDelegate::new,
                singles("immortalers_delight:enchantal_cooler"),
                pairs(rp + "EnchantalCoolerRecipe", "immortalers_delight",
                        rp + "PillagerKnifeAddPotionRecipe", "immortalers_delight"));
        BatchDelegateRegistry.registerVirtual(HOT_SPRING_TYPE_ID,
                s(ImmortalersDelightHotSpringRecipeHandler.RECIPE_CLASS), HandlerVirtualExchangeBatchDelegate::new);
        ModType.configureJei(HOT_SPRING_TYPE_ID,
                pairs("immortalers_delight:hot_spring", HOT_SPRING_TYPE_ID),
                pairs(ImmortalersDelightHotSpringRecipeHandler.RECIPE_CLASS, HOT_SPRING_TYPE_ID),
                "gui.rs_integration.jei.immortalers_hot_spring_craft");
    }

    @Override
    public void registerBindingTargets() {
        bind("immortalers_delight", "immortalers_delight", RSIntegrationConfig.ENABLE_IMMORTERS_DELIGHT,
                "com.renyigesai.immortalers_delight.block.enchantal_cooler.EnchantalCoolerBlock", true);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(EnchantalCoolerBatchDelegate::getPlanWarnings, ModIds.IMMORTERS_DELIGHT);
        registerHandler(new EnchantalCoolerRecipeHandler());
        registerHandler(new ImmortalersDelightHotSpringRecipeHandler());
    }

    @Override
    public void initCommon() {
        ModPlanningHooks.registerFuelHook(new ModPlanningHooks.PreviewFuelHook() {
            @Override
            public Component checkFuelShortage(String modTypeId, ServerPlayer player, ResourceLocation recipeId,
                                               ResourceLocation dim, BlockPos pos, Map<StackKey, Long> available,
                                               int repeatCount) {
                if (!ModIds.IMMORTERS_DELIGHT.equals(modTypeId)) return null;
                long requiredFuel = repeatCount;
                long availableFuel = EnchantalCoolerBatchDelegate.availableFuelUnits(
                        player, recipeId, dim, pos, available);
                return availableFuel < requiredFuel
                        ? Component.translatable("rsi.cooler.fuel_shortage", requiredFuel, availableFuel) : null;
            }
        });
    }
}
