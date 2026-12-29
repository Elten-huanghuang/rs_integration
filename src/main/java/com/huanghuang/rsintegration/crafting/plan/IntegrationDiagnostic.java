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
                unknown ? "unknown" : "pending", itemId, Long.toString(quantity));
    }

    public boolean patternReadOnly() {
        return code == IntegrationDiagnosticCode.UNSUPPORTED_RECIPE && !arguments.isEmpty()
                && PATTERN_CONTEXT.equals(arguments.get(0));
    }

    public static IntegrationDiagnostic patternUnsupported() {
        return error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "unsupported");
    }

    public static IntegrationDiagnostic patternOverflow(String itemId) {
        return error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, PATTERN_CONTEXT, "overflow", itemId);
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
            if (arguments.size() == 3 && "overflow".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_overflow", itemName(arguments.get(2)));
            }
            if (arguments.size() == 3 && "more".equals(arguments.get(1))) {
                return Component.translatable("rsi.plan.failure.native_pattern_more", arguments.get(2));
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
