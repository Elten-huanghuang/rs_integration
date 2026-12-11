package com.huanghuang.rsintegration.mods.aetherworks;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.aetherworks.client.AetherworksClientSetup;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.DistExecutor;

import java.util.List;
import java.util.function.Supplier;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class AetherworksRSModule implements IModIntegration {
    public static final AetherworksRSModule INSTANCE = new AetherworksRSModule();
    private AetherworksRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_AETHERWORKS; }
    @Override public String modId() { return "aetherworks"; }

    @Override
    public void registerModType() {
        String pkg = "com.huanghuang.rsintegration.mods.aetherworks.";
        typeJei(ModIds.ID_AETHERWORKS_ANVIL, s("net.sirplop.aetherworks.recipe.AetheriumAnvilRecipe"),
                s("aetherworks", "aetherium", "anvil"), s(),
                delegateSupplier(pkg + "AetherworksBatchDelegate"),
                pairs("aetherworks:anvil", "aetherworks"), pairs("net.sirplop.aetherworks.", "aetherworks"));
        typeJei(ModIds.ID_AETHERWORKS_METAL_FORMER, s("net.sirplop.aetherworks.recipe.MetalFormerRecipe"),
                s("forge_metal_former"),
                delegateSupplier(pkg + "AetherworksMetalFormerBatchDelegate"),
                pairs("aetherworks:metal_forming", ModIds.ID_AETHERWORKS_METAL_FORMER),
                pairs("net.sirplop.aetherworks.recipe.MetalFormerRecipe", ModIds.ID_AETHERWORKS_METAL_FORMER))
                .rejectPureProjection("金属成型台与锻造炉共享能量和流体，输入与产物共用槽位");
        typeJei(ModIds.ID_AETHERWORKS_TOOL_STATION, s("net.sirplop.aetherworks.recipe.ToolStationRecipe"),
                s("tool_station"), s(),
                delegateSupplier(pkg + "AetherworksToolStationBatchDelegate"),
                pairs("aetherworks:tool_station", "aetherworks"), pairs("net.sirplop.aetherworks.", "aetherworks"));
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_AETHERWORKS;
        bind(ModIds.AETHERWORKS, ModIds.ID_AETHERWORKS_METAL_FORMER, flag,
                "net.sirplop.aetherworks.block.forge.MetalFormerBlock", false);
        bind("aetherworks", ModIds.ID_AETHERWORKS_ANVIL, flag,
                List.of("net.sirplop.aetherworks.block.forge.AetheriumAnvilBlock"), "aetherworks", false);
        bind("aetherworks", ModIds.ID_AETHERWORKS_TOOL_STATION, flag,
                List.of("net.sirplop.aetherworks.block.forge.ForgeToolStation"), "aetherworks", false);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(AetherworksBatchDelegate::getPlanWarnings, ModIds.ID_AETHERWORKS_ANVIL);
        CraftPrerequisiteChecks.SERVER.registerAdvisory(AetherworksToolStationBatchDelegate::getPlanWarnings,
                ModIds.ID_AETHERWORKS_TOOL_STATION);
        CraftPrerequisiteChecks.SERVER.registerAdvisory((player, recipe, dim, pos) ->
                AetherworksMetalFormerBatchDelegate.getPlanWarnings(recipe), ModIds.ID_AETHERWORKS_METAL_FORMER);
        registerHandler(new AetherworksRecipeHandler());
        registerHandler(new AetherworksToolStationRecipeHandler());
        registerHandler(new AetherworksMetalFormerRecipeHandler());
    }

    @Override public void initCommon() { RsiCore.LOGGER.debug("[RSI-Aetherworks] Common init done."); }
    @Override public Supplier<DistExecutor.SafeRunnable> clientInitSupplier() { return () -> () -> AetherworksClientSetup.initClient(); }
}
