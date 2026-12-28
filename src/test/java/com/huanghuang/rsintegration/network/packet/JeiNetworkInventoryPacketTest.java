package com.huanghuang.rsintegration.network.packet;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.sync.JeiNetworkInventoryPacket;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.network.sync.JeiNetworkInventorySyncManager;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import net.minecraft.server.players.PlayerList;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.concurrent.atomic.AtomicReference;
import org.mockito.ArgumentCaptor;
import java.util.ArrayList;
import java.util.Optional;
import static org.mockito.Mockito.*;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JeiNetworkInventoryPacketTest extends BootstrapTest {
    @ParameterizedTest
    @ValueSource(longs = {0, 7})
    void initialSnapshotDoesNotOverwriteChangesRaisedWhileReading(long amountAfterRead) {
        var player = RsiTestKit.mockEnv().player();
        var backend = new StorageBackendId("beyonddimensions");
        var source = mock(CraftStorageEndpoint.class);
        var session = mock(StorageSession.class);
        var handle = mock(StorageItemSubscription.class);
        when(source.session()).thenReturn(session);
        when(session.reference()).thenReturn(new StorageReference(backend, "7"));
        when(session.hasPermission(player, StoragePermission.VIEW)).thenReturn(true);
        AtomicReference<StorageItemChangeListener> registered = new AtomicReference<>();
        when(session.subscribeItemChanges(any())).thenAnswer(inv -> {
            registered.set(inv.getArgument(0));
            return Optional.of(handle);
        });
        var iron = new ItemStack(Items.IRON_INGOT);
        var old = new StoredItem(StorageItemKey.fromItemStack(backend, iron), 10);
        when(session.snapshotItems(player)).thenAnswer(inv -> {
            registered.get().onChanged(iron, amountAfterRead);
            return StorageSnapshotResult.success(new StorageSnapshot(backend, List.of(old)));
        });
        List<JeiNetworkInventoryPacket> sent = new ArrayList<>();
        try (var selected = mockStatic(StorageRestockSupport.class); var packets = mockStatic(PacketRegistrar.class)) {
            selected.when(() -> StorageRestockSupport.resolve(player)).thenReturn(Optional.of(source));
            packets.when(() -> PacketRegistrar.sendToPlayer(eq(player), any(JeiNetworkInventoryPacket.class)))
                    .thenAnswer(inv -> sent.add(inv.getArgument(1)));
            JeiNetworkInventorySyncManager.requestResync(player, 0, 0);
            assertEquals(1, sent.size());
            assertTrue(sent.get(0).full());
            assertEquals(amountAfterRead == 0 ? List.of() : List.of(amountAfterRead),
                    sent.get(0).entries().stream().map(JeiNetworkInventoryPacket.Entry::amount).toList());
            verify(session, times(1)).snapshotItems(player);
        } finally {
            JeiNetworkInventorySyncManager.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
        }
    }

    @Test
    void physicalReplacementDuringSnapshotDiscardsOldDeltasAndRetriesOnNextTick() {
        var player = RsiTestKit.mockEnv().player();
        var backend = new StorageBackendId("beyonddimensions");
        var source = mock(CraftStorageEndpoint.class);
        var session = mock(StorageSession.class);
        var old = mock(StorageItemSubscription.GuardedView.class);
        var current = mock(StorageItemSubscription.GuardedView.class);
        when(old.isValid()).thenReturn(true);
        when(current.isValid()).thenReturn(true);
        when(source.session()).thenReturn(session);
        when(session.reference()).thenReturn(new StorageReference(backend, "7"));
        when(session.hasPermission(player, StoragePermission.VIEW)).thenReturn(true);
        var listener = new AtomicReference<StorageItemChangeListener>();
        when(session.subscribeItemChanges(any())).thenAnswer(inv -> {
            listener.set(inv.getArgument(0));
            return Optional.of(old);
        }).thenReturn(Optional.of(current));

        var iron = new ItemStack(Items.IRON_INGOT);
        var item = new StoredItem(StorageItemKey.fromItemStack(backend, iron), 4);
        var snapshot = StorageSnapshotResult.success(new StorageSnapshot(backend, List.of(item)));
        when(session.snapshotItems(player)).thenAnswer(inv -> {
            // 同一网络号切到新存储，旧存储发出最后一次变化，但没有整体失效回调。
            when(old.isValid()).thenReturn(false);
            listener.get().onChanged(iron, 999);
            return snapshot;
        }).thenReturn(snapshot);

        List<JeiNetworkInventoryPacket> sent = new ArrayList<>();
        boolean configLoaded = RSIntegrationConfig.COMMON_SPEC.isLoaded();
        if (!configLoaded) RSIntegrationConfig.COMMON_SPEC.setConfig(CommentedConfig.inMemory());
        try (var selected = mockStatic(StorageRestockSupport.class); var packets = mockStatic(PacketRegistrar.class)) {
            selected.when(() -> StorageRestockSupport.resolve(player)).thenReturn(Optional.of(source));
            packets.when(() -> PacketRegistrar.sendToPlayer(eq(player), any(JeiNetworkInventoryPacket.class)))
                    .thenAnswer(inv -> sent.add(inv.getArgument(1)));
            JeiNetworkInventorySyncManager.requestResync(player, 0, 0);
            assertTrue(sent.isEmpty(), "读取期间换源时不能发布混合库存");

            JeiNetworkInventorySyncManager.onPlayerTick(new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player));
            verify(old).close();
            assertEquals(1, sent.size());
            assertTrue(sent.get(0).full());
            assertEquals(List.of(4L), sent.get(0).entries().stream()
                    .map(JeiNetworkInventoryPacket.Entry::amount).toList());
        } finally {
            if (!configLoaded) RSIntegrationConfig.COMMON_SPEC.setConfig(null);
            JeiNetworkInventorySyncManager.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
        }
    }

    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void cachedInventoryMustNotSurviveRevocationOrPhysicalReplacement(boolean requestFull, boolean replace) {
        var env = RsiTestKit.mockEnv();
        var player = env.player();
        var backend = new StorageBackendId("beyonddimensions");
        var reference = new StorageReference(backend, "1");
        var first = mock(StorageSession.class);
        var source = mock(CraftStorageEndpoint.class);
        var handle = mock(StorageItemSubscription.class);
        when(source.session()).thenReturn(first);
        when(first.reference()).thenReturn(reference);
        when(first.hasPermission(player, StoragePermission.VIEW)).thenReturn(true);
        when(first.subscribeItemChanges(any())).thenReturn(Optional.of(handle));
        when(handle.isValid()).thenReturn(true);
        when(first.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(new StorageSnapshot(backend, List.of())));
        var players = mock(PlayerList.class);
        when(env.server().getPlayerList()).thenReturn(players);
        when(players.getPlayer(env.playerId())).thenReturn(player);
        var end = new TickEvent.ServerTickEvent(TickEvent.Phase.END, () -> true, env.server());
        List<JeiNetworkInventoryPacket> sent = new ArrayList<>();

        try (var selected = mockStatic(StorageRestockSupport.class); var packets = mockStatic(PacketRegistrar.class)) {
            selected.when(() -> StorageRestockSupport.resolve(player)).thenReturn(Optional.of(source));
            packets.when(() -> PacketRegistrar.sendToPlayer(eq(player), any(JeiNetworkInventoryPacket.class)))
                    .thenAnswer(call -> sent.add(call.getArgument(1)));
            when(env.server().getTickCount()).thenReturn(100);
            JeiNetworkInventorySyncManager.requestResync(player, 0, 0);
            assertEquals(1, sent.size());
            long epoch = sent.get(0).epoch();
            sent.clear();

            var capture = ArgumentCaptor.forClass(StorageItemChangeListener.class);
            verify(first).subscribeItemChanges(capture.capture());
            capture.getValue().onChanged(new ItemStack(Items.DIAMOND), 999);

            if (replace) {
                // 网络号相同，但存储实例已经替换，旧订阅的 pending 不是新实例的库存。
                when(handle.isValid()).thenReturn(false);
                var second = mock(StorageSession.class);
                when(source.session()).thenReturn(second);
                when(second.reference()).thenReturn(reference);
                when(second.hasPermission(player, StoragePermission.VIEW)).thenReturn(true);
                var item = new StoredItem(StorageItemKey.fromItemStack(backend, new ItemStack(Items.BREAD)), 4);
                when(second.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(new StorageSnapshot(backend, List.of(item))));
            } else {
                when(first.hasPermission(player, StoragePermission.VIEW)).thenReturn(false);
            }

            when(env.server().getTickCount()).thenReturn(121);
            if (requestFull) JeiNetworkInventorySyncManager.requestResync(player, epoch, 1);
            else JeiNetworkInventorySyncManager.onServerTick(end);

            assertEquals(1, sent.size());
            var out = sent.get(0);
            assertTrue(out.full());
            assertTrue(out.epoch() > epoch);
            assertEquals(replace ? reference : null, out.reference());
            if (replace) {
                assertEquals(1, out.entries().size());
                assertTrue(out.entries().get(0).stack().is(Items.BREAD));
                assertEquals(4, out.entries().get(0).amount());
            } else assertTrue(out.entries().isEmpty());
            verify(handle).close();
            selected.clearInvocations();
            capture.getValue().onChanged(new ItemStack(Items.DIAMOND), 1000);
            JeiNetworkInventorySyncManager.onServerTick(end);
            assertEquals(1, sent.size());
            selected.verifyNoInteractions(); // 无有效待发变化时不访问网络。
        } finally {
            JeiNetworkInventorySyncManager.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
        }
    }

    @Test
    void roundTripKeepsVariantAndAmountWithoutChangingSource() {
        ItemStack source = new ItemStack(Items.DIAMOND, 7);
        CompoundTag tag = new CompoundTag();
        tag.putString("variant", "special");
        source.setTag(tag);
        JeiNetworkInventoryPacket packet = new JeiNetworkInventoryPacket(true, 2L, 3L,
                0, 1, null, List.of(new JeiNetworkInventoryPacket.Entry(source, 19L)));
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        packet.encode(buffer);
        JeiNetworkInventoryPacket decoded = JeiNetworkInventoryPacket.decode(buffer);

        assertEquals(7, source.getCount());
        assertEquals(1, packet.entries().get(0).stack().getCount());
        assertEquals(1, decoded.entries().get(0).stack().getCount());
        assertEquals(19L, decoded.entries().get(0).amount());
        assertEquals(JeiNetworkInventoryPacket.key(source),
                JeiNetworkInventoryPacket.key(decoded.entries().get(0).stack()));
        assertTrue(decoded.full());
        assertEquals(0, buffer.readableBytes());
    }
}
