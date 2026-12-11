package com.huanghuang.rsintegration.crafting.progress.snapshot;
import com.huanghuang.rsintegration.crafting.progress.model.BatchMaterialDiagnostic;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;

import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 从服务端快照整理失败报告，不读取玩家背包或网络库存。
 * 默认输出面向玩家的简明人话视图；开启技术详情或导出诊断包时输出完整排错信息。
 */
@OnlyIn(Dist.CLIENT)
public final class CraftFailureReport {
    public static final int MAX_REPORT_NODES = CraftFailureContext.MAX_REPORT_NODES;
    public static final int MAX_REPORT_CHARS = 65_536;

    private CraftFailureReport() {}

    public static List<Component> lines(CraftProgressSnapshot snapshot, ItemStack target, String version) {
        return lines(snapshot, target, CraftFailureContext.unknown(version), false);
    }

    public static List<Component> technicalLines(CraftProgressSnapshot snapshot, ItemStack target,
                                                 CraftFailureContext context) {
        return lines(snapshot, target, context, true);
    }

    public static List<Component> lines(CraftProgressSnapshot snapshot, ItemStack target,
                                        CraftFailureContext context, boolean detailed) {
        CraftFailureDiagnosis diagnosis = CraftFailureDiagnosis.analyze(snapshot, target);
        List<NodeProgress> nodes = diagnosis.abnormalNodes();
        NodeProgress firstFailure = diagnosis.primaryStep();
        List<Component> lines = new ArrayList<>();

        lines.add(Component.translatable("rsi.diagnostic.title").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        section(lines, "server_snapshot");
        lines.add(Component.translatable("rsi.diagnostic.status", translatedEnum("rsi.progress.status", snapshot.result()))
                .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        lines.add(field("target", itemName(target)));
        if (snapshot.outputProgress().known()) {
            lines.add(Component.translatable("rsi.diagnostic.output_progress",
                    count(snapshot.outputProgress().completed()), count(snapshot.outputProgress().total())));
        } else if (detailed) {
            lines.add(Component.translatable("rsi.diagnostic.output_unknown").withStyle(ChatFormatting.GRAY));
        }
        if (firstFailure != null) {
            lines.add(Component.translatable("rsi.diagnostic.failure_location", firstFailure.nodeId() + 1,
                    itemName(firstFailure.displayOutput())));
        }
        lines.add(Component.translatable("rsi.diagnostic.reason", diagnosis.headlineReasonText()));

        section(lines, "check");
        lines.add(diagnosis.adviceText().copy().withStyle(ChatFormatting.YELLOW));

        boolean taskDetailAtStep = nodes.stream().limit(MAX_REPORT_NODES).anyMatch(node -> repeatsTask(snapshot, node));
        section(lines, "section.steps");
        if (firstFailure == null && nodes.isEmpty()) {
            lines.add(Component.translatable("rsi.diagnostic.no_step").withStyle(ChatFormatting.GRAY));
        }
        if (!taskDetailAtStep) {
            addEvidence(lines, snapshot.reason(), snapshot.technicalDetail(), detailed);
        }
        for (NodeProgress node : nodes.stream().limit(MAX_REPORT_NODES).toList()) {
            lines.add(Component.empty());
            ItemStack output = node.displayOutput();
            lines.add(Component.translatable("rsi.diagnostic.step", node.nodeId() + 1,
                    itemName(output), translatedEnum("rsi.diagnostic.step_state", node.state()))
                    .withStyle(node.state() == NodeState.FAILED ? ChatFormatting.RED : ChatFormatting.YELLOW, ChatFormatting.BOLD));
            if (node.totalOperations() > 0) {
                lines.add(Component.translatable("rsi.diagnostic.step_progress",
                        count(node.completedOperations()), displayCount(node.totalOperations(), detailed)));
            }
            Component distinctReason = diagnosis.nodeDistinctReason(node);
            if (distinctReason != null) {
                lines.add(Component.translatable("rsi.diagnostic.reason", distinctReason));
            }
            addEvidence(lines, node.reason(), node.technicalDetail(), detailed);
            boolean generic = "generic".equals(node.modTypeId());
            if (!node.machineLabel().isEmpty()) {
                lines.add(Component.translatable("rsi.diagnostic.machine",
                        CraftFailureDiagnosis.machineLocation(node.machineLabel())).withStyle(ChatFormatting.GRAY));
            } else if (!generic && !node.modTypeId().isBlank()) {
                lines.add(Component.translatable("rsi.diagnostic.machine_unknown").withStyle(ChatFormatting.GRAY));
            }
            for (var input : node.waitingInputs()) {
                ItemStack material = input.material();
                Component source = input.producerNodeId() < 0
                        ? Component.translatable("rsi.diagnostic.input_external")
                        : Component.translatable("rsi.diagnostic.input_step", input.producerNodeId() + 1);
                if (detailed) {
                    lines.add(Component.translatable("rsi.diagnostic.waiting_input",
                            itemName(material), count(input.quantity()), source,
                            BuiltInRegistries.ITEM.getKey(material.getItem()).toString()));
                } else {
                    lines.add(Component.translatable("rsi.diagnostic.waiting_input_simple",
                            itemName(material), count(input.quantity()), source));
                }
            }
            if (node.waitingInputsTruncated()) {
                lines.add(Component.translatable("rsi.diagnostic.waiting_inputs_truncated").withStyle(ChatFormatting.GRAY));
            }
            if (detailed) {
                lines.add(field("recipe", node.recipeId()));
                if (generic) lines.add(Component.translatable("rsi.diagnostic.integration_generic").withStyle(ChatFormatting.GRAY));
                else if (!node.modTypeId().isBlank()) lines.add(field("integration", node.modTypeId()));
                if (!output.isEmpty()) lines.add(item("output_item", output));
                if (node.runningOperations() > 0 || node.draining()) {
                    lines.add(Component.translatable("rsi.diagnostic.node_activity", count(node.runningOperations()),
                            Component.translatable(node.draining() ? "rsi.diagnostic.yes" : "rsi.diagnostic.no"))
                            .withStyle(ChatFormatting.GRAY));
                }
            }
        }
        if (nodes.size() > MAX_REPORT_NODES) {
            lines.add(Component.translatable("rsi.diagnostic.omitted", nodes.size() - MAX_REPORT_NODES)
                    .withStyle(ChatFormatting.YELLOW));
        }

        if (!detailed) {
            lines.add(Component.empty());
            lines.add(Component.translatable("rsi.diagnostic.technical_hint").withStyle(ChatFormatting.GRAY));
            return boundedLines(lines);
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
        }).withStyle(ChatFormatting.GRAY));
        lines.add(snapshot.timing().known()
                ? Component.translatable("rsi.diagnostic.timing", count(snapshot.timing().elapsedMillis()),
                count(snapshot.timing().sinceProgressMillis())).withStyle(ChatFormatting.GRAY)
                : Component.translatable("rsi.diagnostic.times_unknown").withStyle(ChatFormatting.GRAY));
        lines.add(field("received", context.receivedAt() == null ? unknown()
                : context.receivedAt().format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS XXX"))));
        if (!target.isEmpty()) lines.add(item("target_item", target));
        for (var version : context.clientVersions().entrySet()) {
            lines.add(Component.translatable("rsi.diagnostic.environment",
                    safeText(version.getKey()), "unknown".equals(version.getValue()) ? unknown() : safeText(version.getValue()))
                    .withStyle(ChatFormatting.GRAY));
        }
        lines.add(Component.translatable("rsi.diagnostic.environment_scope").withStyle(ChatFormatting.GRAY));
        section(lines, "section.feedback");
        lines.add(Component.translatable("rsi.diagnostic.attach_logs").withStyle(ChatFormatting.GRAY));
        addNbt(lines, target, nodes);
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
                count(snapshot.totalNodes())).withStyle(ChatFormatting.GRAY));
        if (!states.isEmpty()) {
            var stateList = Component.empty();
            states.forEach((state, amount) -> {
                if (!stateList.getSiblings().isEmpty()) stateList.append(" · ");
                stateList.append(Component.translatable("rsi.diagnostic.state_count",
                        translatedEnum("rsi.diagnostic.step_state", state), count(amount)));
            });
            lines.add(Component.translatable("rsi.diagnostic.states", stateList).withStyle(ChatFormatting.GRAY));
        }
        lines.add(Component.translatable("rsi.diagnostic.activity", count(snapshot.nodes().size()),
                count(snapshot.totalNodes()), count(runningOperations), count(draining)).withStyle(ChatFormatting.GRAY));
    }

