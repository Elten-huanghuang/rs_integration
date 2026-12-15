package com.huanghuang.rsintegration.client.recipe;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalogSyncPacket;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RecipesUpdatedEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** 接收服务端生成的流体容器目录，客户端不再重复探测。 */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID, value = Dist.CLIENT)
public final class FluidContainerClientCatalog {
    @Nullable private static PendingSnapshot pending;

    private FluidContainerClientCatalog() {}

    @Nullable
    public static List<FluidContainerRecipe> requestRecipes(@Nullable ClientLevel level) {
        var server = Minecraft.getInstance() == null ? null : Minecraft.getInstance().getSingleplayerServer();
        return level != null && server != null ? FluidContainerCatalog.integratedRecipes(server)
                : FluidContainerCatalog.publishedRecipes(level);
    }

    @Nullable
    public static FluidContainerRecipe resolve(ClientLevel level, ResourceLocation id) {
        var server = Minecraft.getInstance() == null ? null : Minecraft.getInstance().getSingleplayerServer();
        return server != null ? FluidContainerCatalog.integratedRecipe(server, id)
                : FluidContainerCatalog.resolve(level, id);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onRecipesUpdated(RecipesUpdatedEvent event) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || level.getRecipeManager() != event.getRecipeManager()) return;
        FluidContainerCatalog.invalidateClientRecipes(level);
        pending = null;
    }

    public static void clear() {
        FluidContainerCatalog.clearClientRecipes();
        pending = null;
    }

    public static void acceptSnapshot(FluidContainerCatalogSyncPacket packet) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        if (pending == null || !pending.transferId.equals(packet.transferId())
                || pending.level != level || pending.chunks.size() != packet.chunkCount()) {
            pending = new PendingSnapshot(level, packet.transferId(), packet.chunkCount());
        }
        if (packet.chunkIndex() < 0 || packet.chunkIndex() >= pending.chunks.size()) {
            RsiCore.LOGGER.warn("[RSI] 收到无效的流体容器目录分块 {}", packet.chunkIndex());
            pending = null;
            return;
        }
        pending.add(packet.chunkIndex(), packet.recipes());
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || pending == null) return;
        if (pending.level != Minecraft.getInstance().level) {
            pending = null;
            return;
        }
        try {
            if (pending.advance()) pending = null;
        } catch (IllegalArgumentException invalid) {
            pending = null;
            RsiCore.LOGGER.warn("[RSI] 丢弃无效的流体容器目录", invalid);
        }
    }

    static final class PendingSnapshot {
        private final ClientLevel level;
        private final UUID transferId;
        private final List<List<FluidContainerRecipe>> chunks;
        private final FluidContainerCatalog.SyncedIndex index = new FluidContainerCatalog.SyncedIndex();
        private int cursor;

        PendingSnapshot(ClientLevel level, UUID transferId, int chunkCount) {
            this.level = level;
            this.transferId = transferId;
            this.chunks = new ArrayList<>(Collections.nCopies(chunkCount, null));
        }

        void add(int index, List<FluidContainerRecipe> recipes) {
            if (index < cursor || chunks.get(index) != null) return;
            chunks.set(index, List.copyOf(recipes));
        }

        boolean advance() {
            // 每刻最多 8 包（512 条），按包检查 0.5 ms 软预算，缺包时保留游标。
            long start = System.nanoTime();
            for (int n = 0; n < 8 && cursor < chunks.size(); n++) {
                var chunk = chunks.get(cursor);
                if (chunk == null) return false;
                index.add(chunk);
                chunks.set(cursor++, null);
                if (System.nanoTime() - start >= 500_000L) break;
            }
            if (cursor < chunks.size()) return false;
            index.publish(level);
            return true;
        }
    }
}
