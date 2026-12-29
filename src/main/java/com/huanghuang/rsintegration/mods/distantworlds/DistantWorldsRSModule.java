package com.huanghuang.rsintegration.mods.distantworlds;

import com.huanghuang.rsintegration.network.packet.PacketRegistrar;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.network.NetworkDirection;

import java.util.Optional;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class DistantWorldsRSModule implements IModIntegration {
    public static final DistantWorldsRSModule INSTANCE = new DistantWorldsRSModule();
    private DistantWorldsRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_DISTANT_WORLDS; }
    @Override public String modId() { return "distant_worlds"; }

    @Override
    public void registerModType() {
        String id = LithumAltarRecipeResolver.TYPE_ID;
        String wrapper = LithumAltarRecipeWrapper.class.getName();
        typeJei(id, s(wrapper), s("lithum_core", "lithum_altar"),
                delegateSupplier("com.huanghuang.rsintegration.mods.distantworlds.LithumAltarBatchDelegate"),
                pairs("rs_integration:lithum_altar_firon", id), pairs(wrapper, id));
    }

    @Override
    public void registerBindingTargets() {
        bind(modId(), LithumAltarRecipeResolver.TYPE_ID, RSIntegrationConfig.ENABLE_DISTANT_WORLDS,
                "net.mcreator.distantworlds.block.LithumCoreBlock", true);
    }

    @Override public void registerRecipeHandler() { registerHandler(new LithumAltarRecipeHandler()); }

    @Override
    public void registerNetworkPackets() {
        var channel = NetworkHandler.CHANNEL;
        channel.registerMessage(NetworkPacketIds.LITHUM_ALTAR_STATUS_REQUEST,
                LithumAltarStatusRequestPacket.class, LithumAltarStatusRequestPacket::encode,
                LithumAltarStatusRequestPacket::decode, LithumAltarStatusRequestPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        channel.registerMessage(NetworkPacketIds.LITHUM_ALTAR_STATUS_SYNC,
                LithumAltarStatusPacket.class, LithumAltarStatusPacket::encode,
                LithumAltarStatusPacket::decode, PacketRegistrar::handleS2C,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    @Override
    public void initCommon() {
        VirtualRecipeCatalogs.server().register("lithum altar", 40, capture -> {
            ModType type = ModType.byId(LithumAltarRecipeResolver.TYPE_ID);
            if (type == ModType.GENERIC) return budget -> true;
            return VirtualRecipeCatalogs.entries(() -> LithumAltarRecipeResolver.definitions().iterator(), definition -> {
                ResourceLocation id = ResourceLocation.fromNamespaceAndPath(
                        LithumAltarRecipeResolver.MOD_ID, definition.currentRecipe());
                if (!capture.seen().add(id) || !LithumAltarRecipeResolver.isComplete(definition)) return;
                var entry = new RecipeCatalogEntry(new LithumAltarRecipeWrapper(id, definition), type,
                        ResourceLocation.fromNamespaceAndPath("rs_integration", "lithum_altar_firon"));
                capture.addDeterministicEntry(entry, definition.output());
            });
        });
        MinecraftForge.EVENT_BUS.register(LithumCoreInteractionHandler.class);
        MinecraftForge.EVENT_BUS.addListener(LithumAltarStatusRequestPacket::onPlayerLogout);
    }
}