    private static Component item(String key, ItemStack stack) {
        return Component.translatable("rsi.diagnostic." + key,
                stack.isEmpty() ? unknown() : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                Component.translatable(stack.isEmpty() ? "rsi.diagnostic.unknown"
                        : stack.hasTag() ? "rsi.diagnostic.nbt_present" : "rsi.diagnostic.nbt_absent"))
                .withStyle(ChatFormatting.GRAY);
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

    /** 玩家简明视图下将触发 int 饱和上限的需求次数转成易懂文案，技术视图保留原始精确值。 */
    private static Object displayCount(long value, boolean detailed) {
        if (!detailed && value >= Integer.MAX_VALUE) {
            return Component.translatable("rsi.diagnostic.count_saturated", count(Integer.MAX_VALUE));
        }
        return count(value);
    }

    private static Component translatedEnum(String prefix, Enum<?> value) {
        return Component.translatable(prefix + "." + value.name().toLowerCase(Locale.ROOT));
    }

    private static void addNbt(List<Component> lines, ItemStack target, List<NodeProgress> nodes) {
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
        String detail = CraftFailureUserReason.extract(node.technicalDetail()).rawTechnicalDetail();
        String taskDetail = CraftFailureUserReason.extract(snapshot.technicalDetail()).rawTechnicalDetail();
        return detail.equals(taskDetail)
                || ("Graph step " + (node.nodeId() + 1) + " failed: " + detail).equals(taskDetail)
                || ("Graph node " + node.nodeId() + " failed: " + detail).equals(taskDetail);
    }

    private static void addEvidence(List<Component> lines, Reason reason, String detail, boolean detailed) {
        String rawDetail = CraftFailureUserReason.extract(detail).rawTechnicalDetail();
        var materialCheck = reason == Reason.WAITING_MATERIALS
                ? BatchMaterialDiagnostic.read(rawDetail) : Optional.<BatchMaterialDiagnostic>empty();
        if (materialCheck.isPresent()) {
            var check = materialCheck.get();
            lines.add(Component.translatable("rsi.diagnostic.batch_material_check",
                    displayCount(check.requestedCrafts(), detailed), displayCount(check.availableCrafts(), detailed)));
            if (check.candidateIngredient() != null) {
                if (detailed) {
                    lines.add(Component.translatable("rsi.diagnostic.batch_material_candidate",
                            materialName(check.candidateIngredient()), check.candidateIngredient()));
                } else {
                    lines.add(Component.translatable("rsi.diagnostic.batch_material_candidate_simple",
                            materialName(check.candidateIngredient())));
                }
            }
        } else {
            var legacyCounts = FailureReportFinding.legacyBatchCounts(rawDetail);
            if (legacyCounts != null) {
                lines.add(Component.translatable("rsi.diagnostic.batch_material_check",
                        displayCount(legacyCounts.requestedCrafts(), detailed),
                        displayCount(legacyCounts.availableCrafts(), detailed)));
            }
            if (detailed && !rawDetail.isBlank()) {
                lines.add(field("technical", rawDetail));
            }
        }
        if (detailed && reason != Reason.NONE) {
            lines.add(field("reason_code", reason.name()));
        }
    }

    public static String hintKey(Reason reason) {
        return CraftFailureDiagnosis.hintKey(reason);
    }

    private static Component field(String name, String value) {
        String key = name.equals("recipe") ? SharedText.RECIPE.key() : "rsi.diagnostic." + name;
        return Component.translatable(key,
                value == null || value.isBlank() ? unknown() : safeText(value))
                .withStyle(name.equals("target") ? ChatFormatting.WHITE : ChatFormatting.GRAY);
    }

    public static String safeText(String value) {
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
