package com.huanghuang.rsintegration.crafting.progress;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.crafting.CraftFailureCode;
import com.huanghuang.rsintegration.crafting.batch.CraftProgressPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStartedPacket;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot.*;
import static org.junit.jupiter.api.Assertions.*;

class CraftFailureDiagnosticsTest extends BootstrapTest {
    @AfterEach
    void clearTracker() { CraftProgressTracker.clear(); }

    @Test
    void internalFailureCodesProjectWithoutInspectingExceptionText() {
        assertEquals(Reason.OUTPUT_MISSING,
                CraftFailureCode.OUTPUT_MISSING.progressReason());
        assertEquals(Reason.TIMEOUT, CraftFailureCode.TIMEOUT.progressReason());
        assertEquals(Reason.MATERIAL_EXTRACTION_FAILED,
                CraftFailureCode.MATERIAL_EXTRACTION_FAILED.progressReason());
        assertEquals(Reason.NETWORK_UNAVAILABLE,
                CraftFailureCode.NETWORK_UNAVAILABLE.progressReason());
        assertEquals(Reason.START_REJECTED,
                CraftFailureCode.START_REJECTED.progressReason());
        assertEquals(Reason.UNKNOWN, CraftFailureCode.UNKNOWN.progressReason());
        assertTrue(CraftFailureCode.WAITING_MATERIALS.retryable());
        assertFalse(CraftFailureCode.OUTPUT_MISSING.retryable());
    }

    @Test
    void reportIncludesStepMachineAndOriginalEvidenceButNotItemNbt() {
        ItemStack target = new ItemStack(Items.DIAMOND);
        target.getOrCreateTag().putString("private_inventory_data", "must_not_export");
        var node = new NodeProgress(3, NodeState.FAILED, "test:upgrade", "ironsspellbooks",
                target, 1, 2, 0, "minecraft:overworld@1, 2, 3", Reason.START_REJECTED,
                "machine rejected ink", false);
        List<Component> lines = CraftFailureReport.lines(failed(List.of(node)), target, "1.4.2");
        assertTrue(lines.stream().anyMatch(line -> key(line).equals("rsi.diagnostic.attach_logs")));
        String serialized = lines.stream().map(Component.Serializer::toJson)
                .collect(java.util.stream.Collectors.joining("\n"));
        assertTrue(serialized.contains("test:upgrade"));
        assertTrue(serialized.contains("minecraft:overworld@1, 2, 3"));
        assertTrue(serialized.contains("machine rejected ink"));
        assertFalse(serialized.contains("private_inventory_data"));
        assertFalse(serialized.contains("must_not_export"));
    }

    @Test
    void chineseReportPutsTheOutcomeAndAdviceBeforeTheBatchEvidence() throws Exception {
        String detail = "test:compress_copper: " + new BatchMaterialDiagnostic(
                Integer.MAX_VALUE, 238_609_294L, "minecraft:copper_block").technicalDetail();
        var node = new NodeProgress(0, NodeState.FAILED, "test:compress_copper", "generic",
                new ItemStack(Items.RAW_COPPER_BLOCK), 0, Integer.MAX_VALUE, 0, "",
                Reason.WAITING_MATERIALS, detail, false);
        var snapshot = new CraftProgressSnapshot(UUID.randomUUID(), TERMINAL_SEQUENCE, Result.FAILED,
                Reason.WAITING_MATERIALS, 0, 14, 0, "Graph step 1 failed: " + detail, List.of(node),
                new CraftOutputProgress(0, 258), new CraftProgressTiming(300, 270));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        List<Component> report;
        try {
            new CraftProgressPacket(snapshot).encode(buffer);
            report = CraftFailureReport.lines(CraftProgressPacket.decode(buffer).snapshot(),
                    new ItemStack(Items.COPPER_BLOCK), "1.6.2");
        } finally {
            buffer.release();
        }

        var checks = report.stream().filter(line -> key(line).equals("rsi.diagnostic.batch_material_check")).toList();
        assertEquals(1, checks.size());
        assertArrayEquals(new Object[]{"2,147,483,647", "238,609,294"},
                ((TranslatableContents) checks.get(0).getContents()).getArgs());
        assertTrue(report.stream().anyMatch(line -> key(line).equals("rsi.diagnostic.batch_material_candidate")));
        var progress = report.stream().filter(line -> key(line).equals("rsi.diagnostic.output_progress"))
                .findFirst().orElseThrow();
        assertArrayEquals(new Object[]{"0", "258"}, ((TranslatableContents) progress.getContents()).getArgs());
        assertTrue(report.stream().anyMatch(line -> key(line).equals("rsi.diagnostic.timing")));
        assertFalse(report.stream().anyMatch(line -> key(line).equals("rsi.diagnostic.machine_unknown")));
        assertFalse(report.stream().anyMatch(line -> key(line).equals("rsi.diagnostic.technical")));

        var language = JsonParser.parseString(Files.readString(Path.of(
                "src/main/resources/assets/rs_integration/lang/zh_cn.json"))).getAsJsonObject();
        String rendered = report.stream().map(line -> render(line, language)).collect(Collectors.joining("\n"));
        int outcome = rendered.indexOf("结果：合成失败");
        int requested = rendered.indexOf("已记录产出：0 / 258 个");
        int failure = rendered.indexOf("失败位置：第 1 步");
        int advice = rendered.indexOf("接下来怎么做");
        int evidence = rendered.indexOf("本批计划执行：2,147,483,647 次");
        int technicalId = rendered.indexOf("test:compress_copper");
        assertTrue(outcome >= 0 && outcome < requested && requested < failure && failure < advice
                && advice < evidence && evidence < technicalId, rendered);
        assertTrue(rendered.contains("系统判断最多可执行：238,609,294 次"), rendered);
        assertTrue(rendered.contains("minecraft:copper_block"), rendered);
        assertFalse(rendered.contains("失败=1"), rendered);
    }

