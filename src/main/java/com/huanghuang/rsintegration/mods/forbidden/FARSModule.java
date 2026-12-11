package com.huanghuang.rsintegration.mods.forbidden;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.network.NetworkDirection;

import java.util.List;
import java.util.Optional;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class FARSModule implements IModIntegration {
    public static final FARSModule INSTANCE = new FARSModule();
    private static boolean faRegistered;

    private FARSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_FORBIDDEN_ARCANUS; }
    @Override public String modId() { return "forbidden_arcanus"; }

    @Override
    public void registerModType() {
        typeJei("forbidden_arcanus", s("com.stal111.forbidden_arcanus."), s("forbidden_arcanus"), s(),
                delegateSupplier("com.huanghuang.rsintegration.mods.forbidden.FaBatchDelegate"),
                pairs("forbidden_arcanus:hephaestus_smithing", "hephaestus_forge",
                        "forbidden_arcanus:hephaestus_forge_upgrading", "hephaestus_forge",
                        "forbidden_arcanus:hephaestus_forge", "hephaestus_forge"),
                pairs("com.stal111.forbidden_arcanus.", "hephaestus_forge"));
        typeJei(ModIds.ID_FA_CLIBANO, s("com.stal111.forbidden_arcanus.common.recipe.ClibanoRecipe"), s("clibano"),
                delegateSupplier("com.huanghuang.rsintegration.mods.forbidden.ClibanoBatchDelegate"),
                pairs("forbidden_arcanus:clibano_combustion", ModIds.ID_FA_CLIBANO),
                pairs("com.stal111.forbidden_arcanus.common.recipe.ClibanoRecipe", ModIds.ID_FA_CLIBANO));
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_FORBIDDEN_ARCANUS;
        String bp = "com.stal111.forbidden_arcanus.common.block.";
        bind("forbidden_arcanus", "forbidden_arcanus", flag, bp + "HephaestusForgeBlock", true);
        bind("forbidden_arcanus", ModIds.ID_FA_CLIBANO, flag,
                List.of(bp + "ClibanoCenterBlock", bp + "ClibanoCornerBlock", bp + "ClibanoHorizontalSideBlock",
                        bp + "ClibanoVerticalSideBlock", bp + "ClibanoMainPartBlock"),
                ModIds.ID_FA_CLIBANO, true);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(FaBatchDelegate::getPlanWarnings, ModIds.FORBIDDEN_ARCANUS);
        CraftPrerequisiteChecks.SERVER.registerAdvisory(ClibanoBatchDelegate::getPlanWarnings, ModIds.ID_FA_CLIBANO);
        registerHandler(new FaRecipeHandler());
        FaRecipeHandler.registerTargets();
        registerHandler(new ClibanoRecipeHandler());
    }

    @Override
    public void registerNetworkPackets() {
        if (faRegistered) return;
        faRegistered = true;
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.FA_CRAFT, FaCraftPacket.class,
                FaCraftPacket::encode, FaCraftPacket::decode, FaCraftPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }

    @Override
    public void initCommon() {
        VirtualRecipeCatalogs.server().register("forbidden rituals", 0, FaVirtualRecipeSource::open);
        VirtualRecipeCatalogs.server().registerLookup("forbidden smithing aliases", (level, id) ->
                ModIds.FORBIDDEN_ARCANUS.equals(id.getNamespace()) ? level.getRecipeManager().byKey(
                        ResourceLocation.fromNamespaceAndPath(id.getNamespace(), "smithing/" + id.getPath()))
                        .orElse(null) : null);
        RsiCore.LOGGER.debug("Forbidden & Arcanus RS module common init done.");
    }
}
