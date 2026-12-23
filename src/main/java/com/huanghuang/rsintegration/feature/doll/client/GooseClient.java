package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.feature.doll.DollBlockEntity;
import com.huanghuang.rsintegration.feature.doll.GooseReaction;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.GooseDollBlock;
import com.huanghuang.rsintegration.feature.doll.GooseRegistry;
import com.huanghuang.rsintegration.feature.doll.GooseService;
import com.huanghuang.rsintegration.feature.doll.GooseState;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;

import java.util.Map;
import java.util.WeakHashMap;

/** Client-side view of the server-owned Goose collection and title choice. */
public final class GooseClient {
    private static volatile GooseState local = GooseState.OFF;
    private static final Map<Entity, Long> JUMPS = new WeakHashMap<>();

    private GooseClient() {}

    static void register() {
        GooseService.bindClient(() -> local.active());
        CraftingUiTheme.addThemeSavedListener(GooseClient::onThemeSaved);
        ClientPacketBridge.bind(GooseState.class, GooseClient::accept);
        ClientPacketBridge.bind(GooseRegistry.Jump.class, GooseClient::acceptJump);
        ClientPacketBridge.bind(GooseReaction.class, GooseClient::acceptReaction);
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            local = GooseState.OFF;
            synchronized (JUMPS) { JUMPS.clear(); }
        });
    }

    public static GooseState state() { return local; }
    private static void accept(GooseState state) { local = state; }

    private static void acceptJump(GooseRegistry.Jump jump) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) return;
        Entity entity = minecraft.level.getEntity(jump.entityId());
        if (entity != null) synchronized (JUMPS) { JUMPS.put(entity, minecraft.level.getGameTime()); }
    }

    private static void acceptReaction(GooseReaction reaction) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || !minecraft.level.hasChunkAt(reaction.pos())) return;
        if (minecraft.level.getBlockState(reaction.pos()).getBlock() instanceof GooseDollBlock
                && minecraft.level.getBlockEntity(reaction.pos()) instanceof DollBlockEntity doll) {
            doll.startGooseReaction(reaction.action(), reaction.fedType());
        }
    }

    /** Client animation time in ticks, or -1 when no synced jump is active. */
    public static float jumpElapsed(Entity entity, DollDisplayStyle style, float partialTick) {
        float duration = GooseRig.of(style).duration(GooseRig.Action.JUMP);
        synchronized (JUMPS) {
            Long start = JUMPS.get(entity);
            if (start == null || entity.level() != Minecraft.getInstance().level) return -1F;
            long deltaTicks = Minecraft.getInstance().level.getGameTime() - start;
            if (deltaTicks < 0L || deltaTicks > (long) duration + 1L) {
                JUMPS.remove(entity);
                return -1F;
            }
            float elapsed = deltaTicks + partialTick;
            if (elapsed < 0F || elapsed >= duration) {
                JUMPS.remove(entity);
                return -1F;
            }
            return elapsed;
        }
    }

    public static void select(int choice) {
        GooseState state = local;
        if (state.active() && state.wearing() && GooseState.selectable(choice, state.unlocked())) {
            PacketRegistrar.sendToServer(new GooseRegistry.Select(choice));
        }
    }

    private static void onThemeSaved() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null && local.active()) {
            PacketRegistrar.sendToServer(new GooseRegistry.ThemeSaved());
        }
    }
}