    @Test
    void historicServerRecordsYieldSpecificChineseFindingsWithoutChangingTheOriginalCode() throws Exception {
        var language = JsonParser.parseString(Files.readString(Path.of(
                "src/main/resources/assets/rs_integration/lang/zh_cn.json"))).getAsJsonObject();
        record Case(Reason code, String detail, String finding, String furtherText) {}
        var examples = List.of(
                new Case(Reason.CONTRACT_INCOMPATIBLE, "No bound machine matches minecraft:smooth_quartz",
                        "没有找到可用于此配方的已绑定机器", "绑定支持该配方的机器"),
                new Case(Reason.UNKNOWN, "Plain Mana Pool recipes require a direct Mana Pool binding",
                        "这个配方需要直接绑定魔力池", "为这个配方直接绑定魔力池"),
                new Case(Reason.START_REJECTED, "delegate rejected graph dispatch after start attempt: delegate=ExternalIntegrationBatchDelegate recipe=farmersdelight:cooking/mushroom_rice",
                        "服务端尝试启动这一步，但未能确认启动成功", "手动运行报告里的同一配方"),
                new Case(Reason.CONTRACT_INCOMPATIBLE, "integration_machine_preparation_failed",
                        "启动前的机器准备失败", "无法定位具体准备条件"),
                new Case(Reason.UNKNOWN, "worker start failed at BlockPos{x=-17, y=-60, z=5}: RSI Integration custom operation identity is missing",
                        "集成接口缺少本次加工的识别信息", "交给整合包或模组维护者"),
                new Case(Reason.UNKNOWN, "Vanilla batch deferred without progress: minecraft:netherite_upgrade_smithing_template: requested=1024 available=2",
                        "批量执行未推进", "本批计划执行：1,024 次；当时算出的可执行次数：2 次"),
                new Case(Reason.UNKNOWN, "Commit failed after vanilla batch",
                        "批量处理后，材料扣除未能确认", "不能据此判断材料丢失"));
        for (var sample : examples) {
            var node = new NodeProgress(0, NodeState.FAILED, "test:recipe", "test",
                    ItemStack.EMPTY, 0, 1, 0, "", sample.code(), sample.detail(), false);
            var snapshot = new CraftProgressSnapshot(UUID.randomUUID(), TERMINAL_SEQUENCE, Result.FAILED,
                    sample.code(), 0, 1, 0, "Graph node 0 failed: " + sample.detail(), List.of(node));
            String report = CraftFailureReport.lines(snapshot, ItemStack.EMPTY, "1.5.1").stream()
                    .map(line -> render(line, language)).collect(Collectors.joining("\n"));
            assertTrue(report.contains("报告结论：" + sample.finding()), report);
            assertTrue(report.contains(sample.furtherText()), report);
            assertTrue(report.contains("诊断代码：" + sample.code()), report);
            assertEquals(1, report.split(Pattern.quote(sample.detail()), -1).length - 1, report);
        }
    }

