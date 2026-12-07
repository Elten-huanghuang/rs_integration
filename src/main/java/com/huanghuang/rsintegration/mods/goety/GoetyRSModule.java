package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.crafting.batch.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.goety.magic.SoulPlanWarnings;
import com.huanghuang.rsintegration.mods.common.RitualCandidateWarnings;
import com.huanghuang.rsintegration.crafting.batch.CraftPrerequisiteChecks.Preview;
import com.huanghuang.rsintegration.magic.MagicResourceKind;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.mods.goety.GoetyRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import mezz.jei.api.registration.IRecipeTransferRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.DistExecutor;
import com.huanghuang.rsintegration.mods.goety.CursedInfuserRecipeHandler;

import java.util.List;
import java.util.function.Supplier;

public final class GoetyRSModule implements IModIntegration {

    public static final GoetyRSModule INSTANCE = new GoetyRSModule();
    public static final String BRAZIER_TYPE_ID = "goety_brazier";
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
        ModType.register("goety_cursed_infuser",
                new String[]{"com.Polarice3.Goety.common.crafting.CursedInfuserRecipes"},
                new String[]{"cursed_infuser", "grim_infuser", "dark_mender"},
                new String[]{"goety_cursed_infuser"},
                ModType.delegateSupplier("com.huanghuang.rsintegration.mods.goety.CursedInfuserBatchDelegate"));
        ModType.configureJei("goety_cursed_infuser",
                new String[][]{{"goety:cursed_infuser"}},
                new String[][]{{"com.Polarice3.Goety.common.crafting.CursedInfuserRecipes", "goety_cursed_infuser"}});
        ModType.register("goety",
                new String[]{"com.Polarice3.Goety.common.crafting.RitualRecipe"},
                new String[]{"dark_altar"},
                new String[]{"goety_altar"},
                ModType.delegateSupplier("com.huanghuang.rsintegration.mods.goety.GoetyBatchDelegate"));
        ModType.configureJei("goety",
                null,
                new String[][]{{"com.Polarice3.Goety.common.crafting.RitualRecipe", "goety_altar"}});
        ModType.register(BRAZIER_TYPE_ID,
                new String[]{"com.Polarice3.Goety.common.crafting.BrazierRecipe"},
                new String[]{"necro_brazier"},
                new String[]{"goety"},
                ModType.delegateSupplier("com.huanghuang.rsintegration.mods.goety.GoetyBatchDelegate"));
        ModType.configureJei(BRAZIER_TYPE_ID,
                new String[][]{{"goety:brazier", "goety"}},
                new String[][]{{"com.Polarice3.Goety.common.crafting.BrazierRecipe", "goety"}});
        ModType.register(ARCA_TYPE_ID,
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
        // NecroBrazier is an in-world ritual block, no container GUI.
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "goety", ModType.byId(BRAZIER_TYPE_ID), RSIntegrationConfig.ENABLE_GOETY, List.of(
                "com.Polarice3.Goety.common.blocks.NecroBrazierBlock"
        ), "goety", false));
        // Dark Altar is in-world interaction (place items on top, wand-trigger), no container GUI.
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "goety", ModType.byId("goety"), RSIntegrationConfig.ENABLE_GOETY, List.of(
                "com.Polarice3.Goety.common.blocks.DarkAltarBlock"
        ), "goety_altar", false));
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
        RSIntegrationMod.LOGGER.debug("Goety RS module common init done.");
    }

    @Override
    public void registerNetworkPackets() {
        // Material status packets are registered by the common crafting channel.
    }

    @Override
    public Supplier<DistExecutor.SafeRunnable> clientInitSupplier() {
        return () -> () -> MinecraftForge.EVENT_BUS.register(GoetyGuiClientEventHandler.class);
    }

    public void onJeiRuntimeAvailable(IJeiRuntime jeiRuntime) {
        // no-op: Goety does not require JEI runtime integration
    }

    public void onJeiRuntimeUnavailable() {
        // Common recipe availability is cleared by the client lifecycle.
    }

    public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration) {
        // no-op: Goety does not use recipe transfer handlers
    }
}
