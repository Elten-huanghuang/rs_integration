package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.CraftCancelPacket;

import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftOutputProgress;
import com.huanghuang.rsintegration.crafting.progress.model.CraftProgressTiming;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.DetailPriority;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CraftPacketCodecTest extends BootstrapTest {

    private static FriendlyByteBuf buffer() {
        return new FriendlyByteBuf(Unpooled.buffer());
    }

    @Test
    void progressPacketRoundTripsStructuredResultAndReason() {
        UUID craftId = UUID.randomUUID();
        CraftProgressSnapshot snapshot = new CraftProgressSnapshot(craftId, 9,
                CraftProgressSnapshot.Result.WAITING,
                CraftProgressSnapshot.Reason.MACHINE_BUSY,
                1, 3, 1, "diagnostic", List.of(
                new NodeProgress(0, NodeState.SUCCEEDED, "test:first", "generic",
                        new ItemStack(Items.IRON_INGOT), 3, 3, 0, "", CraftProgressSnapshot.Reason.NONE, "", false),
                new NodeProgress(1, NodeState.RUNNING, "test:second", "malum",
                        new ItemStack(Items.DIAMOND), 2, 5, 2, "test:dimension@1, 2, 3",
                        CraftProgressSnapshot.Reason.MACHINE_BUSY, "machine probe", true)));
        FriendlyByteBuf buf = buffer();

        new CraftProgressPacket(snapshot).encode(buf);
        CraftProgressSnapshot decoded = CraftProgressPacket.decode(buf).snapshot();

        assertEquals(snapshot.craftId(), decoded.craftId());
        assertEquals(snapshot.sequence(), decoded.sequence());
        assertEquals(snapshot.result(), decoded.result());
        assertEquals(snapshot.reason(), decoded.reason());
        assertEquals(snapshot.nodes().size(), decoded.nodes().size());
        for (int i = 0; i < snapshot.nodes().size(); i++) {
            NodeProgress expected = snapshot.nodes().get(i);
            NodeProgress actual = decoded.nodes().get(i);
            assertEquals(expected.nodeId(), actual.nodeId());
            assertEquals(expected.state(), actual.state());
            assertTrue(ItemStack.matches(expected.displayOutput(), actual.displayOutput()));
            assertEquals(expected.machineLabel(), actual.machineLabel());
        }
        assertEquals(0, buf.readableBytes());
        assertFalse(decoded.isTerminal());
    }

    @Test
    void terminalResultSurvivesRoundTrip() {
        CraftProgressSnapshot snapshot = new CraftProgressSnapshot(UUID.randomUUID(),
                CraftProgressSnapshot.TERMINAL_SEQUENCE,
                CraftProgressSnapshot.Result.CANCELLED,
                CraftProgressSnapshot.Reason.PLAYER_CANCELLED,
                2, 5, 0, "Player cancelled the craft");
        FriendlyByteBuf buf = buffer();

        new CraftProgressPacket(snapshot).encode(buf);
        CraftProgressSnapshot decoded = CraftProgressPacket.decode(buf).snapshot();

        assertEquals(CraftProgressSnapshot.Result.CANCELLED, decoded.result());
        assertEquals(CraftProgressSnapshot.Reason.PLAYER_CANCELLED, decoded.reason());
        assertTrue(decoded.isTerminal());
    }

    @Test
    void unknownEnumsUseSafeFallbacks() {
        FriendlyByteBuf buf = basePayload(Integer.MAX_VALUE, Integer.MAX_VALUE);
        buf.writeVarInt(1);
        buf.writeVarInt(0);
        buf.writeVarInt(Integer.MAX_VALUE);
        buf.writeUtf("test:recipe");
        buf.writeUtf("generic");
        buf.writeItem(ItemStack.EMPTY);
        buf.writeVarInt(0);
        buf.writeVarInt(1);
        buf.writeVarInt(0);
        buf.writeUtf("");
        buf.writeVarInt(Integer.MAX_VALUE);
        buf.writeUtf("");
        buf.writeBoolean(false);
        CraftProgressPacket.writeNodeMonitorData(buf, new NodeProgress(0, NodeState.UNKNOWN, "", "", ItemStack.EMPTY,
                0, 1, 0, "", CraftProgressSnapshot.Reason.UNKNOWN, "", false));

        CraftProgressSnapshot decoded = CraftProgressPacket.decode(buf).snapshot();

        assertEquals(CraftProgressSnapshot.Result.RUNNING, decoded.result());
        assertEquals(CraftProgressSnapshot.Reason.UNKNOWN, decoded.reason());
        assertEquals(NodeState.UNKNOWN, decoded.nodes().get(0).state());
        assertEquals(CraftProgressSnapshot.Reason.UNKNOWN, decoded.nodes().get(0).reason());
    }

    @Test
    void progressPacketRejectsOversizedNodeCount() {
        FriendlyByteBuf buf = basePayload(0, 0);
        buf.writeVarInt(CraftProgressPacket.MAX_NODES + 1);
        assertThrows(DecoderException.class, () -> CraftProgressPacket.decode(buf));
    }

    @Test
    void progressDeltaPacketRoundTripsBaseSequenceAndChangedNodes() {
        UUID craftId = UUID.randomUUID();
        CraftProgressSnapshot snapshot = new CraftProgressSnapshot(craftId, 12,
                CraftProgressSnapshot.Result.RUNNING,
                CraftProgressSnapshot.Reason.MACHINE_BUSY,
                2, 5, 1, "waiting", List.of(
                new NodeProgress(3, NodeState.RUNNING, "test:recipe", "generic",
                        new ItemStack(Items.IRON_INGOT), 2, 4, 1, "overworld@1,2,3",
                        CraftProgressSnapshot.Reason.MACHINE_BUSY, "busy", false)));
        FriendlyByteBuf buf = buffer();
        new CraftProgressDeltaPacket(craftId, 11, snapshot, snapshot.nodes()).encode(buf);
        CraftProgressDeltaPacket decoded = CraftProgressDeltaPacket.decode(buf);

        assertEquals(craftId, decoded.craftId());
        assertEquals(11, decoded.baseSequence());
        assertEquals(12, decoded.sequence());
        assertEquals(CraftProgressSnapshot.Reason.MACHINE_BUSY, decoded.reason());
        assertEquals(1, decoded.changedNodes().size());
        assertEquals(3, decoded.changedNodes().get(0).nodeId());
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void progressWindowPrioritizesActiveNodesThenReadyBlockedAndDiagnostics() {
        var done = progressNode(0, NodeState.SUCCEEDED, 2);
        var diagnostic = new NodeProgress(1, NodeState.SUCCEEDED, "", "", ItemStack.EMPTY,
                2, 2, 0, "", CraftProgressSnapshot.Reason.NONE, "native progress", false);
        var blocked = progressNode(2, NodeState.BLOCKED, 0);
        var ready = progressNode(3, NodeState.READY, 0);
        var draining = new NodeProgress(4, NodeState.CANCELLED, "", "", ItemStack.EMPTY,
                0, 2, 0, "", CraftProgressSnapshot.Reason.NONE, "", true);
        var failed = progressNode(5, NodeState.FAILED, 0);
        var running = progressNode(6, NodeState.RUNNING, 0);
        var nodes = List.of(done, diagnostic, blocked, ready, draining, failed, running, ready);

        assertEquals(nodes, CraftProgressSnapshot.selectNodeDetails(nodes, nodes.size()));
        assertEquals(List.of(draining, failed, running, ready, blocked, diagnostic),
                CraftProgressSnapshot.selectNodeDetails(nodes, 6));
        assertEquals(List.of(draining, failed, running, ready, blocked, diagnostic, done),
                CraftProgressSnapshot.selectNodeDetails(nodes, 7));

        List<Integer> built = new ArrayList<>();
        var fromIds = CraftProgressSnapshot.selectNodeDetails(nodes.stream().map(NodeProgress::nodeId).toList(),
                5, id -> id, id -> {
                    var node = nodes.get(id);
                    return DetailPriority.of(node.state(), node.draining(), false);
                }, id -> {
                    built.add(id);
                    return nodes.get(id);
                });
        assertEquals(CraftProgressSnapshot.selectNodeDetails(nodes, 5), fromIds);
        assertEquals(List.of(4, 5, 6, 3, 2), built);
        assertEquals(List.of(running, ready), CraftProgressSnapshot.selectNodeDetails(
                List.of(progressNode(6, NodeState.READY, 0), ready, running), 2));
    }

    @Test
    void knownRuntimeFailureOutranksReadyEvenWhenItsStateHasNotChangedYet() {
        var nodes = List.of(progressNode(1, NodeState.READY, 0),
                progressNode(2, NodeState.BLOCKED, 0), progressNode(3, NodeState.RUNNING, 0));
        var selected = CraftProgressSnapshot.selectNodeDetails(nodes, 2, NodeProgress::nodeId,
                node -> DetailPriority.of(node.state(), node.nodeId() == 2, false), node -> node);
        assertEquals(List.of(nodes.get(1), nodes.get(2)), selected);
    }

    @Test
    void movingProgressWindowReplacesOldRunningNodeThenResumesDeltas() {
        UUID id = UUID.randomUUID();
        int limit = CraftProgressSnapshot.MAX_NODE_DETAILS;
        List<NodeProgress> nodes = new ArrayList<>();
        for (int i = 0; i <= limit; i++) nodes.add(progressNode(i, NodeState.READY, 0));
        nodes.set(0, progressNode(0, NodeState.RUNNING, 0));
        var first = progressFrame(id, 1, nodes);
        nodes.set(0, progressNode(0, NodeState.SUCCEEDED, 2));
        nodes.set(limit, progressNode(limit, NodeState.RUNNING, 0));
        var moved = progressFrame(id, 2, nodes);
        nodes.set(limit, progressNode(limit, NodeState.RUNNING, 1));
        var updated = progressFrame(id, 3, nodes);

        FriendlyByteBuf buf = buffer();
        try {
            assertFalse(CraftProgressPublisher.shouldSendDelta(first, moved, 40));
            for (var full : List.of(first, moved)) {
                new CraftProgressPacket(full).encode(buf);
                CraftProgressTracker.onProgress(CraftProgressPacket.decode(buf).snapshot());
                assertEquals(0, buf.readableBytes());
                assertEquals(full.sequence(), CraftProgressTracker.get(id).sequence());
                assertEquals(full.nodes(), CraftProgressTracker.get(id).nodes());
            }
            assertTrue(CraftProgressPublisher.shouldSendDelta(moved, updated, 60));
            var changed = CraftProgressPublisher.changedNodes(moved, updated);
            assertEquals(1, changed.size());
            new CraftProgressDeltaPacket(id, moved.sequence(), updated, changed).encode(buf);
            CraftProgressTracker.onDelta(CraftProgressDeltaPacket.decode(buf));
            assertEquals(0, buf.readableBytes());
            var actual = CraftProgressTracker.get(id);
            assertEquals(updated.sequence(), actual.sequence());
            assertEquals(updated.nodes(), actual.nodes());
            assertEquals(1, actual.runningNodes());
            assertEquals(List.of(limit), actual.nodes().stream().filter(n -> n.state() == NodeState.RUNNING)
                    .map(NodeProgress::nodeId).toList());
        } finally {
            buf.release();
            CraftProgressTracker.clear();
        }
    }

    @Test
    void deltaCanAppendButCannotRemoveOrReorderNodeDetails() {
        UUID id = UUID.randomUUID();
        var a = progressNode(1, NodeState.RUNNING, 0);
        var b = progressNode(2, NodeState.READY, 0);
        var first = progressFrame(id, 1, List.of(a));
        var both = progressFrame(id, 2, List.of(a, b));
        assertTrue(CraftProgressPublisher.shouldSendDelta(first, both, 40));
        assertFalse(CraftProgressPublisher.shouldSendDelta(both, progressFrame(id, 3, List.of(a)), 60));
        assertFalse(CraftProgressPublisher.shouldSendDelta(both, progressFrame(id, 3, List.of(b, a)), 60));
    }

    private static NodeProgress progressNode(int id, NodeState state, int completed) {
        return new NodeProgress(id, state, "test:recipe", "generic", ItemStack.EMPTY,
                completed, 2, state == NodeState.RUNNING ? 1 : 0, "", CraftProgressSnapshot.Reason.NONE, "", false);
    }

    private static CraftProgressSnapshot progressFrame(UUID id, int sequence, List<NodeProgress> nodes) {
        return new CraftProgressSnapshot(id, sequence, CraftProgressSnapshot.Result.RUNNING,
                CraftProgressSnapshot.Reason.NONE, 0, nodes.size(), 1, "", nodes);
    }

    @Test
    void progressPacketRejectsInvalidOperationCounts() {
        FriendlyByteBuf buf = basePayload(0, 0);
        buf.writeVarInt(1);
        buf.writeVarInt(0);
        buf.writeVarInt(NodeState.RUNNING.ordinal());
        buf.writeUtf("test:recipe");
        buf.writeUtf("generic");
        buf.writeItem(ItemStack.EMPTY);
        buf.writeVarInt(2);
        buf.writeVarInt(2);
        buf.writeVarInt(1);
        buf.writeUtf("");
        buf.writeVarInt(CraftProgressSnapshot.Reason.NONE.ordinal());
        buf.writeUtf("");
        buf.writeBoolean(false);
        assertThrows(DecoderException.class, () -> CraftProgressPacket.decode(buf));
    }

    @Test
    void nodeProgressNormalizesNullsAndInvalidCounts() {
        NodeProgress progress = new NodeProgress(0, null, null, null, null,
                9, -1, 4, null, null, null, false);

        assertEquals(NodeState.UNKNOWN, progress.state());
        assertEquals(0, progress.completedOperations());
        assertEquals(0, progress.totalOperations());
        assertEquals(0, progress.runningOperations());
        assertEquals(CraftProgressSnapshot.Reason.NONE, progress.reason());
        assertEquals("", progress.technicalDetail());
    }

    @Test
    void startedAndCancelPacketsRoundTrip() {
        UUID craftId = UUID.randomUUID();
        FriendlyByteBuf started = buffer();
        ItemStack target = new ItemStack(Items.DIAMOND, 3);
        new CraftStartedPacket(craftId, 12, true, target).encode(started);
        CraftStartedPacket decodedStarted = CraftStartedPacket.decode(started);
        assertEquals(craftId, decodedStarted.craftId());
        assertEquals(12, decodedStarted.totalNodes());
        assertTrue(decodedStarted.graphMode());
        assertTrue(ItemStack.isSameItemSameTags(target, decodedStarted.target()));
        assertEquals(3, decodedStarted.target().getCount());

        FriendlyByteBuf cancel = buffer();
        new CraftCancelPacket(craftId).encode(cancel);
        assertEquals(craftId, CraftCancelPacket.decode(cancel).craftId());
    }

    private static FriendlyByteBuf basePayload(int result, int reason) {
        FriendlyByteBuf buf = buffer();
        buf.writeUUID(UUID.randomUUID());
        buf.writeVarInt(1);
        buf.writeVarInt(result);
        buf.writeVarInt(reason);
        buf.writeVarInt(0);
        buf.writeVarInt(1);
        buf.writeVarInt(0);
        buf.writeBoolean(false);
        return buf;
    }

    @Test
    void outputQuantitiesRoundTripThroughStartedFullAndDeltaPacketsWithoutStackCountLimits() {
        UUID id = UUID.randomUUID();
        CraftOutputProgress progress = new CraftOutputProgress(3_000_000_000L, 4_000_000_000L);
        var snapshot = new CraftProgressSnapshot(id, 2, CraftProgressSnapshot.Result.RUNNING,
                CraftProgressSnapshot.Reason.NONE, 0, 1, 1, null, List.of(), progress);
        FriendlyByteBuf started = buffer();
        new CraftStartedPacket(id, 1, true, new ItemStack(Items.DIAMOND), progress).encode(started);
        assertEquals(progress, CraftStartedPacket.decode(started).outputProgress());
        assertEquals(0, started.readableBytes());
        FriendlyByteBuf full = buffer();
        new CraftProgressPacket(snapshot).encode(full);
        assertEquals(progress, CraftProgressPacket.decode(full).snapshot().outputProgress());
        assertEquals(0, full.readableBytes());
        FriendlyByteBuf delta = buffer();
        new CraftProgressDeltaPacket(id, 1, snapshot, List.of()).encode(delta);
        assertEquals(progress, CraftProgressDeltaPacket.decode(delta).outputProgress());
        assertEquals(0, delta.readableBytes());
    }

    @Test
    void oldProgressPayloadsWithoutQuantityExtensionsStillDecode() {
        FriendlyByteBuf full = basePayload(0, 0);
        full.writeVarInt(0);
        assertFalse(CraftProgressPacket.decode(full).snapshot().outputProgress().known());
        UUID id = UUID.randomUUID();
        FriendlyByteBuf started = buffer();
        new CraftStartedPacket(id, 1, true).encode(started);
        assertFalse(CraftStartedPacket.decode(started).outputProgress().known());
        FriendlyByteBuf delta = buffer();
        new CraftProgressDeltaPacket(id, 1, new CraftProgressSnapshot(id, 2,
                CraftProgressSnapshot.Result.RUNNING, CraftProgressSnapshot.Reason.NONE,
                0, 1, 0, null), List.of()).encode(delta);
        assertFalse(CraftProgressDeltaPacket.decode(delta).outputProgress().known());
    }

    @Test
    void deltaRetainsActualOutputQuantityWhenNoNodeChanged() {
        UUID id = UUID.randomUUID();
        try {
            CraftProgressTracker.onStarted(new CraftStartedPacket(id, 1, true, new ItemStack(Items.DIAMOND),
                    new CraftOutputProgress(0L, 64L)));
            assertEquals(new CraftOutputProgress(0L, 64L), CraftProgressTracker.get(id).outputProgress());
            var snapshot = new CraftProgressSnapshot(id, 1, CraftProgressSnapshot.Result.RUNNING,
                    CraftProgressSnapshot.Reason.NONE, 0, 1, 1, null, List.of(), new CraftOutputProgress(4L, 64L));
            FriendlyByteBuf delta = buffer();
            new CraftProgressDeltaPacket(id, 0, snapshot, List.of()).encode(delta);
            CraftProgressTracker.onDelta(CraftProgressDeltaPacket.decode(delta));
            assertEquals(new CraftOutputProgress(4L, 64L), CraftProgressTracker.get(id).outputProgress());
        } finally {
            CraftProgressTracker.clear();
        }
    }

    @Test
    void malformedOutputQuantityExtensionsAreRejected() {
        for (long[] quantities : new long[][]{{-1L, 64L}, {65L, 64L}, {0L, 0L}}) {
            FriendlyByteBuf buf = basePayload(0, 0);
            buf.writeVarInt(0);
            buf.writeVarLong(quantities[0]);
            buf.writeVarLong(quantities[1]);
            assertThrows(DecoderException.class, () -> CraftProgressPacket.decode(buf));
        }
    }

    @Test
    void authoritativeTimingSurvivesFullAndDeltaUpdatesWithKnownOrUnknownOutputCounts() {
        for (var output : List.of(CraftOutputProgress.UNKNOWN, new CraftOutputProgress(16, 64))) {
            UUID id = UUID.randomUUID();
            var timing = new CraftProgressTiming(123_000, 8_000);
            var snapshot = new CraftProgressSnapshot(id, 1, CraftProgressSnapshot.Result.WAITING,
                    CraftProgressSnapshot.Reason.MACHINE_BUSY, 0, 1, 0, null, List.of(), output, timing);
            FriendlyByteBuf full = buffer();
            new CraftProgressPacket(snapshot).encode(full);
            var decoded = CraftProgressPacket.decode(full).snapshot();
            assertEquals(output, decoded.outputProgress());
            assertEquals(timing, decoded.timing());
            assertEquals(0, full.readableBytes());
            try {
                CraftProgressTracker.onStarted(new CraftStartedPacket(id, 1, true));
                FriendlyByteBuf delta = buffer();
                new CraftProgressDeltaPacket(id, 0, snapshot, List.of()).encode(delta);
                CraftProgressTracker.onDelta(CraftProgressDeltaPacket.decode(delta));
                assertEquals(timing, CraftProgressTracker.get(id).timing());
                assertEquals(output, CraftProgressTracker.get(id).outputProgress());
                assertEquals(0, delta.readableBytes());
            } finally {
                CraftProgressTracker.clear();
            }
        }
    }

    @Test
    void legacyQuantityTailHasUnknownTimingAndMalformedTimingIsRejected() {
        FriendlyByteBuf legacy = basePayload(0, 0);
        legacy.writeVarInt(0);
        legacy.writeVarLong(1L);
        legacy.writeVarLong(64L);
        assertFalse(CraftProgressPacket.decode(legacy).snapshot().timing().known());
        for (long[] values : new long[][]{{-1, 0}, {10, -1}, {10, 11}}) {
            FriendlyByteBuf invalid = basePayload(0, 0);
            invalid.writeVarInt(0);
            invalid.writeVarLong(0L);
            invalid.writeVarLong(0L);
            invalid.writeVarInt(1);
            invalid.writeVarLong(values[0]);
            invalid.writeVarLong(values[1]);
            assertThrows(DecoderException.class, () -> CraftProgressPacket.decode(invalid));
        }
    }
}
