package com.huanghuang.rsintegration.crafting.progress.snapshot;

import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 将报告和日志摘录导出到当前游戏实例的报告目录。 */
public final class CraftFailureReportExporter {
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private CraftFailureReportExporter() {}

    public static Path directory(Path gameDirectory) {
        return gameDirectory.toAbsolutePath().normalize().resolve("rs_integration").resolve("reports");
    }

    public static Path export(Path gameDirectory, UUID craftId, List<Component> report) throws IOException {
        return write(gameDirectory, craftId, ".txt",
                file -> Files.writeString(file, CraftFailureReport.plainText(report), StandardCharsets.UTF_8));
    }

    public record BundleLabels(String title, String missing, String remote, String task,
                        String preview, String nearby, String limited, String unreadable) {}

    public record Bundle(Path file, boolean hasLogs) {}

    public static Bundle exportBundle(Path gameDirectory, UUID craftId, String report, ZonedDateTime receivedAt,
                               String fallbackRecipe, String failureDetail, BundleLabels labels, boolean remote)
            throws IOException {
        var evidence = CraftFailureLogExcerpt.collect(gameDirectory.resolve("logs"), craftId, receivedAt,
                fallbackRecipe, failureDetail);
        boolean hasLogs = evidence.stream().anyMatch(source -> !source.taskLines().isEmpty()
                || !source.linkedPreview().isEmpty() || !source.nearbyPreview().isEmpty());
        var lines = new ArrayList<String>();
        lines.add(labels.title());
        if (remote) lines.add(labels.remote());
        if (!hasLogs) lines.add(labels.missing());
        for (var source : evidence) {
            if (source.limited()) lines.add(source.source() + " — " + labels.limited());
            if (source.unreadable()) lines.add(source.source() + " — " + labels.unreadable());
        }
        // 预算不足时，优先保留任务本身和有请求 ID 的预览。
        var seen = new LinkedHashSet<String>();
        for (var source : evidence) section(lines, seen, source.source(), labels.task(), source.taskLines());
        for (var source : evidence) section(lines, seen, source.source(), labels.preview(), source.linkedPreview());
        for (var source : evidence) section(lines, seen, source.source(), labels.nearby(), source.nearbyPreview());
        String excerpt = boundedExcerpt(lines, labels.limited());
        Path file = write(gameDirectory, craftId, ".zip", temp -> {
            try (var zip = new ZipOutputStream(Files.newOutputStream(temp), StandardCharsets.UTF_8)) {
                addEntry(zip, "report.txt", report);
                addEntry(zip, "log-excerpt.txt", excerpt);
            }
        });
        return new Bundle(file, hasLogs);
    }

    private static void section(List<String> lines, LinkedHashSet<String> seen, String source,
                                String label, List<String> candidates) {
        var rows = candidates.stream().filter(seen::add).toList();
        if (rows.isEmpty()) return;
        lines.add("");
        lines.add("[" + source + "] " + label);
        lines.addAll(rows);
    }

    private static String boundedExcerpt(List<String> lines, String limited) {
        var result = new StringBuilder();
        int remaining = CraftFailureLogExcerpt.MAX_BYTES - limited.getBytes(StandardCharsets.UTF_8).length - 1;
        for (String line : lines) {
            remaining -= line.getBytes(StandardCharsets.UTF_8).length + 1;
            if (remaining < 0) return result.append(limited).append('\n').toString();
            result.append(line).append('\n');
        }
        return result.toString();
    }

    private static void addEntry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    @FunctionalInterface
    private interface ExportWriter { void write(Path file) throws IOException; }

    private static Path write(Path gameDirectory, UUID craftId, String extension, ExportWriter writer) throws IOException {
        Path directory = directory(gameDirectory);
        Files.createDirectories(directory);
        String prefix = "craft-failure-" + LocalDateTime.now().format(TIMESTAMP)
                + "-" + craftId.toString().substring(0, 8) + "-";
        Path file = Files.createTempFile(directory, prefix, extension);
        try {
            writer.write(file);
            return file;
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException | RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }
}
