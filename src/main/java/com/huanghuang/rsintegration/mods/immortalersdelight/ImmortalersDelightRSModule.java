package com.huanghuang.rsintegration.mods.immortalersdelight;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.HandlerVirtualExchangeBatchDelegate;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.DistExecutor;

import java.util.List;
import java.util.function.Supplier;

public final class ImmortalersDelightRSModule implements IModIntegration {

    public static final ImmortalersDelightRSModule INSTANCE = new ImmortalersDelightRSModule();
    public static final String HOT_SPRING_TYPE_ID = ImmortalersDelightHotSpringRecipeHandler.HOT_SPRING_TYPE_ID;

    private ImmortalersDelightRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_IMMORTERS_DELIGHT;
    }

    @Override
    public String modId() {
        return "immortalers_delight";
    }

    @Override
    public void registerModType() {
        BatchDelegateRegistry.register("immortalers_delight",
                new String[]{
                        "com.renyigesai.immortalers_delight.recipe.EnchantalCoolerRecipe",
                        "com.renyigesai.immortalers_delight.recipe.PillagerKnifeAddPotionRecipe"
                },
                new String[]{"enchantal_cooler"},
                new String[0],
                EnchantalCoolerBatchDelegate::new);
        ModType.configureJei("immortalers_delight",
                new String[][]{{"immortalers_delight:enchantal_cooler"}},
                new String[][]{
                        {"com.renyigesai.immortalers_delight.recipe.EnchantalCoolerRecipe", "immortalers_delight"},
                        {"com.renyigesai.immortalers_delight.recipe.PillagerKnifeAddPotionRecipe", "immortalers_delight"}
                });
        BatchDelegateRegistry.registerVirtual(HOT_SPRING_TYPE_ID,
                new String[]{ImmortalersDelightHotSpringRecipeHandler.RECIPE_CLASS},
                HandlerVirtualExchangeBatchDelegate::new);
        ModType.configureJei(HOT_SPRING_TYPE_ID,
                new String[][]{{"immortalers_delight:hot_spring", HOT_SPRING_TYPE_ID}},
                new String[][]{{ImmortalersDelightHotSpringRecipeHandler.RECIPE_CLASS,
                        HOT_SPRING_TYPE_ID}},
                "gui.rs_integration.jei.immortalers_hot_spring_craft");
    }

    @Override
    public void registerBindingTargets() {
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "immortalers_delight", ModType.byId("immortalers_delight"),
                RSIntegrationConfig.ENABLE_IMMORTERS_DELIGHT,
                List.of("com.renyigesai.immortalers_delight.block.enchantal_cooler.EnchantalCoolerBlock"),
                "immortalers_delight"
        ));
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(EnchantalCoolerBatchDelegate::getPlanWarnings, ModIds.IMMORTERS_DELIGHT);
        ModRecipeHandlers.register(new EnchantalCoolerRecipeHandler());
        ModRecipeHandlers.register(new ImmortalersDelightHotSpringRecipeHandler());
    }

    @Override
    public void registerNetworkPackets() {}

    @Override
    public void initCommon() {
        com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks.registerFuelHook(
                new com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks.PreviewFuelHook() {
                    @Override
                    public net.minecraft.network.chat.Component checkFuelShortage(
                            String modTypeId,
                            net.minecraft.server.level.ServerPlayer player,
                            net.minecraft.resources.ResourceLocation recipeId,
                            net.minecraft.resources.ResourceLocation dim,
                            net.minecraft.core.BlockPos pos,
                            java.util.Map<com.huanghuang.rsintegration.crafting.model.StackKey, Long> available,
                            int repeatCount) {
                        if (!ModIds.IMMORTERS_DELIGHT.equals(modTypeId)) return null;
                        long requiredFuel = repeatCount;
                        long availableFuel = EnchantalCoolerBatchDelegate.availableFuelUnits(
                                player, recipeId, dim, pos, available);
                        if (availableFuel < requiredFuel) {
                            return net.minecraft.network.chat.Component.translatable(
                                    "rsi.cooler.fuel_shortage", requiredFuel, availableFuel);
                        }
                        return null;
                    }
                });
    }

    @Override
    public Supplier<DistExecutor.SafeRunnable> clientInitSupplier() {
        return () -> () -> {};
    }
}
