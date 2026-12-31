package com.huanghuang.rsintegration.crafting.plan;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import com.huanghuang.rsintegration.util.SharedText;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;

/**
 * 结构化诊断。服务端只发送代码和参数，最终语言文本由客户端生成。
 */
public record IntegrationDiagnostic(
        IntegrationDiagnosticCode code,
        Severity severity,
        List<String> arguments
) {
    private static final String DEPENDENCY_CONTEXT = "dependency_context";
    private static final String INPUT_PREDICATE_CONTEXT = "input_predicate_context";
    private static final String TARGET_CONTEXT = "target_context";
    private static final String PATTERN_CONTEXT = "pattern_context";
    private static final String BINDING_BLOCKED_DEPENDENCY_CONTEXT =
            "binding_blocked_dependency_context";

    public IntegrationDiagnostic {
        Objects.requireNonNull(code, "code");
        severity = severity == null ? Severity.ERROR : severity;
        arguments = arguments == null ? List.of() : List.copyOf(arguments);
    }

    public static IntegrationDiagnostic error(IntegrationDiagnosticCode code,
                                              String... arguments) {
        return new IntegrationDiagnostic(code, Severity.ERROR, List.of(arguments));
    }

    public static IntegrationDiagnostic warning(IntegrationDiagnosticCode code,
                                                String... arguments) {
        return new IntegrationDiagnostic(code, Severity.WARNING, List.of(arguments));
    }

    public static IntegrationDiagnostic unavailableDependency(ResourceLocation material) {
        // 沿用已有诊断码及字符串参数，旧客户端仍可显示通用提示。
        return warning(IntegrationDiagnosticCode.MISSING_MATERIALS, DEPENDENCY_CONTEXT, material.toString());
    }

    public static IntegrationDiagnostic unverifiedIngredient(ResourceLocation recipe, int slot, String predicate) {
        return error(IntegrationDiagnosticCode.MISSING_MATERIALS, INPUT_PREDICATE_CONTEXT,
                recipe.toString(), Integer.toString(slot), predicate);
    }

    public static IntegrationDiagnostic unfreezableTarget(ResourceLocation recipe, String reason) {
        return error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, TARGET_CONTEXT, recipe.toString(), reason);
    }

    /** 沿用既有诊断码和有界字符串协议；旧客户端只会显示通用不支持提示。 */
    public static IntegrationDiagnostic patternPending(String itemId, long quantity, boolean unknown) {
        return error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                unknown ? "unknown" : "pending", boundedPatternDisplay(itemId), Long.toString(quantity));
    }

    public static IntegrationDiagnostic patternUnsupportedInput(ResourceLocation id, long quantity, boolean fluid) {
        return error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                fluid ? "native_fluid" : "native_predicate", boundedPatternDisplay(id.toString()), Long.toString(quantity));
    }

    public static IntegrationDiagnostic patternLookupUnverified(String itemId, long quantity) {
        return error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                "native_lookup_unverified", boundedPatternDisplay(itemId), Long.toString(quantity));
    }

    public static IntegrationDiagnostic patternActiveConstraint(String itemId, long quantity) {
        return error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                "native_active_constraint", boundedPatternDisplay(itemId), Long.toString(quantity));
    }

    /** 原生预览仅用于展示：沿用既有诊断编码，不将这些行变成材料账或可执行节点。 */
    public static IntegrationDiagnostic patternNetworkOnlyRequired() {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "network_only_required");
    }

    public static IntegrationDiagnostic patternPreviewNetwork(String backend, String network) {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                "native_network", boundedPatternDisplay(backend), boundedPatternDisplay(network));
    }

    public static IntegrationDiagnostic patternPreviewGroup(int group, String target, long quantity,
                                                             String tagKind, String status, long elapsedNanos,
                                                             boolean externalVerified) {
        return patternPreviewGroup(group, target, quantity, tagKind, status, elapsedNanos, externalVerified, false);
    }

    public static IntegrationDiagnostic patternPreviewGroup(int group, String target, long quantity,
                                                             String tagKind, String status, long elapsedNanos,
                                                             boolean externalVerified, boolean certified) {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                certified ? "native_group_certified" : "native_group",
                Integer.toString(group), boundedPatternDisplay(target), Long.toString(quantity),
                boundedPatternDisplay(tagKind), boundedPatternDisplay(status),
                Long.toString(Math.max(0L, elapsedNanos) / 1_000_000L), externalVerified ? "verified" : "unknown");
    }

    public static IntegrationDiagnostic patternPreviewRow(int group, int row, boolean fluid, String resource,
                                                           String variant, long available, boolean missing, long toCraft) {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "native_row",
                Integer.toString(group), Integer.toString(row), fluid ? "fluid" : "item",
                boundedPatternDisplay(resource), boundedPatternDisplay(variant),
                Long.toString(available), missing ? "missing" : "not_marked", Long.toString(toCraft));
    }

    public static IntegrationDiagnostic patternPreviewRowsOmitted(int group, long count) {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                "native_rows_omitted", Integer.toString(group), Long.toString(count));
    }

    public static IntegrationDiagnostic patternPreviewStock(String status, String detail) {
        return patternPreviewStock(status, detail, false);
    }

    public static IntegrationDiagnostic patternPreviewStock(String status, String detail, boolean certified) {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                certified ? "native_stock_certified" : "native_stock",
                boundedPatternDisplay(status), boundedPatternDisplay(detail));
    }

    /** 联合核验已证明普通初料确实分配给随身来源。只报告实际数量，不以勾选状态猜测。 */
    public static IntegrationDiagnostic patternCertificationBlocked(String reason) {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                "native_certification_blocked", boundedPatternDisplay(reason));
    }

    public static IntegrationDiagnostic patternRouteConflict() {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "native_route_conflict");
    }

    public static IntegrationDiagnostic patternCarriedInput(String resource, String tagKind, long quantity) {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "native_carried_input",
                boundedPatternDisplay(resource), boundedPatternDisplay(tagKind), Long.toString(quantity));
    }

    public static IntegrationDiagnostic patternCarriedInputsOmitted(int count) {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                "native_carried_inputs_omitted", Integer.toString(count));
    }

    public static IntegrationDiagnostic patternPreviewConflict(int row, boolean fluid, String resource,
                                                                String variant, long deficit) {
        return error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "native_conflict",
                Integer.toString(row), fluid ? "fluid" : "item", boundedPatternDisplay(resource),
                boundedPatternDisplay(variant), Long.toString(deficit));
    }

    public static IntegrationDiagnostic patternPreviewConflictsOmitted(int count) {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT,
                "native_conflicts_omitted", Integer.toString(count));
    }

    public static IntegrationDiagnostic patternPreviewIncomplete() {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "native_incomplete");
    }

    // 仅显示文本有界；不得将截断的字符串重新用于查询或比较精确身份。
    private static String boundedPatternDisplay(String text) {
        String bounded = text == null ? "" : text;
        if (bounded.length() > 224) bounded = bounded.substring(0, 223) + "…";
        return bounded.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').replace('§', '?');
    }

    public boolean patternReadOnly() {
        return code == IntegrationDiagnosticCode.UNSUPPORTED_RECIPE && !arguments.isEmpty()
                && PATTERN_CONTEXT.equals(arguments.get(0));
    }

    public static IntegrationDiagnostic patternUnsupported() {
        return error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "unsupported");
    }

    public static IntegrationDiagnostic patternOverflow(String itemId) {
        return error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "overflow", boundedPatternDisplay(itemId));
    }

    public static IntegrationDiagnostic patternMore(int count) {
        return warning(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "more", Integer.toString(count));
    }

    /** 缺料预览中提示受绑定限制的生产途径，玩家也可直接补齐原料。 */
    public static IntegrationDiagnostic bindingBlockedDependency(
            ResourceLocation material, @Nullable String machineTypeId) {
        return warning(IntegrationDiagnosticCode.NO_BOUND_MACHINE,
                BINDING_BLOCKED_DEPENDENCY_CONTEXT, material.toString(),
                machineTypeId == null ? "" : machineTypeId);
    }

    @Nullable
    public ResourceLocation blockedMaterial() {
        return code == IntegrationDiagnosticCode.NO_BOUND_MACHINE && arguments.size() == 3
                && BINDING_BLOCKED_DEPENDENCY_CONTEXT.equals(arguments.get(0))
                ? ResourceLocation.tryParse(arguments.get(1)) : null;
    }

    /** 只能在客户端调用，避免专用服务器提前解析语言文本。 */
    public Component clientMessage() {
        if (code == IntegrationDiagnosticCode.MISSING_MATERIALS && arguments.size() == 2
                && DEPENDENCY_CONTEXT.equals(arguments.get(0))) {
            return Component.translatable("rsi.plan.failure.dependency_unavailable", arguments.get(1));
        }
        if (code == IntegrationDiagnosticCode.MISSING_MATERIALS && arguments.size() == 4
                && INPUT_PREDICATE_CONTEXT.equals(arguments.get(0))) {
            return Component.translatable("rsi.plan.failure.no_verified_ingredient",
                    arguments.get(1), arguments.get(2), arguments.get(3));
        }
        if (code == IntegrationDiagnosticCode.UNSUPPORTED_RECIPE && arguments.size() == 3
                && TARGET_CONTEXT.equals(arguments.get(0))) {
            if ("DISPLAYED_VARIANT_REQUIRED".equals(arguments.get(2))) {
                return Component.translatable("rsi.plan.failure.displayed_variant_required");
            }
            return Component.translatable("rsi.plan.failure.target_unfreezable", arguments.get(1), arguments.get(2));
        }
        if (code == IntegrationDiagnosticCode.UNSUPPORTED_RECIPE && arguments.size() >= 2
                && PATTERN_CONTEXT.equals(arguments.get(0))) {
            if (arguments.size() == 4 && "pending".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_pending",
                        itemName(arguments.get(2)), arguments.get(3));
            }
            if (arguments.size() == 4 && "unknown".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_unknown",
                        itemName(arguments.get(2)), arguments.get(3));
            }
            if (arguments.size() == 4 && "native_fluid".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_fluid",
                        arguments.get(2), arguments.get(3));
            }
            if (arguments.size() == 4 && "native_predicate".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_predicate",
                        itemName(arguments.get(2)), arguments.get(3));
            }
            if (arguments.size() == 4 && "native_lookup_unverified".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_lookup_unverified",
                        itemName(arguments.get(2)), arguments.get(3));
            }
            if (arguments.size() == 4 && "native_active_constraint".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_active_constraint",
                        itemName(arguments.get(2)), arguments.get(3));
            }
            if (arguments.size() == 3 && "overflow".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_overflow", itemName(arguments.get(2)));
            }
            if (arguments.size() == 3 && "more".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_more", arguments.get(2));
            }
            if (arguments.size() == 2 && "network_only_required".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.native_preview.network_only_required");
            }
            if (arguments.size() == 4 && "native_network".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.native_preview.network", arguments.get(2), arguments.get(3));
            }
            if (arguments.size() == 9 && ("native_group".equals(arguments.get(1))
                    || "native_group_certified".equals(arguments.get(1)))) {
                return Component.translatable("native_group_certified".equals(arguments.get(1))
                        ? "rsi.plan.native_preview.group_certified" : "rsi.plan.native_preview.group", arguments.get(2),
                        itemName(arguments.get(3)), arguments.get(4), patternTagKind(arguments.get(5)),
                        patternNativeStatus(arguments.get(6)), arguments.get(7),
                        Component.translatable("verified".equals(arguments.get(8))
                                ? "rsi.plan.native_preview.extract_verified" : "rsi.plan.native_preview.extract_unknown"));
            }
            if (arguments.size() == 10 && "native_row".equals(arguments.get(1))) {
                boolean fluid = "fluid".equals(arguments.get(4));
                return Component.translatable(fluid ? "rsi.plan.native_preview.row_fluid" : "rsi.plan.native_preview.row_item",
                        arguments.get(2), arguments.get(3), fluid ? Component.literal(arguments.get(5)) : itemName(arguments.get(5)),
                        arguments.get(6).isEmpty() ? "-" : arguments.get(6), arguments.get(7),
                        Component.translatable("missing".equals(arguments.get(8))
                                ? "rsi.plan.native_preview.missing_marked" : "rsi.plan.native_preview.missing_not_marked"),
                        arguments.get(9));
            }
            if (arguments.size() == 4 && "native_rows_omitted".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.native_preview.rows_omitted", arguments.get(2), arguments.get(3));
            }
            if (arguments.size() == 4 && "native_stock_certified".equals(arguments.get(1))
                    && "VERIFIED".equals(arguments.get(2))) {
                return Component.translatable("rsi.plan.native_preview.stock_certified");
            }
            if (arguments.size() == 4 && "native_stock".equals(arguments.get(1))) {
                var message = Component.translatable(switch (arguments.get(2)) {
                    case "VERIFIED" -> "rsi.plan.native_preview.stock_verified";
                    case "CONFLICT" -> "rsi.plan.native_preview.stock_conflict";
                    case "OVERFLOW" -> "rsi.plan.native_preview.stock_overflow";
                    default -> "rsi.plan.native_preview.stock_unknown";
                });
                if (!"VERIFIED".equals(arguments.get(2)) && !"NONE".equals(arguments.get(3))) {
                    message.append(" ").append(Component.translatable("rsi.plan.native_preview.stock_reason",
                            patternStockReason(arguments.get(3))));
                }
                return message;
            }
            if (arguments.size() == 3 && "native_certification_blocked".equals(arguments.get(1))) {
                return Component.translatable(switch (arguments.get(2)) {
                    case "GATE" -> "rsi.plan.native_preview.blocked_gate";
                    case "STOCK" -> "rsi.plan.native_preview.blocked_stock";
                    case "SOURCE" -> "rsi.plan.native_preview.blocked_source";
                    case "STALE" -> "rsi.plan.native_preview.blocked_stale";
                    case "GRAPH" -> "rsi.plan.native_preview.blocked_graph";
                    case "EVIDENCE" -> "rsi.plan.native_preview.blocked_evidence";
                    case "TARGET" -> "rsi.plan.native_preview.blocked_target";
                    case "NETWORK" -> "rsi.plan.native_preview.blocked_network";
                    case "BUDGET" -> "rsi.plan.native_preview.blocked_budget";
                    case "CACHE" -> "rsi.plan.native_preview.blocked_cache";
                    case "INCOMPLETE" -> "rsi.plan.native_preview.incomplete";
                    case "NATIVE_STATUS" -> "rsi.plan.native_preview.blocked_native_status";
                    case "WRITE_FENCE" -> "rsi.plan.native_preview.blocked_write_fence";
                    default -> "rsi.plan.failure.native_pattern_unsupported";
                });
            }
            if (arguments.size() == 2 && "native_route_conflict".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_route_conflict");
            }
            if (arguments.size() == 5 && "native_carried_input".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.native_preview.carried_input",
                        itemName(arguments.get(2)), patternTagKind(arguments.get(3)), arguments.get(4));
            }
            if (arguments.size() == 3 && "native_carried_inputs_omitted".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.native_preview.carried_inputs_omitted", arguments.get(2));
            }
            if (arguments.size() == 7 && "native_conflict".equals(arguments.get(1))) {
                boolean fluid = "fluid".equals(arguments.get(3));
                return Component.translatable(fluid ? "rsi.plan.native_preview.conflict_fluid" : "rsi.plan.native_preview.conflict_item",
                        arguments.get(2), fluid ? Component.literal(arguments.get(4)) : itemName(arguments.get(4)),
                        patternTagKind(arguments.get(5)), arguments.get(6));
            }
            if (arguments.size() == 3 && "native_conflicts_omitted".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.native_preview.conflicts_omitted", arguments.get(2));
            }
            if (arguments.size() == 2 && "native_incomplete".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.native_preview.incomplete");
            }
            return Component.translatable("rsi.plan.failure.native_pattern_unsupported");
        }
        if (blockedMaterial() != null) {
            Component material = itemName(arguments.get(1));
            String machineType = arguments.get(2);
            return machineType.isBlank()
                    ? Component.translatable(
                            "rsi.plan.failure.binding_blocked_dependency_unknown_machine", material)
                    : Component.translatable("rsi.plan.failure.binding_blocked_dependency",
                            material, SharedText.machineTypeName(machineType));
        }
        return Component.translatable(code.translationKey(), arguments.toArray());
    }

    private static Component patternTagKind(String kind) {
        return Component.translatable(switch (kind) {
            case "ABSENT" -> "rsi.plan.native_preview.tag_absent";
            case "EMPTY" -> "rsi.plan.native_preview.tag_empty";
            case "TAGGED" -> "rsi.plan.native_preview.tag_present";
            default -> "rsi.plan.native_preview.tag_unknown";
        });
    }

    private static Component patternStockReason(String reason) {
        return Component.translatable(switch (reason) {
            case "INCOMPLETE_PREVIEW" -> "rsi.plan.native_preview.reason_incomplete";
            case "UNKNOWN_RSI_SOURCE" -> "rsi.plan.native_preview.reason_rsi_source";
            case "RAW_IDENTITY_UNVERIFIED" -> "rsi.plan.native_preview.reason_raw_identity";
            case "AMBIGUOUS_RAW_TAG" -> "rsi.plan.native_preview.reason_ambiguous_tag";
            case "STOCK_UNAVAILABLE" -> "rsi.plan.native_preview.reason_stock_unavailable";
            case "CARRIED_UNVERIFIED" -> "rsi.plan.native_preview.reason_carried_unverified";
            case "NETWORK_SOURCE_DISABLED" -> "rsi.plan.native_preview.reason_network_disabled";
            case "AMOUNT_LIMIT" -> "rsi.plan.native_preview.reason_amount_limit";
            case "AMOUNT_OVERFLOW" -> "rsi.plan.native_preview.reason_amount_overflow";
            case "SIMULATION_UNVERIFIED" -> "rsi.plan.native_preview.reason_simulation_unverified";
            case "STOCK_CHANGED" -> "rsi.plan.native_preview.reason_stock_changed";
            case "SHORTAGE" -> "rsi.plan.native_preview.reason_shortage";
            default -> "rsi.plan.native_preview.reason_unknown";
        });
    }

    private static Component patternNativeStatus(String status) {
        return Component.translatable(switch (status) {
            case "OK" -> "rsi.plan.native_preview.status_ok";
            case "MISSING" -> "rsi.plan.native_preview.status_missing";
            case "NO_PATTERN" -> "rsi.plan.native_preview.status_no_pattern";
            case "TOO_COMPLEX" -> "rsi.plan.native_preview.status_too_complex";
            case "RECURSIVE" -> "rsi.plan.native_preview.status_recursive";
            case "STALE" -> "rsi.plan.native_preview.status_stale";
            case "UNSAFE_QUANTITY" -> "rsi.plan.native_preview.status_unsafe_quantity";
            case "FAILED" -> "rsi.plan.native_preview.status_failed";
            default -> "rsi.plan.native_preview.status_unsupported";
        });
    }

    private static Component itemName(String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        return item == null || item == Items.AIR
                ? Component.literal(itemId)
                : Component.translatable(item.getDescriptionId());
    }

    public enum Severity {
        INFO,
        WARNING,
        ERROR
    }
}
