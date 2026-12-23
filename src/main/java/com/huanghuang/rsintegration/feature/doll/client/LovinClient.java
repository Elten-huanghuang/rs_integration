package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.LovinGate;
import com.huanghuang.rsintegration.feature.doll.LovinJump;
import com.huanghuang.rsintegration.feature.doll.LovinRegistry;
import com.huanghuang.rsintegration.feature.doll.LovinState;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.MovementInputUpdateEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class LovinClient {
    private static final Map<Integer, UUID> WINGS = new HashMap<>();
    private static volatile LovinState local = LovinState.OFF;
    private static boolean jumpHeld, jumpRequested;

    private LovinClient() {}

    static void register() {
        LovinGate.bindClient(LovinClient::active);
        ClientPacketBridge.bind(LovinState.class, LovinClient::accept);
        ClientPacketBridge.bind(LovinJump.Granted.class, p -> {
            Player player = Minecraft.getInstance().player;
            if (player != null && local.wearing() && LovinJump.canJump(player)) LovinJump.apply(player, p.speed());
        });
        MinecraftForge.EVENT_BUS.addListener(LovinClient::input);
        MinecraftForge.EVENT_BUS.addListener(LovinClient::afterMovement);
        ClientPacketBridge.bind(LovinState.Wing.class, p -> {
            if (p.visible()) WINGS.put(p.entityId(), p.owner());
            else WINGS.remove(p.entityId(), p.owner());
        });
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            local = LovinState.OFF;
            jumpHeld = jumpRequested = false;
            WINGS.clear();
        });
        MinecraftForge.EVENT_BUS.addListener((EntityLeaveLevelEvent event) -> {
            if (event.getLevel().isClientSide && event.getEntity() instanceof Player player) {
                if (player instanceof LocalPlayer) jumpHeld = jumpRequested = false;
                WINGS.remove(player.getId(), player.getUUID());
            }
        });
    }

    public static LovinState state() { return local; }
    public static boolean active() { return local.active(); }

    static void input(MovementInputUpdateEvent event) {
        Minecraft client = Minecraft.getInstance();
        if (event.getEntity() != client.player) return;
        boolean down = event.getInput().jumping;
        jumpRequested = down && !jumpHeld && client.screen == null && local.wearing()
                && local.airJumps() > 0 && LovinJump.canJump(event.getEntity());
        jumpHeld = down;
    }

    // 等原版处理完双击飞行和鞘翅起飞，避免同一次按键同时触发两种能力。
    static void afterMovement(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof LocalPlayer) || !jumpRequested) return;
        jumpRequested = false;
        if (LovinJump.canJump(event.player)) PacketRegistrar.sendToServer(new LovinRegistry.AirJump());
    }

    static void accept(LovinState update) {
        local = update;
        if (!update.active()) WINGS.clear();
    }

    public static boolean showWing(int entityId) {
        var level = Minecraft.getInstance().level;
        UUID known = WINGS.get(entityId);
        return active() && known != null && level != null && level.getEntity(entityId) instanceof Player player
                && known.equals(player.getUUID());
    }

    public static void select(int index) {
        if (active() && local.wearing() && LovinState.selectable(index, local.unlocked())) {
            PacketRegistrar.sendToServer(new LovinRegistry.Select(index));
        }
    }

    static void openBook() {
        if (active() && local.wearing() && (local.availableTitles() & (1 << 16)) != 0) {
            PacketRegistrar.sendToServer(new LovinRegistry.OpenBook());
        }
    }
}
