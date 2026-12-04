package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.util.SharedText;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot.Reason;

import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/** 从服务端快照整理报告，不读取玩家背包或网络库存。 */
@OnlyIn(Dist.CLIENT)
public final class CraftFailureReport {
    public static final int MAX_REPORT_NODES = 32;
    public static final int MAX_REPORT_CHARS = 65_536;

    private CraftFailureReport() {}

    public static List<Component> lines(CraftProgressSnapshot snapshot, ItemStack target, String version) {
        return lines(snapshot, target, CraftFailureContext.unknown(version), false);
    }

    public static List<Component> lines(CraftProgressSnapshot snapshot, ItemStack target,
                                        CraftFailureContext context, boolean detailed) {
        List<Component> lines = new ArrayList<>();
        List<NodeProgress> nodes = snapshot.nodes().stream()
                .filter(node -> node.state() == NodeState.FAILED || node.reason() != Reason.NONE)
                .sorted(Comparator.comparingInt((NodeProgress node) -> node.state() == NodeState.FAILED ? 0 : 1)
                        .thenComparingInt(NodeProgress::nodeId))
                .toList();
        NodeProgress firstFailure = !nodes.isEmpty() && nodes.get(0).state() == NodeState.FAILED ? nodes.get(0) : null;
        Reason headlineReason = snapshot.reason();
        if ((headlineReason == Reason.NONE || headlineReason == Reason.UNKNOWN) && firstFailure != null) {
            headlineReason = firstFailure.reason();
        }
        var taskFinding = FailureReportFinding.from(snapshot.technicalDetail());
        var stepFinding = firstFailure == null ? null : FailureReportFinding.from(firstFailure.technicalDetail());
        var headlineFinding = stepFinding != null ? stepFinding : taskFinding;

        lines.add(Component.translatable("rsi.diagnostic.title").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        section(lines, "server_snapshot");
        lines.add(Component.translatable("rsi.diagnostic.status", translatedEnum("rsi.progress.status", snapshot.result()))
                .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        lines.add(field("target", itemName(target)));
        if (snapshot.outputProgress().known()) {
            lines.add(Component.translatable("rsi.diagnostic.output_progress",
                    count(snapshot.outputProgress().completed()), count(snapshot.outputProgress().total())));
        } else {
            lines.add(Component.translatable("rsi.diagnostic.output_unknown"));
        }
        if (firstFailure != null) {
            lines.add(Component.translatable("rsi.diagnostic.failure_location", firstFailure.nodeId() + 1,
                    itemName(firstFailure.displayOutput())));
        }
        lines.add(Component.translatable("rsi.diagnostic.reason", Component.translatable(
                headlineFinding == null ? reasonKey(headlineReason) : headlineFinding.key())));
        section(lines, "check");
        lines.add(Component.translatable(headlineFinding == null ? hintKey(headlineReason) : headlineFinding.hint())
                .withStyle(ChatFormatting.YELLOW));

        boolean taskDetailAtStep = nodes.stream().limit(MAX_REPORT_NODES).anyMatch(node -> repeatsTask(snapshot, node));
        section(lines, "section.steps");
        if (firstFailure == null) lines.add(Component.translatable("rsi.diagnostic.no_step").withStyle(ChatFormatting.GRAY));
        if (!taskDetailAtStep) addEvidence(lines, snapshot.reason(), snapshot.technicalDetail());
        for (var node : nodes.stream().limit(MAX_REPORT_NODES).toList()) {
            lines.add(Component.empty());
            ItemStack output = node.displayOutput();
            lines.add(Component.translatable("rsi.diagnostic.step", node.nodeId() + 1,
                    itemName(output), translatedEnum("rsi.diagnostic.step_state", node.state()))
                    .withStyle(node.state() == NodeState.FAILED ? ChatFormatting.RED : ChatFormatting.YELLOW, ChatFormatting.BOLD));
            if (node.totalOperations() > 0) {
                lines.add(Component.translatable("rsi.diagnostic.step_progress",
                        count(node.completedOperations()), count(node.totalOperations())));
            }
            var nodeFinding = node == firstFailure ? stepFinding : FailureReportFinding.from(node.technicalDetail());
            if (nodeFinding != null && nodeFinding != headlineFinding) {
                lines.add(Component.translatable("rsi.diagnostic.reason", Component.translatable(nodeFinding.key())));
            } else if (nodeFinding == null && node.reason() != Reason.NONE && node.reason() != headlineReason) {
                lines.add(Component.translatable("rsi.diagnostic.reason", Component.translatable(reasonKey(node.reason()))));
            }
            addEvidence(lines, node.reason(), node.technicalDetail());
            lines.add(field("recipe", node.recipeId()));
            boolean generic = "generic".equals(node.modTypeId());
            if (generic) lines.add(Component.translatable("rsi.diagnostic.integration_generic"));
            else if (!node.modTypeId().isBlank()) lines.add(field("integration", node.modTypeId()));
            if (!output.isEmpty()) lines.add(item("output_item", output));
            if (node.runningOperations() > 0 || node.draining()) {
                lines.add(Component.translatable("rsi.diagnostic.node_activity", count(node.runningOperations()),
                        Component.translatable(node.draining() ? "rsi.diagnostic.yes" : "rsi.diagnostic.no")));
            }
            if (!node.machineLabel().isEmpty()) {
                lines.add(field("machine", node.machineLabel()));
            } else if (!generic && !node.modTypeId().isBlank()) {
                lines.add(Component.translatable("rsi.diagnostic.machine_unknown").withStyle(ChatFormatting.GRAY));
            }
            for (var input : node.waitingInputs()) {
                var material = input.material();
                Component source = input.producerNodeId() < 0
                        ? Component.translatable("rsi.diagnostic.input_external")
                        : Component.translatable("rsi.diagnostic.input_step", input.producerNodeId() + 1);
                lines.add(Component.translatable("rsi.diagnostic.waiting_input",
                        itemName(material), count(input.quantity()), source,
                        BuiltInRegistries.ITEM.getKey(material.getItem()).toString()));
            }
            if (node.waitingInputsTruncated()) {
                lines.add(Component.translatable("rsi.diagnostic.waiting_inputs_truncated"));
            }
        }
        if (nodes.size() > MAX_REPORT_NODES) {
            lines.add(Component.translatable("rsi.diagnostic.omitted", nodes.size() - MAX_REPORT_NODES)
                    .withStyle(ChatFormatting.YELLOW));
        }
        addStatistics(lines, snapshot);
        lines.add(Component.translatable("rsi.diagnostic.inputs_unknown").withStyle(ChatFormatting.GRAY));
        section(lines, "client_observations");
        lines.add(field("task", snapshot.craftId().toString()));
        if (snapshot.sequence() != CraftProgressSnapshot.TERMINAL_SEQUENCE) {
            lines.add(field("sequence", Integer.toString(snapshot.sequence())));
        }
        lines.add(Component.translatable("rsi.diagnostic.mode", switch (context.mode()) {
            case "graph" -> Component.translatable("rsi.diagnostic.mode_graph");
            case "flat" -> Component.translatable("rsi.diagnostic.mode_flat");
            default -> Component.translatable("rsi.diagnostic.unknown");
        }));
        lines.add(snapshot.timing().known()
                ? Component.translatable("rsi.diagnostic.timing", count(snapshot.timing().elapsedMillis()),
                count(snapshot.timing().sinceProgressMillis())).withStyle(ChatFormatting.GRAY)
                : Component.translatable("rsi.diagnostic.times_unknown").withStyle(ChatFormatting.GRAY));
        lines.add(field("received", context.receivedAt() == null ? unknown()
                : context.receivedAt().format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS XXX"))));
        if (!target.isEmpty()) lines.add(item("target_item", target));
        for (var version : context.clientVersions().entrySet()) {
            lines.add(Component.translatable("rsi.diagnostic.environment",
                    safeText(version.getKey()), "unknown".equals(version.getValue()) ? unknown() : safeText(version.getValue())));
        }
        lines.add(Component.translatable("rsi.diagnostic.environment_scope").withStyle(ChatFormatting.GRAY));
        section(lines, "section.feedback");
        lines.add(Component.translatable("rsi.diagnostic.attach_logs").withStyle(ChatFormatting.GRAY));
        if (detailed) addNbt(lines, target, nodes);
        return boundedLines(lines);
    }

    private static void addStatistics(List<Component> lines, CraftProgressSnapshot snapshot) {
        section(lines, "section.statistics");
        var states = new EnumMap<NodeState, Integer>(NodeState.class);
        long runningOperations = 0;
        int draining = 0;
        for (var node : snapshot.nodes()) {
            states.merge(node.state(), 1, Integer::sum);
            runningOperations += node.runningOperations();
            if (node.draining()) draining++;
        }
        lines.add(Component.translatable("rsi.diagnostic.completed_steps", count(snapshot.completedNodes()),
                count(snapshot.totalNodes())));
        if (!states.isEmpty()) {
            var stateList = Component.empty();
            states.forEach((state, amount) -> {
                if (!stateList.getSiblings().isEmpty()) stateList.append(" · ");
                stateList.append(Component.translatable("rsi.diagnostic.state_count",
                        translatedEnum("rsi.diagnostic.step_state", state), count(amount)));
            });
            lines.add(Component.translatable("rsi.diagnostic.states", stateList));
        }
        lines.add(Component.translatable("rsi.diagnostic.activity", count(snapshot.nodes().size()),
                count(snapshot.totalNodes()), count(runningOperations), count(draining)));
    }

    private static Component item(String key, ItemStack stack) {
        return Component.translatable("rsi.diagnostic." + key,
                stack.isEmpty() ? unknown() : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                Component.translatable(stack.isEmpty() ? "rsi.diagnostic.unknown"
                        : stack.hasTag() ? "rsi.diagnostic.nbt_present" : "rsi.diagnostic.nbt_absent"));
    }

    private static String itemName(ItemStack stack) {
        return stack.isEmpty() ? unknown() : safeText(stack.getHoverName().getString());
    }

    private static String materialName(String id) {
        var key = ResourceLocation.tryParse(id);
        return key == null ? id : BuiltInRegistries.ITEM.getOptional(key)
                .map(item -> itemName(new ItemStack(item))).orElse(id);
    }

    private static String count(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    private static Component translatedEnum(String prefix, Enum<?> value) {
        return Component.translatable(prefix + "." + value.name().toLowerCase(Locale.ROOT));
    }

    private static void addNbt(List<Component> lines, ItemStack target, List<CraftProgressSnapshot.NodeProgress> nodes) {
        section(lines, "section.nbt");
        lines.add(Component.translatable("rsi.diagnostic.nbt_scope").withStyle(ChatFormatting.GRAY));
        int entries = 0;
        int remaining = CraftFailureNbt.MAX_TOTAL_CHARS;
        for (int index = 0; index <= nodes.size(); index++) {
            ItemStack stack = index == 0 ? target : nodes.get(index - 1).displayOutput();
            if (!stack.hasTag()) continue;
            if (entries >= CraftFailureNbt.MAX_ENTRIES || remaining < CraftFailureNbt.TRUNCATED.length()) {
                lines.add(Component.translatable("rsi.diagnostic.nbt_omitted").withStyle(ChatFormatting.YELLOW));
                break;
            }
            String excerpt = CraftFailureNbt.excerpt(stack.getTag(), remaining);
            remaining -= excerpt.length();
            entries++;
            Component label = index == 0 ? Component.translatable("rsi.diagnostic.nbt_target")
                    : Component.translatable("rsi.diagnostic.nbt_step", nodes.get(index - 1).nodeId() + 1);
            lines.add(Component.empty());
            lines.add(Component.translatable("rsi.diagnostic.nbt_entry", label,
                    BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), excerpt)
                    .withStyle(ChatFormatting.GRAY));
        }
        if (entries == 0) lines.add(Component.translatable("rsi.diagnostic.nbt_none").withStyle(ChatFormatting.GRAY));
    }

    private static void section(List<Component> lines, String key) {
        lines.add(Component.empty());
        lines.add(Component.translatable("rsi.diagnostic." + key).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
    }

    private static List<Component> boundedLines(List<Component> lines) {
        List<Component> result = new ArrayList<>();
        int remaining = MAX_REPORT_CHARS - Component.translatable("rsi.diagnostic.truncated").getString().length() - 1;
        for (Component line : lines) {
            int length = line.getString().length() + 1;
            if (length > remaining) {
                result.add(Component.translatable("rsi.diagnostic.truncated").withStyle(ChatFormatting.YELLOW));
                break;
            }
            result.add(line);
            remaining -= length;
        }
        return List.copyOf(result);
    }

    private static String unknown() { return Component.translatable("rsi.diagnostic.unknown").getString(); }

    public static String plainText(List<Component> lines) {
        String text = lines.stream().map(line -> ChatFormatting.stripFormatting(line.getString()))
                .collect(Collectors.joining("\n"));
        if (text.length() <= MAX_REPORT_CHARS) return text;
        String suffix = "\n" + Component.translatable("rsi.diagnostic.truncated").getString();
        int end = MAX_REPORT_CHARS - suffix.length();
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + suffix;
    }

    private static boolean repeatsTask(CraftProgressSnapshot snapshot, NodeProgress node) {
        if (node.reason() != snapshot.reason()) return false;
        String detail = node.technicalDetail();
        return detail.equals(snapshot.technicalDetail())
                || ("Graph step " + (node.nodeId() + 1) + " failed: " + detail).equals(snapshot.technicalDetail())
                || ("Graph node " + node.nodeId() + " failed: " + detail).equals(snapshot.technicalDetail());
    }

    private static String reasonKey(Reason reason) {
        return switch (reason) {
            case WAITING_MATERIALS -> "rsi.diagnostic.material_availability";
            case MATERIAL_EXTRACTION_FAILED -> "rsi.diagnostic.material_preparation";
            case START_REJECTED -> "rsi.diagnostic.finding.launch_not_confirmed";
            case CONTRACT_INCOMPATIBLE -> "rsi.diagnostic.compatibility_unconfirmed";
            case INTERNAL_ERROR -> "rsi.diagnostic.execution_error";
            case NONE, UNKNOWN -> "rsi.progress.reason.failed_unspecified";
            default -> reason.translationKey();
        };
    }

    private static void addEvidence(List<Component> lines, Reason reason, String detail) {
        var materialCheck = reason == Reason.WAITING_MATERIALS
                ? BatchMaterialDiagnostic.read(detail) : Optional.<BatchMaterialDiagnostic>empty();
        if (materialCheck.isPresent()) {
            var check = materialCheck.get();
            lines.add(Component.translatable("rsi.diagnostic.batch_material_check",
                    count(check.requestedCrafts()), count(check.availableCrafts())));
            if (check.candidateIngredient() != null) {
                lines.add(Component.translatable("rsi.diagnostic.batch_material_candidate",
                        materialName(check.candidateIngredient()), check.candidateIngredient()));
            }
        } else {
            var legacyCounts = FailureReportFinding.legacyBatchCounts(detail);
            if (legacyCounts != null) {
                lines.add(Component.translatable("rsi.diagnostic.legacy_batch_counts",
                        count(legacyCounts.requestedCrafts()), count(legacyCounts.availableCrafts())));
            }
            if (detail != null && !detail.isBlank()) lines.add(field("technical", detail));
        }
        if (reason != Reason.NONE) lines.add(field("reason_code", reason.name()));
    }

    public static String hintKey(Reason reason) {
        String hint = switch (reason) {
            case WAITING_MATERIALS, MATERIAL_EXTRACTION_FAILED -> "materials";
            case MACHINE_BUSY, RESOURCE_CONFLICT, OPERATION_BUDGET -> "busy";
            case CHUNK_UNLOADED -> "chunk";
            case CONTRACT_INCOMPATIBLE -> "compatibility";
            case START_REJECTED -> "start_unconfirmed";
            case INPUT_CONFLICT -> "input";
            case OUTPUT_MISSING -> "output";
            case PRODUCTION_TARGET_UNMET -> "production_target";
            case TIMEOUT -> "timeout";
            case NETWORK_UNAVAILABLE -> "network";
            case NO_BOUND_MACHINE -> "binding";
            case SPECIAL_RESOURCE_INSUFFICIENT -> "resource";
            case PLAYER_CANCELLED, PLAYER_OFFLINE, SERVER_STOP -> "stopped";
            default -> "unknown";
        };
        return "rsi.diagnostic.hint." + hint.toLowerCase(Locale.ROOT);
    }

    private static Component field(String name, String value) {
        String key = name.equals("recipe") ? SharedText.RECIPE.key() : "rsi.diagnostic." + name;
        return Component.translatable(key,
                value == null || value.isBlank() ? unknown() : safeText(value))
                .withStyle(name.equals("target") ? ChatFormatting.WHITE : ChatFormatting.GRAY);
    }

    static String safeText(String value) {
        if (value == null) return "";
        StringBuilder result = new StringBuilder();
        boolean truncated = value.codePointCount(0, value.length()) > 1024;
        value.codePoints().limit(truncated ? 1012 : 1024).forEach(code -> {
            // 保留单行文本，去掉格式字符和控制字符。
            if (code == 0xA7 || Character.isISOControl(code)
                    || Character.getType(code) == Character.FORMAT) result.append(' ');
            else result.appendCodePoint(code);
        });
        if (truncated) result.append(" [truncated]");
        return result.toString();
    }
}
