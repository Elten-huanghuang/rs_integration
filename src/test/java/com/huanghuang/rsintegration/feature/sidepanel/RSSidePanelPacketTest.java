package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.storage.transfer.TrackedNetworkInsertion;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.security.ISecurityManager;
import com.refinedmods.refinedstorage.apiimpl.util.ItemStackList;
import net.minecraft.core.MappedRegistry;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import org.mockito.MockedStatic;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.level.ServerPlayer;
import static org.mockito.Mockito.*;
import io.netty.buffer.Unpooled;
import com.huanghuang.rsintegration.feature.sidepanel.client.SyncHandler;
import com.huanghuang.rsintegration.feature.sidepanel.client.RSSidePanelClient;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import java.util.ArrayList;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.nbt.CompoundTag;
import net.minecraftforge.network.NetworkEvent;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.UUID;
import java.util.List;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CompletableFuture;
import io.netty.buffer.ByteBufUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RSSidePanelPacketTest extends BootstrapTest {

    private static final long GEN = 271L;

    private static RSSidePanelClickPacket roundTrip(RSSidePanelClickPacket packet) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            packet.encode(buffer);
            var decoded = RSSidePanelClickPacket.decode(buffer);
            assertEquals(0, buffer.readableBytes());
            return decoded;
        } finally {
            buffer.release();
        }
    }

    @Test
    void extractionAndDragCarryTheDisplayedIdentityNotTheNetworkTotal() {
        for (int count : new int[]{128, 255, 256, 1024, Integer.MAX_VALUE}) {
            var stored = new ItemStack(Items.IRON_PICKAXE, count);
            stored.getOrCreateTag().putInt("variant", 17);
            try (var session = new Session(ItemStack.EMPTY); var endpoints = mockStatic(CraftStorageEndpoints.class)) {
                UUID id = session.list.add(stored).getId();
                var click = new RSSidePanelClickPacket(RSSidePanelClickPacket.ACTION_EXTRACT_ONE, false, id, 42, GEN);
                var drag = roundTrip(new RSSidePanelClickPacket(List.of(id), 43, GEN));
                assertEquals(List.of(id), drag.dragRows);
                assertEquals(id, roundTrip(click).panelId);
                assertEquals(GEN, drag.generation);
                var endpoint = mock(CraftStorageEndpoint.class);
                endpoints.when(() -> CraftStorageEndpoints.fromResolvedNetwork(session.network)).thenReturn(endpoint);
                endpoints.when(() -> CraftStorageEndpoints.extractExact(eq(endpoint), eq(session.player),
                        argThat(stack -> stack != null && stack.getCount() == 1
                                && ItemStack.isSameItemSameTags(stack, stored)), eq(1), anyBoolean()))
                        .thenAnswer(inv -> stored.copyWithCount(1));
                session.dispatch(click);
                session.replies.verify(() -> RSSidePanelOperationResultPacket.send(
                        session.player, 42, true, id, 1, RSSidePanelOperationResultPacket.ErrorCode.NONE));
                assertEquals(count, stored.getCount());
            }
        }
        assertEquals(1, RSSidePanelClickPacket.plannedExtraction(
                RSSidePanelClickPacket.ACTION_EXTRACT_STACK, 128, 1));
    }

    @Test
    void longBookAndMaximumDragFitTheActualForgeServerboundFrame() {
        var book = new ItemStack(Items.WRITTEN_BOOK);
        var pages = new ListTag();
        for (int i = 0; i < 96; i++) pages.add(StringTag.valueOf("\"" + "文".repeat(256) + i + "\""));
        var tag = book.getOrCreateTag();
        tag.putString("author", "侧栏测试");
        tag.putString("title", "长篇手册");
        tag.put("pages", pages);
        var channel = ResourceLocation.parse("rs_integration:main");
        var legacy = new FriendlyByteBuf(Unpooled.buffer());
        try {
            legacy.writeResourceLocation(channel);
            legacy.writeItem(book);
            assertTrue(legacy.readableBytes() > 32767);
            assertThrows(IllegalArgumentException.class, () -> new ServerboundCustomPayloadPacket(legacy));
        } finally {
            legacy.release();
        }
        var row = UUID.randomUUID();
        for (var packet : List.of(new RSSidePanelClickPacket(RSSidePanelClickPacket.ACTION_EXTRACT_MAX, true,
                                    row, Long.MAX_VALUE, Long.MAX_VALUE),
                new RSSidePanelClickPacket(Collections.nCopies(RSSidePanelClickPacket.MAX_DRAG_ITEMS, row),
                                    Long.MAX_VALUE, Long.MAX_VALUE),
                new RSSidePanelClickPacket(book, false, Long.MAX_VALUE, Long.MAX_VALUE))) {
            var frame = new FriendlyByteBuf(Unpooled.buffer());
            try {
                frame.writeResourceLocation(channel);
                frame.writeVarInt(NetworkPacketIds.SIDE_PANEL_CLICK);
                packet.encode(frame);
                var decoded = new ServerboundCustomPayloadPacket(frame);
                try {
                    var data = decoded.getData();
                    assertTrue(data.readableBytes() <= (packet.action == RSSidePanelClickPacket.ACTION_DRAG_DISTRIBUTE
                            ? 16406 : 64), "应只携带行引用或固定长度的光标校验，而不是物品内容");
                    assertEquals(NetworkPacketIds.SIDE_PANEL_CLICK, data.readVarInt());
                    assertEquals(Long.MAX_VALUE, RSSidePanelClickPacket.decode(data).generation);
                } finally {
                    decoded.getData().release();
                }
            } finally {
                frame.release();
            }
        }
    }

    @Test
    void cursorFingerprintDoesNotDependOnCompoundKeyInsertionOrder() {
        var present = new ItemStack(Items.IRON_PICKAXE);
        var expected = new ItemStack(Items.IRON_PICKAXE);
        // 键即使散列到同一桶且插入顺序相反，也应是同一个公开变体。
        present.getOrCreateTag().putInt("Aa", 1);
        present.getOrCreateTag().putInt("BB", 2);
        expected.getOrCreateTag().putInt("BB", 2);
        expected.getOrCreateTag().putInt("Aa", 1);
        try (var s = new Session(present); var inserts = mockStatic(TrackedNetworkInsertion.class)) {
            inserts.when(() -> TrackedNetworkInsertion.insert(eq(s.network), eq(s.player), any()))
                    .thenReturn(ItemStack.EMPTY);
            s.dispatch(new RSSidePanelClickPacket(expected, true, 73, GEN));
            assertEquals(0, present.getCount());
            s.replies.verify(() -> RSSidePanelOperationResultPacket.send(s.player, 73, true, null, 1,
                    RSSidePanelOperationResultPacket.ErrorCode.NONE));
        }
    }

    /** 真实包编解码与服务端 handler；仅替换外部网络、传输端点与发往玩家的消息通道。 */
    private static final class Session implements AutoCloseable {
        final ServerPlayer player = mock(ServerPlayer.class);
        final UUID playerId = UUID.randomUUID();
        final INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
        final ItemStackList list = new ItemStackList();
        final MockedStatic<RSSidePanelFeatureFlag> flag = mockStatic(RSSidePanelFeatureFlag.class);
        final MockedStatic<RSIntegrationNetwork> networks = mockStatic(RSIntegrationNetwork.class);
        final MockedStatic<RSSidePanelNetworkHandler> views = mockStatic(RSSidePanelNetworkHandler.class);
        final MockedStatic<RSSidePanelOperationResultPacket> replies = mockStatic(RSSidePanelOperationResultPacket.class);

        Session(ItemStack cursor) {
            player.connection = mock(ServerGamePacketListenerImpl.class);
            player.containerMenu = mock(AbstractContainerMenu.class);
            var level = mock(ServerLevel.class);
            when(player.level()).thenReturn(level);
            when(player.getUUID()).thenReturn(playerId);
            when(player.getGameProfile()).thenReturn(new GameProfile(playerId, "sidebar"));
            when(player.containerMenu.getCarried()).thenReturn(cursor);
            when(network.getItemStorageCache().getList()).thenReturn(list);
            when(network.canRun()).thenReturn(true);
            when(network.getSecurityManager()).thenReturn(null);
            when(network.getItemStorageTracker()).thenReturn(null);
            when(network.getNetworkItemManager()).thenReturn(null);
            flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
            networks.when(() -> RSIntegrationNetwork.resolveSidePanelAccess(player)).thenReturn(network);
            views.when(() -> RSSidePanelNetworkHandler.matchesSubscription(playerId, network, GEN)).thenReturn(true);
        }

        void dispatch(RSSidePanelClickPacket packet) {
            var context = mock(NetworkEvent.Context.class);
            when(context.getSender()).thenReturn(player);
            when(context.enqueueWork(any(Runnable.class))).thenAnswer(inv -> {
                inv.<Runnable>getArgument(0).run();
                return CompletableFuture.completedFuture(null);
            });
            RSSidePanelClickPacket.handle(roundTrip(packet), () -> context);
            verify(context).setPacketHandled(true);
        }

        @Override public void close() {
            replies.close();
            views.close();
            networks.close();
            flag.close();
        }
    }

    @Test
    void creativeClickDeliversToMainInventoryAndNeverMutatesTheCursor() {
        var stock = new ItemStack(Items.STONE, 64);
        var cursor = new ItemStack(Items.DIAMOND, 8);
        try (var s = new Session(cursor); var endpoints = mockStatic(CraftStorageEndpoints.class)) {
            var inventory = new Inventory(s.player);
            when(s.player.getInventory()).thenReturn(inventory);
            when(s.player.isCreative()).thenReturn(true);
            UUID id = s.list.add(stock).getId();
            var endpoint = mock(CraftStorageEndpoint.class);
            endpoints.when(() -> CraftStorageEndpoints.fromResolvedNetwork(s.network)).thenReturn(endpoint);
            endpoints.when(() -> CraftStorageEndpoints.extractExact(eq(endpoint), eq(s.player), any(), anyInt(), anyBoolean()))
                    .thenAnswer(inv -> stock.copyWithCount(inv.<Integer>getArgument(3)));
            for (byte action : new byte[]{RSSidePanelClickPacket.ACTION_EXTRACT_ONE,
                    RSSidePanelClickPacket.ACTION_EXTRACT_STACK, RSSidePanelClickPacket.ACTION_EXTRACT_MAX}) {
                s.dispatch(new RSSidePanelClickPacket(action, false, id, 100 + action, GEN));
            }
            assertEquals(97, inventory.items.stream().filter(stack -> stack.is(Items.STONE))
                    .mapToInt(ItemStack::getCount).sum());
            assertEquals(8, cursor.getCount());
            verify(s.player.containerMenu, never()).setCarried(any());
        }
    }

    @Test
    void failedExtractionOnlyRemovesRowsThatReallyDisappeared() {
        var stock = new ItemStack(Items.IRON_PICKAXE, 32);
        stock.getOrCreateTag().putInt("variant", 1);
        try (var s = new Session(ItemStack.EMPTY); var endpoints = mockStatic(CraftStorageEndpoints.class)) {
            UUID id = s.list.add(stock).getId();
            var endpoint = mock(CraftStorageEndpoint.class);
            endpoints.when(() -> CraftStorageEndpoints.fromResolvedNetwork(s.network)).thenReturn(endpoint);
            endpoints.when(() -> CraftStorageEndpoints.extractExact(eq(endpoint), eq(s.player), any(), anyInt(), eq(true)))
                    .thenReturn(ItemStack.EMPTY);

            // 旧 ID 失效后不能转向新建的同种行。
            UUID expired = UUID.randomUUID();
            s.dispatch(new RSSidePanelClickPacket(RSSidePanelClickPacket.ACTION_EXTRACT_ONE, false, expired, 31, GEN));
            s.views.verify(() -> RSSidePanelNetworkHandler.sendDeltaImmediate(eq(s.player), eq(expired), any(), anyLong(), eq(false)));
            endpoints.verifyNoInteractions();
            // 权威缓存有此项，模拟却暂时无法取物：不能冒报该行已清零。
            s.dispatch(new RSSidePanelClickPacket(RSSidePanelClickPacket.ACTION_EXTRACT_ONE, false, id, 32, GEN));
            s.views.verify(() -> RSSidePanelNetworkHandler.sendDeltaImmediate(any(), any(), any(), anyLong(), anyBoolean()), times(1));
            // 不再接受客户端声明的目标栈；模板必须取自该 UUID 的完整服务端身份。
            endpoints.verify(() -> CraftStorageEndpoints.extractExact(eq(endpoint), eq(s.player),
                    argThat(stack -> stack != null && ItemStack.isSameItemSameTags(stock, stack)), eq(1), eq(true)), times(1));

        }
    }

    @Test
    void delayedInsertDoesNotDepositAnotherCursorVariant() {
        var expected = new ItemStack(Items.IRON_PICKAXE);
        expected.getOrCreateTag().putInt("variant", 1);
        var actual = expected.copy();
        actual.getOrCreateTag().putInt("variant", 2);
        try (var s = new Session(actual); var inserts = mockStatic(TrackedNetworkInsertion.class)) {
            s.dispatch(new RSSidePanelClickPacket(expected, false, 65, GEN));
            inserts.verifyNoInteractions();
            assertEquals(1, actual.getCount());
            s.replies.verify(() -> RSSidePanelOperationResultPacket.send(eq(s.player), eq(65L), eq(false), isNull(), eq(0), any()));
        }
    }

    @Test
    void hiddenServerDataAndPartialInsertArePreserved() {
        var cursor = new ItemStack(registerPublicTagOnlyItem(), 27);
        cursor.getOrCreateTag().putInt("visible", 7);
        cursor.getOrCreateTag().putInt("serverOnly", 23);
        // 模拟客户端只有共用标签，服务器仍有完整私有数据。
        var visible = cursor.copyWithCount(1);
        visible.getOrCreateTag().remove("serverOnly");
        var packet = new RSSidePanelClickPacket(visible, false, 72, GEN);
        try (var s = new Session(cursor); var inserts = mockStatic(TrackedNetworkInsertion.class)) {
            inserts.when(() -> TrackedNetworkInsertion.insert(eq(s.network), eq(s.player), any())).thenAnswer(inv -> {
                ItemStack actual = inv.getArgument(2);
                assertEquals(27, actual.getCount());
                assertEquals(23, actual.getTag().getInt("serverOnly"));
                return actual.copyWithCount(11);
            });
            s.dispatch(packet);
            assertEquals(11, cursor.getCount());
            assertEquals(23, cursor.getTag().getInt("serverOnly"));
            s.replies.verify(() -> RSSidePanelOperationResultPacket.send(eq(s.player), eq(72L), eq(true), isNull(), eq(16), any()));
        }
    }

    private static Item registerPublicTagOnlyItem() {
        var registry = (ForgeRegistry<Item>) ForgeRegistries.ITEMS;
        var vanilla = (MappedRegistry<Item>) BuiltInRegistries.ITEM;
        var id = ResourceLocation.parse("test:sidebar_public_tag");
        if (registry.containsKey(id)) return registry.getValue(id);
        boolean locked = registry.isLocked();
        registry.unfreeze();
        vanilla.unfreeze();
        try {
            Item item = new Item(new Item.Properties()) {
                @Override public CompoundTag getShareTag(ItemStack stack) {
                    var tag = stack.getOrCreateTag();
                    tag.remove("serverOnly");
                    return tag;
                }
            };
            registry.register(id, item);
            return item;
        } finally {
            vanilla.freeze();
            if (locked) registry.freeze();
        }
    }

    @Test
    void insertRequiresCurrentAccessSubscribedGenerationAndPermission() {
        var cursor = new ItemStack(Items.STONE, 8);
        try (var s = new Session(cursor); var inserts = mockStatic(TrackedNetworkInsertion.class)) {
            var request = new RSSidePanelClickPacket(cursor, false, 8, GEN);
            s.networks.when(() -> RSIntegrationNetwork.resolveNetworkFromPlayer(s.player)).thenReturn(s.network);
            s.networks.when(() -> RSIntegrationNetwork.resolveSidePanelAccess(s.player)).thenReturn(null);
            s.dispatch(request); // 旧网仍保留，真实终端已经关闭。
            s.networks.when(() -> RSIntegrationNetwork.resolveSidePanelAccess(s.player)).thenReturn(s.network);
            s.dispatch(new RSSidePanelClickPacket(cursor, false, 9, GEN + 1)); // 重开前后的代际不一致。
            var other = mock(INetwork.class);
            when(other.canRun()).thenReturn(true);
            s.networks.when(() -> RSIntegrationNetwork.resolveSidePanelAccess(s.player)).thenReturn(other);
            s.dispatch(request); // 新终端和旧画面不是同一网。
            s.networks.when(() -> RSIntegrationNetwork.resolveSidePanelAccess(s.player)).thenReturn(s.network);
            var security = mock(ISecurityManager.class);
            when(s.network.getSecurityManager()).thenReturn(security);
            s.dispatch(request); // 已获展示许可并不等于有存入权限。
            inserts.verifyNoInteractions();
            assertEquals(8, cursor.getCount());
        }
    }

    @Test
    void disabledPanelRejectsBothSingleAndDragExtraction() {
        ServerPlayer player = mock(ServerPlayer.class);
        var context = mock(NetworkEvent.Context.class);
        when(context.getSender()).thenReturn(player);
        when(context.enqueueWork(any(Runnable.class))).thenAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            return CompletableFuture.completedFuture(null);
        });
        var id = UUID.randomUUID();
        try (var flag = mockStatic(RSSidePanelFeatureFlag.class)) {
            flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(false);
            RSSidePanelClickPacket.handle(new RSSidePanelClickPacket(
                    RSSidePanelClickPacket.ACTION_EXTRACT_STACK, false, id, 1L, GEN), () -> context);
            RSSidePanelClickPacket.handle(new RSSidePanelClickPacket(List.of(id), 2L, GEN), () -> context);
            verify(context, times(2)).setPacketHandled(true);
            verifyNoInteractions(player);
        }
    }

    @Test
    void dragPacketRejectsCountsAboveTheConfiguredSlotCeiling() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeByte(RSSidePanelClickPacket.ACTION_DRAG_DISTRIBUTE);
        buffer.writeVarLong(1L);
        buffer.writeVarLong(GEN);
        buffer.writeVarInt(RSSidePanelClickPacket.MAX_DRAG_ITEMS + 1);

        assertThrows(IllegalArgumentException.class, () -> RSSidePanelClickPacket.decode(buffer));

        var packet = new RSSidePanelClickPacket(Collections.nCopies(
                RSSidePanelClickPacket.MAX_DRAG_ITEMS + 1, UUID.randomUUID()), 1L, GEN);
        FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
        assertThrows(IllegalArgumentException.class, () -> packet.encode(out));
    }

    @Test
    void rejectsOversizedEncodedBatch() {
        var packet = new RSSidePanelDeltaPacket(Collections.nCopies(
                RSSidePanelDeltaPacket.MAX_ENTRIES + 1, null));

        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        assertThrows(IllegalArgumentException.class, () -> packet.encode(buffer));
    }

    @Test
    void rejectsOversizedDecodedBatch() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeVarLong(GEN);
        buffer.writeVarInt(RSSidePanelDeltaPacket.MAX_ENTRIES + 1);

        assertThrows(DecoderException.class, () -> RSSidePanelDeltaPacket.decode(buffer));
    }

    @Test
    void sharedEncodingMatchesTypedWireFormatWithoutRemovedIdentity() {
        ItemStack source = new ItemStack(Items.STONE, 42);
        CompoundTag tag = new CompoundTag();
        tag.putString("identity", "shared");
        source.setTag(tag);
        UUID id = UUID.randomUUID();
        for (int count : new int[]{0, 42, Integer.MAX_VALUE}) {
            var entry = new RSSidePanelDeltaPacket.Entry(id, source, count, 77, true, 9);
            var packet = new RSSidePanelDeltaPacket(List.of(entry));
            FriendlyByteBuf first = new FriendlyByteBuf(Unpooled.buffer());
            FriendlyByteBuf second = new FriendlyByteBuf(Unpooled.buffer());
            FriendlyByteBuf legacy = new FriendlyByteBuf(Unpooled.buffer());
            try {
                packet.encode(first);
                packet.encode(second);
                legacy.writeVarLong(0);
                legacy.writeVarInt(1);
                legacy.writeUUID(id);
                legacy.writeByte(count == 0 ? 16 : 1 | 4 | 8 | 16);
                if (count > 0) {
                    legacy.writeItem(source.copyWithCount(1));
                    legacy.writeVarInt(count);
                    legacy.writeVarLong(77);

                }
                legacy.writeVarLong(9);
                byte[] expectedWire = ByteBufUtil.getBytes(first);
                assertTrue(Arrays.equals(ByteBufUtil.getBytes(legacy), expectedWire),
                        "wire bytes differ for count " + count + ": legacy="
                                + java.util.HexFormat.of().formatHex(ByteBufUtil.getBytes(legacy))
                                + ", shared=" + java.util.HexFormat.of().formatHex(expectedWire));
                assertTrue(Arrays.equals(ByteBufUtil.getBytes(first), ByteBufUtil.getBytes(second)));
                var decoded = RSSidePanelDeltaPacket.decode(first).entries.get(0);
                assertEquals(count, decoded.stack.getCount());
                if (count > 0) assertEquals(tag, decoded.stack.getTag());
                FriendlyByteBuf reencoded = new FriendlyByteBuf(Unpooled.buffer());
                try {
                    new RSSidePanelDeltaPacket(List.of(decoded)).encode(reencoded);
                    assertTrue(Arrays.equals(expectedWire, ByteBufUtil.getBytes(reencoded)));
                } finally {
                    reencoded.release();
                }
                assertEquals(9, decoded.operationId);
            } finally {
                first.release();
                second.release();
                legacy.release();
            }
        }
        assertEquals(42, source.getCount());
        assertEquals("shared", source.getTag().getString("identity"));
    }

    @Test
    void knownIdentityQuantityIsSizeIndependentAndPreservesLargeCounts() {
        var id = UUID.randomUUID();
        var item = new ItemStack(Items.STONE, 64);
        item.getOrCreateTag().putString("payload", "q".repeat(8000));
        var full = new RSSidePanelDeltaPacket.Entry(id, item, Integer.MAX_VALUE, 123L, true, 0L);
        var amount = RSSidePanelDeltaPacket.Entry.quantity(id, Integer.MAX_VALUE, 123L, true, 0L);
        var a = new FriendlyByteBuf(Unpooled.buffer());
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try {
            new RSSidePanelDeltaPacket(List.of(full)).encode(a);
            new RSSidePanelDeltaPacket(List.of(amount)).encode(b);
            assertTrue(b.readableBytes() <= 26);
            assertTrue(a.readableBytes() > b.readableBytes() + 7000);
            var decoded = RSSidePanelDeltaPacket.decode(b).entries.get(0);
            assertTrue(decoded.quantityOnly());
            assertEquals(Integer.MAX_VALUE, decoded.count());
            assertEquals(id, decoded.stackId);
            assertEquals(123L, decoded.timestamp);
            assertTrue(decoded.craftable);
        } finally { a.release(); b.release(); }
    }

    @Test
    void pagePlanningUsesActualNbtBytesBeforeForgeCustomPayloadConstruction() {
        var rows = new ArrayList<RSSidePanelDeltaPacket.Entry>();
        for (int i = 0; i < 120; i++) {
            var stack = new ItemStack(Items.WRITTEN_BOOK, 1);
            stack.getOrCreateTag().putString("testData", "x".repeat(11500) + i);
            rows.add(new RSSidePanelDeltaPacket.Entry(new UUID(1, i), stack, 7L, false));
        }
        var plan = new SidePanelBytePages(rows, 120);
        while (!plan.ready()) plan.advance(7);
        assertTrue(plan.count() > 1);
        int total = 0;
        for (int page = 0; page < plan.count(); page++) {
            var slice = rows.subList(plan.from(page), plan.end(page));
            var packet = new RSSidePanelSyncPacket(slice.stream().map(e -> e.stackId).toList(),
                    slice.stream().map(e -> e.stack).toList(), Collections.nCopies(slice.size(), 7L),
                    Collections.nCopies(slice.size(), false), 120, true, "RS", page, plan.count(), 1);
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                packet.encode(buf);
                assertTrue(buf.readableBytes() <= SidePanelWireLimits.PAGE_BYTES + 2048);
                new ClientboundCustomPayloadPacket(ResourceLocation.tryParse("rs_integration:test"), buf);
                total += RSSidePanelSyncPacket.decode(buf).items.size();
            } finally { buf.release(); }
        }
        assertEquals(120, total);
    }

    @Test
    void legalMegabyteItemSurvivesPhysicalFramesInReverseOrderAndDuplicates() {
        SyncHandler.clearOnLogout();
        SyncHandler.openView();
        try {
            UUID id = new UUID(17, 19);
            var item = new ItemStack(Items.WRITTEN_BOOK, 37);
            byte[] nbt = new byte[1_180_000];
            for (int i = 0; i < nbt.length; i++) nbt[i] = (byte) (i * 31);
            item.getOrCreateTag().putByteArray("large", nbt);
            var entry = new RSSidePanelDeltaPacket.Entry(id, item, 97L, false);
            byte[] body = entry.uncachedBytes();
            assertEquals(body.length, entry.wireSize());
            assertTrue(body.length > 1_048_576);
            var pieces = new ArrayList<RSSidePanelFragmentPacket>();
            for (int start = 0; start < body.length; start += RSSidePanelFragmentPacket.PART) {
                var tx = new RSSidePanelFragmentPacket(true, 4, 1, 0, 1, 1, "RS",
                        body.length, start, body, start);
                var buf = new FriendlyByteBuf(Unpooled.buffer());
                try {
                    tx.encode(buf);
                    assertTrue(buf.readableBytes() <= RSSidePanelFragmentPacket.PART + 2048);
                    new ClientboundCustomPayloadPacket(ResourceLocation.tryParse("rs_integration:test"), buf);
                    pieces.add(RSSidePanelFragmentPacket.decode(buf));
                } finally { buf.release(); }
            }
            Collections.reverse(pieces);
            for (int i = 0; i < pieces.size() - 1; i++) {
                SyncHandler.onFragmentReceived(pieces.get(i));
                SyncHandler.onFragmentReceived(pieces.get(i));
                assertEquals(0L, SyncHandler.appliedGeneration());
            }
            SyncHandler.onFragmentReceived(pieces.get(pieces.size() - 1));
            var result = RSSidePanelClient.dataModel.getById(id);
            assertEquals(4L, SyncHandler.appliedGeneration());
            assertEquals(37, result.getCount());
            assertTrue(Arrays.equals(nbt, result.getStackView().getTag().getByteArray("large")));
        } finally { SyncHandler.clearOnLogout(); }
    }

    @Test
    void compactNbtMayExceedNativeDecodeBudgetEvenBelowOrdinaryPageBytes() {
        var stack = new ItemStack(Items.WRITTEN_BOOK, 1);
        var list = new ListTag();
        for (int i = 0; i < 65000; i++) list.add(new CompoundTag());
        stack.getOrCreateTag().put("nodes", list);
        var row = new RSSidePanelDeltaPacket.Entry(new UUID(66, 77), stack, 1L, false);
        var data = row.uncachedBytes();
        assertTrue(data.length < SidePanelWireLimits.PAGE_BYTES);
        var raw = new FriendlyByteBuf(Unpooled.wrappedBuffer(data));
        try {
            assertThrows(RuntimeException.class, () -> RSSidePanelDeltaPacket.decodeRow(raw));
        } finally { raw.release(); }
        assertEquals(Integer.MAX_VALUE, row.wireSize(),
                "正常网络页也必须隔离原生读取器不能恢复的身份");
    }

    @Test
    void sharedTemplateSeparatesCountsFromOldSnapshotsAndBoundsEncodedMemory() {
        var stack = new ItemStack(Items.WRITTEN_BOOK, 5);
        stack.getOrCreateTag().putString("title", "原始");
        var row = new RSSidePanelDeltaPacket.Entry(new UUID(88, 99), stack, 4L, false);
        int oldLength = row.wireSize();
        var newer = row.withMetadata(10000, 991L, true);
        stack.getOrCreateTag().putString("title", "已变更");
        assertTrue(newer.stack == row.stack, "同身份的纯计数变动复用私有模板");
        assertEquals("原始", newer.stack.getTag().getString("title"));
        assertEquals(5, row.snapshotStack().getCount());
        assertEquals(10000, newer.snapshotStack().getCount());
        assertTrue(newer.wireSize() > oldLength);
        assertEquals(newer.uncachedBytes().length, newer.wireSize());

        SidePanelWireCache.clear();
        var encodings = new AtomicInteger();
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        var keys = new Object[]{new Object(), new Object(), new Object()};
        int bodySize = 200_000;
        try {
            for (int i : new int[]{0, 0, 1, 2, 0}) {
                buf.clear();
                SidePanelWireCache.write(keys[i], buf, b -> { encodings.incrementAndGet(); b.writeZero(bodySize); });
                assertEquals(bodySize, buf.readableBytes());
            }
            assertEquals(4, encodings.get(), "命中一次；总量过限后淘汰最老页");
            SidePanelWireCache.expire(System.nanoTime() + 2_000_000_000L);
            buf.clear();
            SidePanelWireCache.write(keys[0], buf, b -> { encodings.incrementAndGet(); b.writeZero(bodySize); });
            assertEquals(5, encodings.get(), "静止回收不等玩家退出");
        } finally { SidePanelWireCache.clear(); buf.release(); }
    }

    @Test
    void roundTripPreservesAcknowledgement() {
        UUID stackId = UUID.randomUUID();
        RSSidePanelOperationResultPacket original = new RSSidePanelOperationResultPacket(
                17L, true, stackId, 32, RSSidePanelOperationResultPacket.ErrorCode.NONE);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        original.encode(buffer);

        RSSidePanelOperationResultPacket decoded = RSSidePanelOperationResultPacket.decode(buffer);

        assertEquals(17L, decoded.operationId());
        assertTrue(decoded.success());
        assertEquals(stackId, decoded.stackId());
        assertEquals(32, decoded.actualCount());
        assertEquals(RSSidePanelOperationResultPacket.ErrorCode.NONE, decoded.errorCode());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void decodeRejectsTrailingBytes() {
        RSSidePanelOperationResultPacket original = new RSSidePanelOperationResultPacket(
                18L, false, null, 0,
                RSSidePanelOperationResultPacket.ErrorCode.NOTHING_TRANSFERRED);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        original.encode(buffer);
        buffer.writeByte(1);

        assertThrows(IllegalArgumentException.class,
                () -> RSSidePanelOperationResultPacket.decode(buffer));
    }
}
