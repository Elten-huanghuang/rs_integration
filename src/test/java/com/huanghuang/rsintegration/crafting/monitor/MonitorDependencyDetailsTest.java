package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.WaitingInput;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import net.minecraft.network.chat.Component;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class MonitorDependencyDetailsTest extends BootstrapTest {
    @Test void machineDetailsAndHoverUseTheLoadedDimensionNameWithoutDroppingCoordinates() throws IOException {
        var language = mock(Language.class);
        var translations = new HashMap<String, String>();
        try (var json = Objects.requireNonNull(getClass().getResourceAsStream("/assets/rs_integration/lang/zh_cn.json"))) {
            Language.loadFromJson(json, translations::put);
        }
        when(language.getOrDefault(anyString())).thenAnswer(call ->
                translations.getOrDefault(call.getArgument(0), call.getArgument(0)));
        when(language.getOrDefault(anyString(), anyString())).thenAnswer(call ->
                translations.getOrDefault(call.getArgument(0), call.getArgument(1)));
        try (var locale = mockStatic(Language.class)) {
            locale.when(Language::getInstance).thenReturn(language);
            var snapshot = snapshot(List.of(machineNode(1, "minecraft:overworld@7, -60, -4 (+4)"),
                    machineNode(2, "test:unknown_dim@8, 64, 0"), machineNode(3, "remote machine")));
            var details = new MonitorDependencyDetails(snapshot);
            String location = "\u4e3b\u4e16\u754c \u00b7 7, -60, -4 (+4)";
            assertEquals(location, details.rows(1).get(2).detail().getString());
            assertEquals("test:unknown_dim \u00b7 8, 64, 0", details.rows(2).get(2).detail().getString());
            assertEquals("remote machine", details.rows(3).get(2).detail().getString());

            var steps = MonitorStepEntry.forRsi(snapshot);
            assertTrue(steps.get(0).tooltip().stream().anyMatch(line -> line.getString().equals(location)));
            assertEquals(List.of("node:1"), MonitorStepEntry.filter(steps, "\u4e3b\u4e16\u754c", false)
                    .stream().map(MonitorStepEntry::key).toList());
            assertEquals(List.of("node:1"), MonitorStepEntry.filter(steps, "minecraft:overworld", false)
                    .stream().map(MonitorStepEntry::key).toList());
        }
    }

    @Test void fluidWaitQuantitiesUseMillibucketsAndExternalWaitsNeedAttention() {
        assertEquals("1.2K mB", MonitorDependencyDetails.waitingAmount(true, 1250));
        assertEquals("×1.2K", MonitorDependencyDetails.waitingAmount(false, 1250));
        var waiting = node(1, NodeState.BLOCKED, Reason.WAITING_MATERIALS, List.of(new WaitingInput(
                new ItemStack(Items.COPPER_INGOT), 1250, -1)));
        assertEquals(MonitorDiagnostics.Kind.ATTENTION, MonitorDiagnostics.from(snapshot(List.of(waiting))).kind());
    }
    @Test void followsActualSourceIdsThroughSharedBranchesAndDoesNotCountOneCauseTwice() {
        var root = node(10, NodeState.BLOCKED, Reason.NONE, List.of(input(7), input(8)));
        var left = node(7, NodeState.BLOCKED, Reason.NONE, List.of(input(3)));
        var right = node(8, NodeState.BLOCKED, Reason.NONE, List.of(input(3)));
        var cause = node(3, NodeState.READY, Reason.NO_BOUND_MACHINE, List.of());
        var details = new MonitorDependencyDetails(snapshot(List.of(root, left, right, cause)));
        assertEquals(List.of(3), details.trace(10).causes().stream().map(NodeProgress::nodeId).toList());
        assertFalse(details.trace(10).incomplete());
        var rows = details.rows(10);
        assertEquals(List.of(3, 7, 8), rows.stream().filter(row -> row.targetNodeId() >= 0)
                .map(MonitorDependencyDetails.Row::targetNodeId).toList());
        assertEquals(Reason.NO_BOUND_MACHINE, details.node(rows.get(2).targetNodeId()).reason());
    }

    @Test void runningProducerIsNormalWaitingWhileExternalInputsAreTraceableCauses() {
        var root = node(10, NodeState.BLOCKED, Reason.NONE, List.of(input(7)));
        var running = node(7, NodeState.RUNNING, Reason.NONE, List.of());
        var details = new MonitorDependencyDetails(snapshot(List.of(root, running)));
        assertTrue(details.trace(10).causes().isEmpty());
        assertFalse(details.trace(10).incomplete());
        var external = node(7, NodeState.BLOCKED, Reason.WAITING_MATERIALS, List.of(input(-1)));
        details = new MonitorDependencyDetails(snapshot(List.of(root, external)));
        assertEquals(List.of(7), details.trace(10).causes().stream().map(NodeProgress::nodeId).toList());
        var reason = (TranslatableContents) details.rows(10).get(2).detail().getContents();
        assertEquals("rsi.monitor.wait.material", reason.getKey());
    }

    @Test void missingOrLimitedDetailsStayUnknownAndNeverCreateClickablePhantomSteps() {
        var root = node(10, NodeState.BLOCKED, Reason.NONE, List.of(input(99)));
        var details = new MonitorDependencyDetails(snapshot(List.of(root)));
        assertTrue(details.trace(10).incomplete());
        assertTrue(details.trace(10).causes().isEmpty());
        assertTrue(details.rows(10).stream().noneMatch(row -> row.targetNodeId() >= 0));
        var many = IntStream.range(0, 20).mapToObj(MonitorDependencyDetailsTest::input).toList();
        var limited = node(11, NodeState.BLOCKED, Reason.NONE, many);
        assertEquals(CraftProgressSnapshot.MAX_WAITING_INPUTS, limited.waitingInputs().size());
        assertTrue(limited.waitingInputsTruncated());
    }

    @Test void nativeReceiptDoesNotTurnAnUnfinishedOrUnknownNodeIntoCompletion() {
        var receiving = new NodeProgress(1, NodeState.RUNNING, PatternLeaf.NODE_KIND.toString(), PatternLeaf.MOD_TYPE,
                new ItemStack(Items.IRON_INGOT, 8), 0, 1, 1, "", Reason.NONE,
                CraftFailureUserReason.encode(Component.translatable("rsi.monitor.native.wait_delivery", 8, 8), ""), false);
        var entry = MonitorStepEntry.forRsi(snapshot(List.of(receiving))).get(0);
        assertEquals("rsi.monitor.native.wait_delivery",
                assertInstanceOf(TranslatableContents.class, entry.counts().getContents()).getKey());
        assertEquals("rsi.batch.mod.native_pattern",
                assertInstanceOf(TranslatableContents.class, entry.machine().getContents()).getKey());
        assertEquals(0.0, entry.completedFraction(), "实收数量不能提前替代节点完成");
        assertTrue(entry.active());
        var unknown = new NodeProgress(2, NodeState.FAILED, PatternLeaf.NODE_KIND.toString(), PatternLeaf.MOD_TYPE,
                new ItemStack(Items.IRON_INGOT, 8), 0, 1, 0, "", Reason.UNKNOWN,
                CraftFailureUserReason.encode(Component.translatable("rsi.monitor.native.unknown", 3, 8), "写盘失败"), false);
        var failed = MonitorStepEntry.forRsi(snapshot(List.of(unknown))).get(0);
        assertEquals("rsi.monitor.native.unknown",
                assertInstanceOf(TranslatableContents.class, failed.counts().getContents()).getKey());
        assertEquals(0.0, failed.completedFraction());
        assertTrue(failed.tooltip().stream().anyMatch(row -> row.getString().contains("写盘失败")));
        var details = new MonitorDependencyDetails(snapshot(List.of(unknown)));
        assertTrue(details.rows(2).stream().anyMatch(row -> row.detail().getString().contains("写盘失败")));
        var settled = new NodeProgress(3, NodeState.SUCCEEDED, PatternLeaf.NODE_KIND.toString(), PatternLeaf.MOD_TYPE,
                new ItemStack(Items.IRON_INGOT, 8), 1, 1, 0, "", Reason.NONE,
                CraftFailureUserReason.encode(Component.translatable("rsi.monitor.native.received", 8, 8), ""), false);
        assertEquals(1.0, MonitorStepEntry.forRsi(snapshot(List.of(settled))).get(0).completedFraction());
    }

    @Test void statusChangesKeepStepOrder() {
        var first = MonitorStepEntry.filter(MonitorStepEntry.forRsi(snapshot(List.of(
                node(1, NodeState.READY, Reason.NO_BOUND_MACHINE, List.of()),
                node(2, NodeState.RUNNING, Reason.NONE, List.of())))), "", false);
        var second = MonitorStepEntry.filter(MonitorStepEntry.forRsi(snapshot(List.of(
                node(1, NodeState.RUNNING, Reason.NONE, List.of()),
                node(2, NodeState.READY, Reason.NO_BOUND_MACHINE, List.of())))), "", false);
        assertEquals(List.of("node:1", "node:2"), MonitorStepEntry.stabilize(first, second).stream().map(MonitorStepEntry::key).toList());
    }

    static WaitingInput input(int producer) { return new WaitingInput(new ItemStack(Items.COPPER_INGOT), 8, producer); }
    static NodeProgress node(int id, NodeState state, Reason reason, List<WaitingInput> inputs) {
        return new NodeProgress(id, state, "test:step_" + id, "vanilla_furnace", new ItemStack(Items.IRON_INGOT),
                0, 10, state == NodeState.RUNNING ? 1 : 0, "overworld@1,2,3", reason, "", false,
                inputs, false, MachineCycleProgress.UNKNOWN);
    }
    static CraftProgressSnapshot snapshot(List<NodeProgress> nodes) {
        return new CraftProgressSnapshot(UUID.randomUUID(), 1, CraftProgressSnapshot.Result.RUNNING,
                Reason.NONE, 0, nodes.size(), 1, null, nodes);
    }

    private static NodeProgress machineNode(int id, String location) {
        return new NodeProgress(id, NodeState.RUNNING, "test:step_" + id, "vanilla_furnace",
                new ItemStack(Items.IRON_INGOT), 0, 10, 1, location, Reason.NONE, "", false);
    }
}
