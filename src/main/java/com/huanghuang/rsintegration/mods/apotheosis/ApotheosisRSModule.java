package com.huanghuang.rsintegration.mods.apotheosis;

import com.huanghuang.rsintegration.network.packet.PacketRegistrar;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.apotheosis.model.ApothSpawnerStatePacket;
import com.huanghuang.rsintegration.mods.apotheosis.network.*;
import com.huanghuang.rsintegration.mods.apotheosis.service.ApothSpawnerInteractionHandler;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.network.NetworkDirection;

import java.util.List;
import java.util.Optional;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

/** Optional Apotheosis integration. Classes from Apotheosis are referenced lazily by name. */
public final class ApotheosisRSModule implements IModIntegration {
    public static final ApotheosisRSModule INSTANCE = new ApotheosisRSModule();
    public static final String FLETCHING_TYPE = "apotheosis_fletching";
    public static final String LIBRARY_TYPE = "apotheosis_library";
    public static final String GEM_CUTTING_TYPE = ApotheosisGemCuttingRecipeHandler.GEM_CUTTING_TYPE;

    private ApotheosisRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_APOTHEOSIS; }
    @Override public String modId() { return "apotheosis"; }

    @Override
    public void registerModType() {
        String fletch = "dev.shadowsoffire.apotheosis.village.fletching.FletchingRecipe";
        typeJei(FLETCHING_TYPE, s(fletch), s("fletching_table", "fletching"),
                delegateSupplier("com.huanghuang.rsintegration.mods.apotheosis.ApotheosisFletchingBatchDelegate"),
                pairs("apotheosis:fletching", FLETCHING_TYPE), pairs(fletch, FLETCHING_TYPE));
        type(LIBRARY_TYPE, s(), s("library", "ender_library"), () -> null);
        typeJei(GEM_CUTTING_TYPE, s(ApotheosisGemCuttingRecipe.class.getName()), s("gem_cutting_table", "gem_cutting"),
                delegateSupplier("com.huanghuang.rsintegration.mods.apotheosis.ApotheosisGemCuttingBatchDelegate"),
                pairs("apotheosis:gem_cutting", GEM_CUTTING_TYPE),
                pairs("dev.shadowsoffire.apotheosis.adventure.compat.GemCuttingCategory$GemCuttingRecipe", GEM_CUTTING_TYPE));
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_APOTHEOSIS;
        bindIds("apotheosis", "custom_gui", RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS,
                List.of("apotheosis:augmenting_table"), true);
        bindIds("apotheosis", FLETCHING_TYPE, flag,
                List.of("dev.shadowsoffire.apotheosis.village.fletching.ApothFletchingBlock"),
                List.of("minecraft:fletching_table"), FLETCHING_TYPE, true);
        bindIds("apotheosis", GEM_CUTTING_TYPE, flag,
                List.of("dev.shadowsoffire.apotheosis.adventure.socket.gem.cutting.GemCuttingBlock"),
                List.of("apotheosis:gem_cutting_table"), GEM_CUTTING_TYPE, true);
        bindIds("apotheosis", LIBRARY_TYPE, flag,
                List.of("dev.shadowsoffire.apotheosis.ench.library.EnchLibraryBlock"),
                List.of("apotheosis:library", "apotheosis:ender_library"), LIBRARY_TYPE, true);
        bind("apotheosis", "custom_gui", RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS,
                List.of("dev.shadowsoffire.apotheosis.adventure.affix.reforging.ReforgingTableBlock"), "apotheosis", true);
    }

    @Override
    public void registerRecipeHandler() {
        registerHandler(new ApotheosisFletchingRecipeHandler());
        registerHandler(new ApotheosisGemCuttingRecipeHandler());
    }

    @Override
    public void registerNetworkPackets() {
        var ch = NetworkHandler.CHANNEL;
        var toServer = Optional.of(NetworkDirection.PLAY_TO_SERVER);
        var toClient = Optional.of(NetworkDirection.PLAY_TO_CLIENT);
        ch.registerMessage(NetworkPacketIds.APOTHEOSIS_LIBRARY_LEVEL, ApotheosisLibraryLevelPacket.class,
                ApotheosisLibraryLevelPacket::encode, ApotheosisLibraryLevelPacket::decode,
                ApotheosisLibraryLevelPacket::handle, toServer);
        ch.registerMessage(NetworkPacketIds.APOTHEOSIS_LIBRARY_SCAN_REQUEST, ApotheosisLibraryScanRequestPacket.class,
                ApotheosisLibraryScanRequestPacket::encode, ApotheosisLibraryScanRequestPacket::decode,
                ApotheosisLibraryScanRequestPacket::handle, toServer);
        ch.registerMessage(NetworkPacketIds.APOTHEOSIS_LIBRARY_SCAN_RESPONSE, ApotheosisLibraryScanResponsePacket.class,
                ApotheosisLibraryScanResponsePacket::encode, ApotheosisLibraryScanResponsePacket::decode,
                PacketRegistrar::handleS2C, toClient);
        ch.registerMessage(NetworkPacketIds.APOTHEOSIS_LIBRARY_IMPORT_REQUEST, ApotheosisLibraryImportRequestPacket.class,
                ApotheosisLibraryImportRequestPacket::encode, ApotheosisLibraryImportRequestPacket::decode,
                ApotheosisLibraryImportRequestPacket::handle, toServer);
        ch.registerMessage(NetworkPacketIds.APOTHEOSIS_LIBRARY_IMPORT_RESULT, ApotheosisLibraryImportResultPacket.class,
                ApotheosisLibraryImportResultPacket::encode, ApotheosisLibraryImportResultPacket::decode,
                PacketRegistrar::handleS2C, toClient);
        ch.registerMessage(NetworkPacketIds.APOTHEOSIS_SPAWNER_STATE, ApothSpawnerStatePacket.class,
                ApothSpawnerStatePacket::encode, ApothSpawnerStatePacket::decode, PacketRegistrar::handleS2C, toClient);
        ch.registerMessage(NetworkPacketIds.APOTHEOSIS_SPAWNER_EXECUTE, ApothSpawnerExecutePacket.class,
                ApothSpawnerExecutePacket::encode, ApothSpawnerExecutePacket::decode, ApothSpawnerExecutePacket::handle, toServer);
        ch.registerMessage(NetworkPacketIds.APOTHEOSIS_SPAWNER_REFRESH, ApothSpawnerRefreshPacket.class,
                ApothSpawnerRefreshPacket::encode, ApothSpawnerRefreshPacket::decode, ApothSpawnerRefreshPacket::handle, toServer);
    }

    @Override
    public void initCommon() {
        VirtualRecipeCatalogs.server().register("gem cutting", 20, capture ->
                VirtualRecipeCatalogs.entries(() -> ApotheosisGemCuttingCatalog.allRecipes().iterator(), recipe -> {
                    if (!capture.seen().add(recipe.getId())) return;
                    ItemStack output = recipe.getResultItem(capture.level().registryAccess());
                    capture.addDeterministicEntry(new RecipeCatalogEntry(recipe, ModType.byId("apotheosis_gem_cutting"),
                            ResourceLocation.fromNamespaceAndPath("apotheosis", "gem_cutting"), true), output);
                }));
        MinecraftForge.EVENT_BUS.register(ApothSpawnerInteractionHandler.class);
    }
}
