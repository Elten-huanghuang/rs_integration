package com.huanghuang.rsintegration.network.binding;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;

import com.huanghuang.rsintegration.crafting.DeepPlanningFixture;
import com.huanghuang.rsintegration.machine.client.BindingSyncChunkAccumulator;
import com.huanghuang.rsintegration.network.binding.BindingSyncCodec.Payload;
import com.huanghuang.rsintegration.network.binding.MachineBindingService.PlayerEndpoint;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static com.huanghuang.rsintegration.network.binding.MachineBindingSnapshotService.Scope.ALL;
import static com.huanghuang.rsintegration.network.binding.MachineBindingSnapshotService.Scope.BD_TERMINALS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class MachineBindingSnapshotServiceTest extends BootstrapTest {
    @BeforeAll
    static void initializeMod() {
        DeepPlanningFixture.initializeMod();
    }

    private static final String RS_GRID = "refinedstorage:grid";
    private static final String BD_TERMINAL = "beyonddimensions:net_terminal_item";
    private static final ResourceLocation OVERWORLD = ResourceLocation.parse("minecraft:overworld");

    private final MachineBindingSnapshotService snapshots = new MachineBindingSnapshotService();
    private final ServerPlayer player = mock(ServerPlayer.class);

    MachineBindingSnapshotServiceTest() {
        when(player.getUUID()).thenReturn(UUID.randomUUID());
    }

    @AfterEach
    void clearClientState() {
        BindingSyncChunkAccumulator.clear();
    }

    @Test
    void standaloneSnapshotIncludesOnlyBdTerminalsAndKeepsTheirIdentity() {
        PlayerEndpoint bd = endpoint(BD_TERMINAL, 2);
        List<Payload> sent = new ArrayList<>();
        try (var bindings = mockStatic(MachineBindingService.class)) {
            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player)).thenReturn(List.of(
                    endpoint(RS_GRID, 1), bd, endpoint("beyonddimensions:other_item", 3)));
            snapshots.send(player, BD_TERMINALS, true, sent::add);
        }

        assertEquals(1, sent.size());
        List<BindingInfo> entries = sent.get(0).bindings();
        assertEquals(List.of(BD_TERMINAL), entries.stream().map(BindingInfo::itemKey).toList());
        assertEquals(bd.bookId(), entries.get(0).bindingBookId());
        assertEquals(bd.endpointId(), entries.get(0).endpointId());
        assertEquals("机器 2", entries.get(0).customName());
    }

    @Test
    void mixedSnapshotReplacesFilteredViewOnlyAfterAllChunksArrive() {
        List<PlayerEndpoint> endpoints = new ArrayList<>();
        endpoints.add(endpoint(BD_TERMINAL, 0));
        for (int index = 1; index <= BindingSyncCodec.CHUNK_SIZE; index++) {
            endpoints.add(endpoint(RS_GRID, index));
        }
        List<Payload> filtered = new ArrayList<>();
        List<Payload> full = new ArrayList<>();
        try (var bindings = mockStatic(MachineBindingService.class)) {
            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player)).thenReturn(endpoints);
            snapshots.send(player, BD_TERMINALS, true, filtered::add);
            snapshots.send(player, ALL, false, full::add);
        }

        assertEquals(List.of(BD_TERMINAL), accept(filtered.get(0)).stream().map(BindingInfo::itemKey).toList());
        assertEquals(2, full.size());
        assertTrue(full.get(0).generation() > filtered.get(0).generation());
        assertEquals(full.get(0).generation(), full.get(1).generation());
        assertNull(accept(full.get(0)));
        var complete = accept(full.get(1));
        assertEquals(endpoints.stream().map(PlayerEndpoint::endpointId).toList(),
                complete.stream().map(BindingInfo::endpointId).toList());
        assertEquals(BD_TERMINAL, complete.get(0).itemKey());
        assertEquals(RS_GRID, complete.get(1).itemKey());
    }

    @Test
    void changingScopeSendsEmptySnapshotEvenWhenEndpointFingerprintIsUnchanged() {
        List<Payload> sent = new ArrayList<>();
        try (var bindings = mockStatic(MachineBindingService.class)) {
            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player)).thenReturn(List.of());
            snapshots.send(player, ALL, false, sent::add);
            snapshots.send(player, BD_TERMINALS, false, sent::add);
            snapshots.send(player, BD_TERMINALS, false, sent::add);
        }

        assertEquals(2, sent.size());
        assertTrue(sent.get(1).generation() > sent.get(0).generation());
        assertEquals(List.of(), accept(sent.get(1)));
    }

    @Test
    void routineRefreshDeduplicatesButForceRevisionAndLogoutSendAgain() {
        PlayerEndpoint original = endpoint(RS_GRID, 1);
        PlayerEndpoint revised = new PlayerEndpoint(original.bookId(), original.itemKey(),
                original.endpointId(), original.entry(), original.revision() + 1);
        List<Payload> sent = new ArrayList<>();
        try (var bindings = mockStatic(MachineBindingService.class)) {
            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player)).thenReturn(List.of(original));
            snapshots.send(player, ALL, false, sent::add);
            snapshots.send(player, ALL, false, sent::add);
            assertEquals(1, sent.size());

            snapshots.send(player, ALL, true, sent::add);
            assertEquals(2, sent.size());
            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player)).thenReturn(List.of(revised));
            snapshots.send(player, ALL, false, sent::add);
            assertEquals(3, sent.size());

            snapshots.forgetPlayer(player.getUUID());
            snapshots.send(player, ALL, false, sent::add);
            assertEquals(4, sent.size());
        }
    }

    @Test
    void failedConversionKeepsLastSentFingerprintAndRetriesChangedBindings() {
        var original = List.of(endpoint(RS_GRID, 1));
        var changed = List.of(endpoint(BD_TERMINAL, 2));
        var originalInfos = MachineBindingInfoFactory.fromEndpoints(original);
        var changedInfos = MachineBindingInfoFactory.fromEndpoints(changed);
        List<Payload> sent = new ArrayList<>();
        try (var bindings = mockStatic(MachineBindingService.class);
             var factory = mockStatic(MachineBindingInfoFactory.class)) {
            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player)).thenReturn(original);
            factory.when(() -> MachineBindingInfoFactory.fromEndpoints(original)).thenReturn(originalInfos);
            factory.when(() -> MachineBindingInfoFactory.fromEndpoints(changed))
                    .thenThrow(new IllegalStateException("模拟转换失败")).thenReturn(changedInfos);
            snapshots.send(player, ALL, false, sent::add);
            assertEquals(1, sent.size());
            assertEquals(originalInfos, accept(sent.get(0)));
            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player)).thenReturn(changed);
            snapshots.send(player, ALL, false, sent::add);
            assertEquals(1, sent.size(), "转换失败不能用空包覆盖客户端快照");

            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player)).thenReturn(original);
            snapshots.send(player, ALL, false, sent::add);
            assertEquals(1, sent.size(), "上次成功发送的指纹仍然有效");
            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player)).thenReturn(changed);
            snapshots.send(player, ALL, false, sent::add);
            snapshots.send(player, ALL, false, sent::add);
            assertEquals(2, sent.size());
            assertEquals(List.of(changed.get(0).endpointId()),
                    accept(sent.get(1)).stream().map(BindingInfo::endpointId).toList());
        }
    }

    @Test
    void snapshotRoundTripsAsOneGenerationAcrossChunkBoundaries() {
        for (int count : new int[]{0, 128, 129, 4096, 4097, BindingSyncCodec.MAX_CHUNKS * 128}) {
            List<PlayerEndpoint> endpoints = new ArrayList<>();
            for (int i = 0; i < count; i++) endpoints.add(endpoint(RS_GRID, i));
            var chunks = BindingSyncCodec.chunks(MachineBindingInfoFactory.fromEndpoints(endpoints), 9L);
            assertEquals(Math.max(1, (count + 127) / 128), chunks.size());
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                for (int i = chunks.size() - 1; i >= 0; i--) {
                    buf.clear();
                    BindingSyncCodec.encode(buf, chunks.get(i));
                    Payload decoded = BindingSyncCodec.decode(buf);
                    assertEquals(0, buf.readableBytes());
                    assertEquals(9L, decoded.generation());
                    assertEquals(i, decoded.chunkIndex());
                    var complete = accept(decoded);
                    if (i > 0) assertNull(complete);
                    else assertEquals(endpoints.stream().map(PlayerEndpoint::endpointId).toList(),
                            complete.stream().map(BindingInfo::endpointId).toList());
                }
            } finally {
                buf.release();
            }
        }
    }

    @Test
    void oversizeSnapshotDoesNotSendOrReplaceLastSuccessfulFingerprint() {
        var original = List.of(endpoint(RS_GRID, 1));
        int tooMany = BindingSyncCodec.MAX_CHUNKS * BindingSyncCodec.CHUNK_SIZE + 1;
        var info = MachineBindingInfoFactory.fromEndpoints(original).get(0);
        assertThrows(IllegalArgumentException.class,
                () -> BindingSyncCodec.chunks(Collections.nCopies(tooMany, info), 1L));
        List<Payload> sent = new ArrayList<>();
        try (var bindings = mockStatic(MachineBindingService.class)) {
            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player))
                    .thenReturn(original).thenReturn(Collections.nCopies(tooMany, original.get(0)))
                    .thenReturn(original);
            for (int i = 0; i < 3; i++) snapshots.send(player, ALL, false, sent::add);
        }
        assertEquals(1, sent.size());
        assertEquals(original.get(0).endpointId(), accept(sent.get(0)).get(0).endpointId());
    }

    @Test
    void invalidChunkHeadersAndCountsFailBeforeWritingOrReadingEntries() {
        var info = MachineBindingInfoFactory.fromEndpoints(List.of(endpoint(RS_GRID, 1))).get(0);
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var bad : List.of(new Payload(List.of(), 1, 0, BindingSyncCodec.MAX_CHUNKS + 1),
                    new Payload(List.of(), 1, 1, 1),
                    new Payload(Collections.nCopies(129, info), 1, 0, 1))) {
                buf.clear();
                assertThrows(IllegalArgumentException.class, () -> BindingSyncCodec.encode(buf, bad));
                assertEquals(0, buf.writerIndex());
                buf.writeVarLong(1).writeVarInt(bad.chunkIndex()).writeVarInt(bad.totalChunks())
                        .writeVarInt(bad.bindings().size());
                assertThrows(IllegalArgumentException.class, () -> BindingSyncCodec.decode(buf));
            }
        } finally {
            buf.release();
        }
    }

    @Test
    void failedSendDoesNotSuppressRetry() {
        List<Payload> sent = new ArrayList<>();
        try (var bindings = mockStatic(MachineBindingService.class)) {
            bindings.when(() -> MachineBindingService.collectPlayerEndpoints(player))
                    .thenReturn(List.of(endpoint(RS_GRID, 1)));
            assertThrows(IllegalStateException.class, () -> snapshots.send(player, ALL, false,
                    ignored -> { throw new IllegalStateException("模拟发送失败"); }));
            snapshots.send(player, ALL, false, sent::add);
        }
        assertEquals(1, sent.size());
    }

    private static List<BindingInfo> accept(Payload payload) {
        return BindingSyncChunkAccumulator.accept(
                payload.generation(), payload.chunkIndex(), payload.totalChunks(), payload.bindings());
    }

    private static PlayerEndpoint endpoint(String itemKey, int index) {
        return new PlayerEndpoint(UUID.randomUUID(), ResourceLocation.parse(itemKey), MachineEndpointId.create(),
                new BindingStorage.BindingEntry(OVERWORLD, new BlockPos(index, 64, 0),
                        "block.minecraft.furnace", null, ItemStack.EMPTY, "机器 " + index), 1L);
    }
}
