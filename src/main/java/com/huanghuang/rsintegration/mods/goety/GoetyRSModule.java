package com.huanghuang.rsintegration.mods.goety;
import com.huanghuang.rsintegration.mods.goety.magic.GoetySoulTotemCrafting;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.goety.magic.SoulPlanWarnings;
import com.huanghuang.rsintegration.mods.common.RitualCandidateWarnings;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Preview;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import mezz.jei.api.registration.IRecipeTransferRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.DistExecutor;

import java.util.List;
import java.util.function.Supplier;

public final class GoetyRSModule implements IModIntegration {

    public static final GoetyRSModule INSTANCE = new GoetyRSModule();
    public static final String BRAZIER_TYPE_ID = GoetyRecipeHandler.BRAZIER_TYPE_ID;
    public static final String ARCA_TYPE_ID = "goety_arca";
    public static final List<String> CURSED_INFUSER_BLOCK_CLASSES = List.of(
            "com.Polarice3.Goety.common.blocks.CursedInfuserBlock",
            "com.Polarice3.Goety.common.blocks.GrimInfuserBlock",
            "com.k1sak1.goetyawaken.common.blocks.DarkMenderBlock");
    public static final List<String> CURSED_INFUSER_BLOCK_IDS = List.of(
            "goety:cursed_infuser",
            "goety:grim_infuser",
            "goetyawaken:dark_mender");

