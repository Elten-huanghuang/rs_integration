package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Preview;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.common.RitualCandidateWarnings;
import com.huanghuang.rsintegration.mods.goety.magic.GoetySoulRefill;
import com.huanghuang.rsintegration.mods.goety.magic.GoetySoulTotemCrafting;
import com.huanghuang.rsintegration.mods.goety.magic.SoulPlanWarnings;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.util.ModIds;
import mezz.jei.api.registration.IRecipeTransferRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.DistExecutor;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Supplier;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class GoetyRSModule implements IModIntegration {
    public static final GoetyRSModule INSTANCE = new GoetyRSModule();
    public static final String BRAZIER_TYPE_ID = GoetyRecipeHandler.BRAZIER_TYPE_ID;
    public static final String ARCA_TYPE_ID = "goety_arca";
    public static final List<String> CURSED_INFUSER_BLOCK_CLASSES = List.of(
            "com.Polarice3.Goety.common.blocks.CursedInfuserBlock",
            "com.Polarice3.Goety.common.blocks.GrimInfuserBlock",
            "com.k1sak1.goetyawaken.common.blocks.DarkMenderBlock");
    public static final List<String> CURSED_INFUSER_BLOCK_IDS = List.of(
            "goety:cursed_infuser", "goety:grim_infuser", "goetyawaken:dark_mender");

    private GoetyRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_GOETY; }
    @Override public String modId() { return "goety"; }

    @Override
    public void registerModType() {
        String rp = "com.Polarice3.Goety.common.crafting.";
        var goetyDelegate = delegateSupplier("com.huanghuang.rsintegration.mods.goety.GoetyBatchDelegate");
        typeJei("goety_cursed_infuser", s(rp + "CursedInfuserRecipes"),
                s("cursed_infuser", "grim_infuser", "dark_mender"),
                delegateSupplier("com.huanghuang.rsintegration.mods.goety.CursedInfuserBatchDelegate"),
                singles("goety:cursed_infuser"), pairs(rp + "CursedInfuserRecipes", "goety_cursed_infuser"));
        typeJei("goety", s(rp + "RitualRecipe"), s("dark_altar"), s("goety_altar"), goetyDelegate,
                null, pairs(rp + "RitualRecipe", "goety_altar"));
        typeJei(BRAZIER_TYPE_ID, s(rp + "BrazierRecipe"), s("necro_brazier"), s("goety"), goetyDelegate,
                pairs("goety:brazier", "goety"), pairs(rp + "BrazierRecipe", "goety"));
        type(ARCA_TYPE_ID, s(), s("arca"), GenericBatchDelegate::new);
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_GOETY;
        bindIds("goety", "custom_gui", RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS, List.of("goety:dark_anvil"), true);
        bindIds("goety", "goety_cursed_infuser", flag, CURSED_INFUSER_BLOCK_CLASSES, CURSED_INFUSER_BLOCK_IDS,
                "goety_cursed_infuser", false);
        bind("goety", BRAZIER_TYPE_ID, flag, List.of("com.Polarice3.Goety.common.blocks.NecroBrazierBlock"), "goety", false);
        bind("goety", "goety", flag, List.of("com.Polarice3.Goety.common.blocks.DarkAltarBlock"), "goety_altar", false);
        BindingEventHandler.registerBindingValidator("goety_cursed_infuser", GoetyInfuserMachineSupport::bindingProblem);
        bindIds("goety", ARCA_TYPE_ID, flag, List.of("com.Polarice3.Goety.common.blocks.ArcaBlock"),
                List.of("goety:arca"), "goety_arca", false);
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
        registerHandler(new CursedInfuserRecipeHandler());
        registerHandler(GoetyRecipeHandler.ritual());
        registerHandler(GoetyRecipeHandler.brazier());
    }

    @Override
    public void initCommon() {
        GoetySoulTotemCrafting.register();
        MinecraftForge.EVENT_BUS.addListener(GoetySoulRefill::onPlayerLoggedOut);
        MinecraftForge.EVENT_BUS.addListener(GoetySoulRefill::onServerStopped);
        ModPlanningHooks.registerMachineHook(ModIds.GOETY, new ModPlanningHooks.MachinePlanningHook() {
            @Override
            public MachineCandidateView firstReadyMachine(ServerPlayer player, Recipe<?> recipe,
                                                          @Nullable CraftStorageEndpoint endpoint) {
                return GoetyBatchDelegate.firstReadyPlanMachine(player, recipe, endpoint);
            }

            @Override
            public CraftPlanGraph refreshInitialMaterials(CraftPlanGraph graph, boolean isDirectModType,
                                                          ServerPlayer player, Supplier<CraftStorageEndpoint> endpoint) {
                return GoetyInitialMaterials.refresh(graph, isDirectModType, player, endpoint);
            }

            @Override
            public boolean collectExtraAvailability(ServerPlayer player, @Nullable ServerLevel machineLevel,
                                                    BlockPos machinePos, Recipe<?> recipe, List<ItemStack> out) {
                if (!GoetyRecipeHandler.isRitualRecipe(recipe)) return true;
                if (machineLevel == null) return false;
                List<ItemStack> pedestals = GoetyMaterialAvailability.pedestalItems(machineLevel, machinePos, recipe);
                if (pedestals == null) return false;
                out.addAll(pedestals);
                out.addAll(player.getInventory().offhand);
                return true;
            }
        });
        RsiCore.LOGGER.debug("Goety RS module common init done.");
    }

    @Override
    public Supplier<DistExecutor.SafeRunnable> clientInitSupplier() {
        return () -> () -> MinecraftForge.EVENT_BUS.register(GoetyGuiClientEventHandler.class);
    }

    public void onJeiRuntimeAvailable(IJeiRuntime jeiRuntime) {}
    public void onJeiRuntimeUnavailable() {}
    public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration) {}
}
