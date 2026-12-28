package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.feature.doll.DollBlockEntity;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.GooseBook;
import com.huanghuang.rsintegration.feature.doll.GooseDollBlock;
import com.huanghuang.rsintegration.feature.doll.GooseReaction;
import com.huanghuang.rsintegration.feature.doll.GooseRegistry;
import com.huanghuang.rsintegration.feature.doll.GooseService;
import com.huanghuang.rsintegration.feature.doll.GooseState;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** Client-side view of the server-owned Goose collection and title choice. */
public final class GooseClient {
    private static volatile GooseState local = GooseState.OFF;
    private static final Map<ResourceLocation, Long> COUNTS = new HashMap<>();
    private static final Map<ResourceLocation, Long> BOOK = Collections.unmodifiableMap(COUNTS);
    private static final Map<Entity, Motion> MOTIONS = new WeakHashMap<>();
    @Nullable
    private static Runnable bookListener;

    record Motion(GooseRig.Action action, long start, @Nullable ResourceLocation fedType) {
        float elapsed(Entity entity, float partialTick) {
            return entity.level().getGameTime() - start + partialTick;
        }
    }

    private GooseClient() {}

    static void register() {
        GooseService.bindClient(() -> local.active());
        CraftingUiTheme.addThemeSavedListener(GooseClient::onThemeSaved);
        ClientPacketBridge.bind(GooseState.class, GooseClient::accept);
        ClientPacketBridge.bind(GooseBook.class, GooseClient::acceptBook);
        ClientPacketBridge.bind(GooseRegistry.Jump.class, GooseClient::acceptJump);
        ClientPacketBridge.bind(GooseReaction.class, GooseClient::acceptReaction);
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            accept(GooseState.OFF);
            bookListener = null;
        });
    }

    public static GooseState state() { return local; }
    static void accept(GooseState state) {
        local = state;
        if (!state.active()) {
            COUNTS.clear();
            MOTIONS.clear();
        }
    }

    static Map<ResourceLocation, Long> book() { return BOOK; }

    static void setBookListener(@Nullable Runnable listener) { bookListener = listener; }

    static void clearBookListener(Runnable listener) {
        if (bookListener == listener) bookListener = null;
    }

    static void acceptBook(GooseBook book) {
        if (!local.active()) return;
        if (!book.incremental()) COUNTS.clear();
        COUNTS.putAll(book.counts());
        if (bookListener != null) bookListener.run();
    }

    private static void acceptJump(GooseRegistry.Jump jump) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) return;
        Entity entity = minecraft.level.getEntity(jump.entityId());
        if (entity != null) MOTIONS.put(entity, new Motion(GooseRig.Action.JUMP, minecraft.level.getGameTime(), null));
    }

    private static void acceptReaction(GooseReaction reaction) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) return;
        if (reaction.action() == GooseReaction.WORN_FEED) {
            Entity wearer = minecraft.level.getEntity(reaction.wearerId());
            if (wearer != null) {
                MOTIONS.put(wearer, new Motion(GooseRig.Action.FEED, minecraft.level.getGameTime(), reaction.fedType()));
            }
            return;
        }
        if (!minecraft.level.hasChunkAt(reaction.pos())) return;
        if (minecraft.level.getBlockState(reaction.pos()).getBlock() instanceof GooseDollBlock
                && minecraft.level.getBlockEntity(reaction.pos()) instanceof DollBlockEntity doll) {
            doll.startGooseReaction(reaction.action(), reaction.fedType());
        }
    }

    @Nullable
    static Motion motion(Entity entity, DollDisplayStyle style, float partialTick) {
        Motion motion = MOTIONS.get(entity);
        if (motion == null || entity.level() != Minecraft.getInstance().level) return null;
        float elapsed = motion.elapsed(entity, partialTick);
        if (elapsed < 0F || elapsed >= GooseRig.of(style).duration(motion.action())) {
            MOTIONS.remove(entity);
            return null;
        }
        return motion;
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
