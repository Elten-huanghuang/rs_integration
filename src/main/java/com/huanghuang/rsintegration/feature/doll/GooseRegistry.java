package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.server.ServerLifecycleHooks;

import javax.annotation.Nullable;

/** Server validation, config hot-reload, and owner-only state synchronization for Goose titles. */
public final class GooseRegistry {
    private GooseRegistry() {}
    public record Select(int choice) {}
    public record Jump(int entityId) {}
    public record ThemeSaved() {}
    public record Reaction(BlockPos pos, int action, @Nullable ResourceLocation fedType) {
        static void encode(Reaction reaction, FriendlyByteBuf buffer) {
            buffer.writeBlockPos(reaction.pos);
            buffer.writeByte(reaction.action);
            if (reaction.action != DollBlockEntity.GOOSE_PET) buffer.writeResourceLocation(reaction.fedType);
        }

        static Reaction decode(FriendlyByteBuf buffer) {
            BlockPos pos = buffer.readBlockPos();
            int action = buffer.readUnsignedByte();
            return new Reaction(pos, action, action == DollBlockEntity.GOOSE_PET ? null : buffer.readResourceLocation());
        }
    }

    static void react(ServerLevel level, Reaction reaction) {
        NetworkHandler.CHANNEL.send(PacketDistributor.TRACKING_CHUNK.with(() -> level.getChunkAt(reaction.pos())), reaction);
    }

    @SubscribeEvent
    public static void jump(LivingEvent.LivingJumpEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && GooseService.isWearingCached(player)) {
            NetworkHandler.CHANNEL.send(PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> player),
                    new Jump(player.getId()));
        }
    }

    public static void register(IEventBus modBus) {
        PacketRegistrar.registerS2C(NetworkPacketIds.GOOSE_STATE, GooseState.class,
                GooseState::encode, GooseState::decode);
        PacketRegistrar.registerS2C(NetworkPacketIds.GOOSE_JUMP, Jump.class,
                (p, b) -> b.writeVarInt(p.entityId()), b -> new Jump(b.readVarInt()));
        PacketRegistrar.registerS2C(NetworkPacketIds.GOOSE_REACTION, Reaction.class,
                Reaction::encode, Reaction::decode);
        PacketRegistrar.registerC2S(NetworkPacketIds.GOOSE_SELECT, Select.class,
                (p, b) -> b.writeByte(p.choice()), b -> new Select(b.readByte()),
                (player, p) -> GooseService.select(player, p.choice()));
        PacketRegistrar.registerC2S(NetworkPacketIds.GOOSE_THEME_SAVED, ThemeSaved.class,
                (p, b) -> {}, b -> new ThemeSaved(),
                (player, p) -> GooseService.recordThemeSaved(player));
        MinecraftForge.EVENT_BUS.register(GooseRegistry.class);
        modBus.addListener(GooseRegistry::onConfigReload);
        GooseBook.register();
    }

    private static void onConfigReload(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() != RSIntegrationConfig.SERVER_SPEC) return;
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            server.execute(() -> {
                if (server.isRunning()) GooseService.reload(server);
            });
        }
    }

    @SubscribeEvent public static void login(PlayerEvent.PlayerLoggedInEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) GooseService.sync(p, true);
    }

    @SubscribeEvent public static void respawn(PlayerEvent.PlayerRespawnEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p)) return;
        GooseService.sync(p, true);
        // Clear any stale Goose title prefix on the Tab list if the doll was lost on death.
        if (p.getTabListDisplayName() == null && p.server != null) {
            p.server.getPlayerList().broadcastAll(new ClientboundPlayerInfoUpdatePacket(
                    ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME, p));
        }
    }

    @SubscribeEvent public static void dimension(PlayerEvent.PlayerChangedDimensionEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) GooseService.sync(p, true);
    }

    @SubscribeEvent public static void datapack(OnDatapackSyncEvent e) {
        if (e.getPlayer() != null) GooseService.sync(e.getPlayer(), true);
    }
}
