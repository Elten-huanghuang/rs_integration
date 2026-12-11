package com.huanghuang.rsintegration.crafting.progress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureLogExcerpt;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureReport;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureReportExporter;

import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class CraftFailureReportExporterTest extends BootstrapTest {
    private static final UUID TASK = UUID.fromString("1e54104d-fee5-4a2f-8269-a62c6f942ddb");
    private static final String RECIPE = "allthecompressed:compress/copper_block_9x";
    private static final ZonedDateTime RECEIPT = ZonedDateTime.parse("2026-12-04T12:42:47.855+08:00");
    private static final CraftFailureReportExporter.BundleLabels LABELS = new CraftFailureReportExporter.BundleLabels(
            "摘录", "未找到", "无远程服务端日志", "任务 ID", "已确认预览", "候选记录", "部分记录省略", "读取不完整");
    @TempDir Path gameDirectory;

    @Test
    void exportsUtf8UnderTheSelectedGameInstanceAndReturnsAbsolutePath() throws Exception {
        List<Component> report = List.of(Component.literal("\u5408\u6210\u5931\u8d25"), Component.literal("test:recipe"));
        Path file = CraftFailureReportExporter.export(gameDirectory, UUID.randomUUID(), report);
        assertTrue(file.isAbsolute());
        assertEquals(gameDirectory.toAbsolutePath().resolve("rs_integration/reports"), file.getParent());
        assertTrue(file.getFileName().toString().endsWith(".txt"));
        assertEquals("\u5408\u6210\u5931\u8d25\ntest:recipe", Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void repeatedExportsDoNotOverwriteEarlierReports() throws Exception {
        UUID craftId = UUID.randomUUID();
        Path first = CraftFailureReportExporter.export(gameDirectory, craftId, List.of(Component.literal("first")));
        Path second = CraftFailureReportExporter.export(gameDirectory, craftId, List.of(Component.literal("second")));
        assertNotEquals(first, second);
        assertEquals("first", Files.readString(first));
        assertEquals("second", Files.readString(second));
        assertTrue(first.getFileName().toString().contains(craftId.toString().substring(0, 8)));
    }

    @Test
    void directoryFailureIsExplicitAndLeavesExistingFilesUntouched() throws Exception {
        Path blocker = gameDirectory.resolve("rs_integration");
        Files.writeString(blocker, "existing file");
        assertThrows(IOException.class, () -> CraftFailureReportExporter.export(gameDirectory,
                UUID.randomUUID(), List.of(Component.literal("report"))));
        assertEquals("existing file", Files.readString(blocker));
    }

    @Test
    void locationLookupDoesNotCreateDirectoriesBeforeExport() {
        Path directory = CraftFailureReportExporter.directory(gameDirectory.resolve("unused/.."));
        assertEquals(gameDirectory.toAbsolutePath().resolve("rs_integration/reports"), directory);
        assertFalse(Files.exists(directory));
    }

    @Test
    void oversizedUnicodeReportExportsWithoutSplittingSurrogatePairs() throws Exception {
        List<Component> report = List.of(Component.literal("\uD83D\uDE00".repeat(70_000)));
        Path file = CraftFailureReportExporter.export(gameDirectory, UUID.randomUUID(), report);
        String contents = Files.readString(file, StandardCharsets.UTF_8);
        assertEquals(CraftFailureReport.plainText(report), contents);
        assertTrue(contents.length() <= CraftFailureReport.MAX_REPORT_CHARS);
        assertFalse(contents.contains("\uFFFD"));
        assertTrue(contents.contains("rsi.diagnostic.truncated"));
    }

    @Test
    void bundleKeepsConfirmedPreviewAndTaskFailureWithoutCopyingCompleteLogs() throws Exception {
        Path logs = Files.createDirectories(gameDirectory.resolve("logs"));
        String submit = row("12:42:47.424", "[RSI-Diagnostic] craft=" + TASK + " stage=submit recipe="
                + RECIPE + " previewRequest=61");
        Files.writeString(logs.resolve("latest.log"), submit);
        Files.writeString(logs.resolve("debug.log"), """
                [12:42:12] [main/INFO] [launcher/]: --accessToken SECRET
                """ + row("12:42:29.000", "[PlanTree] recipe=" + RECIPE + " previewRequest=60 rebuild")
                + "- unrelated x1 (77777/1)\n"
                + row("12:42:31.223", "[PlanTree] recipe=" + RECIPE + " previewRequest=61 rebuild")
                + "- 铜块 x99954486162 [leaf] (100000000000/99954486162)\n"
                + submit + row("12:42:47.796", "[1e54104d] Stable batch insufficient availableCrafts=238609294")
                + row("12:42:47.799", "[01a8369f] unrelated concurrent task")
                + row("12:42:47.850", "[RSI-progress] craft=" + TASK + " result=FAILED"));

        var bundle = CraftFailureReportExporter.exportBundle(gameDirectory, TASK, "合成失败", RECEIPT,
                RECIPE, "", LABELS, false);
        assertTrue(bundle.hasLogs());
        assertTrue(bundle.file().getFileName().toString().endsWith(".zip"));
        try (var zip = new ZipFile(bundle.file().toFile())) {
            assertEquals(List.of("report.txt", "log-excerpt.txt"), zip.stream().map(entry -> entry.getName()).toList());
            assertEquals("合成失败", contents(zip, "report.txt"));
            String excerpt = contents(zip, "log-excerpt.txt");
            assertTrue(excerpt.contains("已确认预览"));
            assertTrue(excerpt.contains("铜块 x99954486162 [leaf] (100000000000/99954486162)"));
            assertTrue(excerpt.contains("availableCrafts=238609294"));
            assertEquals(1, excerpt.split("stage=submit", -1).length - 1);
            assertFalse(excerpt.contains("SECRET"));
            assertFalse(excerpt.contains("77777"));
            assertFalse(excerpt.contains("concurrent task"));
        }
    }

    @Test
    void legacyCopperRecordsAreMarkedAsCandidatesAndPlayerInformationIsRemoved() throws Exception {
        Path logs = Files.createDirectories(gameDirectory.resolve("logs"));
        String detail = "Graph node 0 failed: synchronous vanilla execution failed before producing outputs";
        Files.writeString(logs.resolve("debug.log"),
                row("12:42:31.220", "[RSI-PlanPkt] openScreen UPDATE: refreshing plan for " + RECIPE)
                        + row("12:42:31.223", "") + "[PlanTree] rebuild firstBuild=false\n"
                        + "- 铜块 x99954486162 [leaf] (100000000000/99954486162)\n"
                        + row("12:42:47.491", "[RSI-Craft] execution chain deferred craftId=" + TASK
                        + " recipe=" + RECIPE + " state=PENDING")
                        + row("12:42:47.796", "[ae5d1056] Stable batch insufficient availableCrafts=238609294")
                        + row("12:42:47.805", "[ae5d1056] Aborting chain (state=EXECUTING, policy=REFUND_AND_DELIVER)"
                        + " for TestPlayer: " + detail)
                        + row("12:42:47.850", "[RSI-progress] craft=" + TASK + " result=FAILED"));
        var bundle = CraftFailureReportExporter.exportBundle(gameDirectory, TASK, "报告", RECEIPT, RECIPE,
                detail, LABELS, false);
        try (var zip = new ZipFile(bundle.file().toFile())) {
            String excerpt = contents(zip, "log-excerpt.txt");
            assertTrue(excerpt.contains("候选记录"));
            assertTrue(excerpt.contains("100000000000/99954486162"));
            assertTrue(excerpt.contains("availableCrafts=238609294"));
            assertFalse(excerpt.contains("TestPlayer"));
        }
    }

    @Test
    void remoteBundleLinksTheConfirmedClientPreviewEvenAfterAWait() throws Exception {
        Path logs = Files.createDirectories(gameDirectory.resolve("logs"));
        Files.writeString(logs.resolve("debug.log"),
                row("12:30:31.223", "[PlanTree] recipe=" + RECIPE + " previewRequest=61 rebuild")
                        + "- 铜块 x99954486162 [leaf] (100000000000/99954486162)\n"
                        + row("12:42:45.000", "[PlanTree] recipe=" + RECIPE + " previewRequest=62 rebuild")
                        + "- other x1 (77777/1)\n");
        Files.writeString(logs.resolve("latest.log"), row("12:42:47.500",
                "[RSI-Diagnostic] craft=" + TASK + " stage=client-start previewRequest=61")
                + row("12:42:47.855", "[RSI-Diagnostic] craft=" + TASK + " stage=client-failure reason=TIMEOUT"));
        var bundle = CraftFailureReportExporter.exportBundle(gameDirectory, TASK, "报告", RECEIPT,
                "", "", LABELS, true);
        assertTrue(bundle.hasLogs());
        try (var zip = new ZipFile(bundle.file().toFile())) {
            String excerpt = contents(zip, "log-excerpt.txt");
            assertTrue(excerpt.contains("已确认预览"));
            assertTrue(excerpt.contains("100000000000/99954486162"));
            assertTrue(excerpt.contains("stage=client-failure reason=TIMEOUT"));
            assertFalse(excerpt.contains("77777"));
        }
    }

    @Test
    void remoteBundleStillContainsReportWhenNoLocalLogCanBeMatched() throws Exception {
        Path logs = Files.createDirectories(gameDirectory.resolve("logs"));
        Files.writeString(logs.resolve("latest.log"), row("12:42:47.796", "[1e54104d] unverified short ID"));
        var bundle = CraftFailureReportExporter.exportBundle(gameDirectory, TASK, "报告", RECEIPT,
                RECIPE, "", LABELS, true);
        assertFalse(bundle.hasLogs());
        try (var zip = new ZipFile(bundle.file().toFile())) {
            assertEquals("报告", contents(zip, "report.txt"));
            String excerpt = contents(zip, "log-excerpt.txt");
            assertTrue(excerpt.contains("未找到"));
            assertTrue(excerpt.contains("无远程服务端日志"));
            assertFalse(excerpt.contains("unverified short ID"));
        }
    }

    @Test
    void oversizedLogIsScannedFromTheEndAndKeepsFailureWithAnOmissionNotice() throws Exception {
        Path logs = Files.createDirectories(gameDirectory.resolve("logs"));
        var log = new StringBuilder("x".repeat((int) CraftFailureLogExcerpt.SCAN_BYTES_PER_FILE)).append('\n');
        log.append(row("12:42:30.000", "[RSI-Diagnostic] craft=" + TASK + " stage=submit recipe="
                + RECIPE + " previewRequest=0"));
        for (int i = 0; i < 100; i++) log.append(row("12:42:45.000", "[1e54104d] " + i + " 铜".repeat(700)));
        log.append(row("12:42:47.850", "[RSI-progress] craft=" + TASK + " result=FAILED"));
        Files.writeString(logs.resolve("debug.log"), log);

        var bundle = CraftFailureReportExporter.exportBundle(gameDirectory, TASK, "报告", RECEIPT,
                RECIPE, "", LABELS, false);
        try (var zip = new ZipFile(bundle.file().toFile())) {
            String excerpt = contents(zip, "log-excerpt.txt");
            assertTrue(zip.getEntry("log-excerpt.txt").getSize() <= CraftFailureLogExcerpt.MAX_BYTES);
            assertTrue(excerpt.contains("部分记录省略"));
            assertTrue(excerpt.contains("stage=submit"));
            assertTrue(excerpt.contains("result=FAILED"));
        }
    }

    private static String row(String time, String message) {
        return "[" + time + "] [Server thread/DEBUG] [RS Integration/]: " + message + "\n";
    }

    private static String contents(ZipFile zip, String entry) throws IOException {
        try (var input = zip.getInputStream(zip.getEntry(entry))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void exportActionsHaveTranslationsInBothLanguages() throws Exception {
        for (String locale : List.of("en_us", "zh_cn")) {
            var translations = JsonParser.parseString(Files.readString(Path.of(
                    "src/main/resources/assets/rs_integration/lang/" + locale + ".json"))).getAsJsonObject();
            for (String suffix : List.of("export", "export_directory", "export_success", "export_failure", "open_directory",
                    "export_collecting", "export_no_logs", "bundle.title", "bundle.missing", "bundle.remote",
                    "bundle.task", "bundle.preview", "bundle.nearby", "bundle.limited", "bundle.unreadable")) {
                assertTrue(translations.has("rsi.diagnostic." + suffix));
            }
        }
    }
}