    @Test
    void reportPrioritizesFailedNodesAndLimitsLongTaskDetails() {
        List<NodeProgress> nodes = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            nodes.add(new NodeProgress(i, NodeState.BLOCKED, "test:blocked_" + i, "generic",
                    ItemStack.EMPTY, 0, 1, 0, "", Reason.WAITING_MATERIALS, "waiting", false));
        }
        nodes.add(new NodeProgress(100, NodeState.FAILED, "test:root_failure", "generic",
                ItemStack.EMPTY, 0, 1, 0, "", Reason.OUTPUT_MISSING, "missing output", false));
        List<Component> lines = CraftFailureReport.lines(failed(nodes), ItemStack.EMPTY, "1.4.2");
        var steps = lines.stream().filter(line -> key(line).equals("rsi.diagnostic.step")).toList();
        assertEquals(CraftFailureReport.MAX_REPORT_NODES, steps.size());
        assertEquals(101, ((TranslatableContents) steps.get(0).getContents()).getArgs()[0]);
        assertTrue(lines.stream().anyMatch(line -> key(line).equals("rsi.diagnostic.omitted")));
    }

    @Test
    void unknownStepIsExplicitAndDoesNotInventMachinePosition() {
        List<Component> lines = CraftFailureReport.lines(failed(List.of()), ItemStack.EMPTY, "1.4.2");
        assertTrue(lines.stream().anyMatch(line -> key(line).equals("rsi.diagnostic.no_step")));
        assertFalse(lines.stream().anyMatch(line -> key(line).equals("rsi.diagnostic.machine")));
    }

    @Test
    void failedTaskSummaryDoesNotClaimItIsStillWaitingForMachineResponse() {
        assertEquals("rsi.progress.reason.failed_unspecified",
                key(CraftProgressOverlay.detail(failed(List.of()))));
        var node = new NodeProgress(0, NodeState.FAILED, "test:failure", "generic", ItemStack.EMPTY,
                0, 1, 0, "", Reason.OUTPUT_MISSING, "missing output", false);
        assertEquals(Reason.OUTPUT_MISSING.translationKey(),
                key(CraftProgressOverlay.detail(failed(List.of(node)))));
    }

    @Test
    void oversizedFailureDetailsStillRoundTripThroughProgressPacket() {
        String oversized = "x".repeat(1011) + "\uD83D\uDE00".repeat(600);
        var node = new NodeProgress(0, NodeState.FAILED, "test:failure", "generic", ItemStack.EMPTY,
                0, 1, 0, "", Reason.UNKNOWN, oversized, false);
        var snapshot = new CraftProgressSnapshot(UUID.randomUUID(), TERMINAL_SEQUENCE, Result.FAILED,
                Reason.UNKNOWN, 0, 1, 0, oversized, List.of(node));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            new CraftProgressPacket(snapshot).encode(buffer);
            var decoded = CraftProgressPacket.decode(buffer).snapshot();
            assertTrue(decoded.technicalDetail().length() <= MAX_TECHNICAL_DETAIL_LENGTH);
            assertTrue(decoded.technicalDetail().endsWith(" [truncated]"));
            assertEquals(snapshot.technicalDetail(), decoded.technicalDetail());
            assertEquals(node.technicalDetail(), decoded.nodes().get(0).technicalDetail());
            assertFalse(decoded.technicalDetail().contains("\uFFFD"));
        } finally {
            buffer.release();
        }
    }

    @Test
    void rawTextAndExportHaveBoundsAndDoNotInjectNewLines() {
        assertEquals("one two three", CraftFailureReport.safeText("one\ntwo\tthree"));
        assertEquals(1024, CraftFailureReport.safeText("x".repeat(2000)).length());
        assertFalse(CraftFailureReport.safeText("a\u202Eb").contains("\u202E"));
        String text = CraftFailureReport.plainText(List.of(Component.literal("x".repeat(100_000))));
        assertEquals(CraftFailureReport.MAX_REPORT_CHARS, text.length());
        assertTrue(text.contains("rsi.diagnostic.truncated"));
    }

    @Test
    void historyKeepsOnlyEightFailuresAndCopiesTargets() {
        CraftFailureHistory history = new CraftFailureHistory();
        ItemStack target = new ItemStack(Items.DIAMOND, 4);
        CraftProgressSnapshot oldest = failed(List.of());
        history.record(oldest, target);
        target.setCount(1);
        assertEquals(4, history.target(oldest.craftId()).getCount());
        ItemStack exported = history.target(oldest.craftId());
        exported.setCount(2);
        assertEquals(4, history.target(oldest.craftId()).getCount());
        for (int i = 0; i < 8; i++) history.record(failed(List.of()), target);
        assertEquals(8, history.snapshots().size());
        assertTrue(history.target(oldest.craftId()).isEmpty());
        history.record(new CraftProgressSnapshot(UUID.randomUUID(), TERMINAL_SEQUENCE,
                Result.SUCCEEDED, Reason.NONE, 1, 1, 0, null), target);
        assertEquals(8, history.snapshots().size());
    }

    @Test
    void terminalHistorySurvivesAuthoritativeActiveTaskSyncAndCanBeDismissed() {
        CraftProgressSnapshot failure = failed(List.of());
        CraftProgressTracker.onStarted(new CraftStartedPacket(failure.craftId(), 1, false,
                new ItemStack(Items.DIAMOND)));
        CraftProgressTracker.onProgress(failure);
        CraftProgressTracker.retainOnly(List.of());
        assertTrue(CraftProgressTracker.snapshots().isEmpty());
        assertEquals(List.of(failure), List.copyOf(CraftProgressTracker.taskSnapshots()));
        assertEquals(Items.DIAMOND, CraftProgressTracker.target(failure.craftId()).getItem());
        CraftProgressTracker.dismissFailure(failure.craftId());
        assertTrue(CraftProgressTracker.taskSnapshots().isEmpty());
    }

    @Test
    void historyDoesNotKeepHudVisibleAfterLiveEntryIsRemovedAndClearsOnDisconnect() {
        CraftProgressSnapshot failure = failed(List.of());
        CraftProgressTracker.onProgress(failure);
        CraftProgressTracker.remove(failure.craftId());
        assertFalse(CraftProgressTracker.hasActive());
        assertEquals(1, CraftProgressTracker.taskSnapshots().size());
        CraftProgressTracker.clear();
        assertTrue(CraftProgressTracker.taskSnapshots().isEmpty());
    }

    @Test
    void dismissCannotRemoveRunningCrafts() {
        UUID id = UUID.randomUUID();
        CraftProgressTracker.onStarted(new CraftStartedPacket(id, 1, false));
        CraftProgressTracker.dismissFailure(id);
        assertNotNull(CraftProgressTracker.get(id));
    }

    @Test
    void everyAdviceCategoryHasBothTranslationsAndPreservesUncertainty() throws Exception {
        for (String locale : List.of("en_us", "zh_cn")) {
            var json = JsonParser.parseString(Files.readString(Path.of(
                    "src/main/resources/assets/rs_integration/lang/" + locale + ".json"))).getAsJsonObject();
            for (Reason reason : Reason.values()) assertTrue(json.has(CraftFailureReport.hintKey(reason)));
            assertTrue(json.has("rsi.diagnostic.machine_unknown"));
            assertTrue(json.has("rsi.diagnostic.no_step"));
            String logGuidance = json.get("rsi.diagnostic.attach_logs").getAsString();
            assertTrue(logGuidance.contains("ZIP"));
        }
        assertEquals("rsi.diagnostic.hint.timeout", CraftFailureReport.hintKey(Reason.TIMEOUT));
        assertEquals("rsi.diagnostic.hint.unknown", CraftFailureReport.hintKey(Reason.UNKNOWN));
    }

    private static CraftProgressSnapshot failed(List<NodeProgress> nodes) {
        return new CraftProgressSnapshot(UUID.randomUUID(), TERMINAL_SEQUENCE, Result.FAILED,
                Reason.UNKNOWN, 0, Math.max(1, nodes.size()), 0, "task aborted", nodes);
    }

    private static String key(Component line) {
        return line.getContents() instanceof TranslatableContents translated ? translated.getKey() : "";
    }

    private static String render(Component component, JsonObject language) {
        String key = key(component);
        if (!language.has(key)) return component.getString();
        var translated = (TranslatableContents) component.getContents();
        Object[] args = Arrays.stream(translated.getArgs())
                .map(arg -> arg instanceof Component nested ? render(nested, language) : arg).toArray();
        return language.get(key).getAsString().formatted(args);
    }
}