    private GoetyRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_GOETY;
    }

    @Override
    public String modId() {
        return "goety";
    }

    @Override
    public void registerModType() {
        BatchDelegateRegistry.register("goety_cursed_infuser",
                new String[]{"com.Polarice3.Goety.common.crafting.CursedInfuserRecipes"},
                new String[]{"cursed_infuser", "grim_infuser", "dark_mender"},
                new String[]{"goety_cursed_infuser"},
                BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.goety.CursedInfuserBatchDelegate"));
        ModType.configureJei("goety_cursed_infuser",
                new String[][]{{"goety:cursed_infuser"}},
                new String[][]{{"com.Polarice3.Goety.common.crafting.CursedInfuserRecipes", "goety_cursed_infuser"}});
        BatchDelegateRegistry.register("goety",
                new String[]{"com.Polarice3.Goety.common.crafting.RitualRecipe"},
                new String[]{"dark_altar"},
                new String[]{"goety_altar"},
                BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.goety.GoetyBatchDelegate"));
        ModType.configureJei("goety",
                null,
                new String[][]{{"com.Polarice3.Goety.common.crafting.RitualRecipe", "goety_altar"}});
        BatchDelegateRegistry.register(BRAZIER_TYPE_ID,
                new String[]{"com.Polarice3.Goety.common.crafting.BrazierRecipe"},
                new String[]{"necro_brazier"},
                new String[]{"goety"},
                BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.goety.GoetyBatchDelegate"));
        ModType.configureJei(BRAZIER_TYPE_ID,
                new String[][]{{"goety:brazier", "goety"}},
                new String[][]{{"com.Polarice3.Goety.common.crafting.BrazierRecipe", "goety"}});
        BatchDelegateRegistry.register(ARCA_TYPE_ID,
                new String[0], new String[]{"arca"}, new String[]{"goety_arca"},
                GenericBatchDelegate::new);
    }

    @Override
    public void registerBindingTargets() {
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "goety", ModType.CUSTOM_GUI, RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS,
                List.of(), List.of("goety:dark_anvil"), "custom_gui", true));
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "goety", ModType.byId("goety_cursed_infuser"), RSIntegrationConfig.ENABLE_GOETY,
                CURSED_INFUSER_BLOCK_CLASSES, CURSED_INFUSER_BLOCK_IDS,
                "goety_cursed_infuser", false));
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "goety", ModType.byId(BRAZIER_TYPE_ID), RSIntegrationConfig.ENABLE_GOETY, List.of(
                "com.Polarice3.Goety.common.blocks.NecroBrazierBlock"
        ), "goety", false));
        // 黑暗祭坛在世界中摆料并用法杖触发，无容器界面。
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "goety", ModType.byId("goety"), RSIntegrationConfig.ENABLE_GOETY, List.of(
                "com.Polarice3.Goety.common.blocks.DarkAltarBlock"
        ), "goety_altar", false));
        BindingEventHandler.registerBindingValidator("goety_cursed_infuser",
                GoetyInfuserMachineSupport::bindingProblem);
        // Arca 不执行配方，只作为玩家灵魂能量的溢出接收目标。
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "goety", ModType.byId(ARCA_TYPE_ID), RSIntegrationConfig.ENABLE_GOETY,
                List.of("com.Polarice3.Goety.common.blocks.ArcaBlock"),
                List.of("goety:arca"), "goety_arca", false));
    }

    @Override
    public void registerRecipeHandler() {
        GoetyDynamicRitualRecipe.registerTargets();
        CraftPrerequisiteChecks.SERVER.registerPreview((binding, steps) -> {
            var check = GoetyBatchDelegate.checkPlanPrerequisites(binding.player(), binding.recipe(),
                    binding.dimension(), binding.position());
            return Preview.of(check.warnings(), check.blocked());
        }, true, ModIds.GOETY, "goety_brazier");
        CraftPrerequisiteChecks.SERVER.registerCandidates(ModIds.GOETY, binding -> RitualCandidateWarnings.describe(
                GoetyBatchDelegate.getPlanMachineCandidates(binding.player(), binding.recipe(), binding.endpoint())));
        CraftPrerequisiteChecks.SERVER.registerTotals(MagicResourceKind.SOUL, SoulPlanWarnings::totals);
        ModRecipeHandlers.register(new CursedInfuserRecipeHandler());
        ModRecipeHandlers.register(GoetyRecipeHandler.ritual());
        ModRecipeHandlers.register(GoetyRecipeHandler.brazier());
    }

    @Override
    public void initCommon() {
        GoetySoulTotemCrafting.register();
        com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks.registerMachineHook(
                ModIds.GOETY,
                new com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks.MachinePlanningHook() {
                    @Override
                    public com.huanghuang.rsintegration.crafting.plan.MachineCandidateView firstReadyMachine(
                            net.minecraft.server.level.ServerPlayer player,
                            net.minecraft.world.item.crafting.Recipe<?> recipe,
                            @javax.annotation.Nullable com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint endpoint) {
                        return GoetyBatchDelegate.firstReadyPlanMachine(player, recipe, endpoint);
                    }

                    @Override
                    public com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph refreshInitialMaterials(
                            com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph graph,
                            boolean isDirectModType,
                            net.minecraft.server.level.ServerPlayer player,
                            java.util.function.Supplier<com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint> endpoint) {
                        return GoetyInitialMaterials.refresh(graph, isDirectModType, player, endpoint);
                    }

                    @Override
                    public boolean collectExtraAvailability(
                            net.minecraft.server.level.ServerPlayer player,
                            @javax.annotation.Nullable net.minecraft.server.level.ServerLevel machineLevel,
                            net.minecraft.core.BlockPos machinePos,
                            net.minecraft.world.item.crafting.Recipe<?> recipe,
                            List<net.minecraft.world.item.ItemStack> out) {
                        if (!GoetyRecipeHandler.isRitualRecipe(recipe)) return true;
                        if (machineLevel == null) return false;
                        List<net.minecraft.world.item.ItemStack> pedestals =
                                GoetyMaterialAvailability.pedestalItems(machineLevel, machinePos, recipe);
                        if (pedestals == null) return false;
                        out.addAll(pedestals);
                        out.addAll(player.getInventory().offhand);
                        return true;
                    }
                });
        RsiCore.LOGGER.debug("Goety RS module common init done.");
    }

    @Override
    public void registerNetworkPackets() {
    }

    @Override
    public Supplier<DistExecutor.SafeRunnable> clientInitSupplier() {
        return () -> () -> MinecraftForge.EVENT_BUS.register(GoetyGuiClientEventHandler.class);
    }

    public void onJeiRuntimeAvailable(IJeiRuntime jeiRuntime) {
    }

    public void onJeiRuntimeUnavailable() {
    }

    public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration) {
    }
}
