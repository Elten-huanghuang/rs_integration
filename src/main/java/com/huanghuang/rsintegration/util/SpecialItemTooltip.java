package com.huanghuang.rsintegration.util;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** 两种终端式物品的主题文字；展开状态由客户端注入或传入，避免公共物品类直接链接客户端 Screen。 */
public final class SpecialItemTooltip {
    private static volatile BooleanSupplier shiftDown = () -> false;

    private SpecialItemTooltip() {}

    /** 由客户端引导阶段注册 Shift 键检测逻辑，专用服默认返回 false。 */
    public static void registerShiftDown(BooleanSupplier supplier) {
        if (supplier != null) shiftDown = supplier;
    }

    public static boolean isShiftDown() {
        return shiftDown.getAsBoolean();
    }

    public static void appendExperience(List<Component> tooltip, String modeName, int targetLevel,
                                        boolean mending, boolean expanded) {
        var theme = DiskTooltipEffects.Theme.EXPERIENCE;
        Component mode = Component.translatable("experience.rs_integration.mode."
                + modeName.toLowerCase(Locale.ROOT));
        tooltip.add(DiskTooltipEffects.tint("experience.rs_integration.mode_label",
                theme, DiskTooltipEffects.Tone.MAIN, mode));
        tooltip.add(DiskTooltipEffects.tint("experience.rs_integration.target",
                theme, DiskTooltipEffects.Tone.MUTED, targetLevel));
        if (mending) {
            tooltip.add(DiskTooltipEffects.tint("experience.rs_integration.mending",
                    theme, DiskTooltipEffects.Tone.FLUID));
        }
        tooltip.add(DiskTooltipEffects.flow("experience.rs_integration.open",
                theme, DiskTooltipEffects.Tone.HINT, 0));
        appendDetails(tooltip, "experience.rs_integration.tooltip.", theme, expanded, 7);
    }

    public static void appendFood(List<Component> tooltip, boolean expanded) {
        var theme = DiskTooltipEffects.Theme.FOOD;
        tooltip.add(DiskTooltipEffects.flow("item.rs_integration.order_terminal.tip",
                theme, DiskTooltipEffects.Tone.MAIN, 0));
        tooltip.add(DiskTooltipEffects.tint("item.rs_integration.order_terminal.setup",
                theme, DiskTooltipEffects.Tone.FLUID));
        appendDetails(tooltip, "item.rs_integration.order_terminal.tooltip.", theme, expanded, 3);
    }

    private static void appendDetails(List<Component> tooltip, String prefix,
                                      DiskTooltipEffects.Theme theme, boolean expanded, int lines) {
        if (!expanded) {
            tooltip.add(DiskTooltipEffects.flow(prefix + "expand",
                    theme, DiskTooltipEffects.Tone.HINT, 0.3F));
            return;
        }
        tooltip.add(Component.empty());
        tooltip.add(DiskTooltipEffects.flow(prefix + "title",
                theme, DiskTooltipEffects.Tone.HINT, 0).copy().withStyle(ChatFormatting.BOLD));
        for (int i = 1; i <= lines; i++) {
            // 不在圆点后断行，避免长中文说明把圆点单独留在上一行。
            tooltip.add(DiskTooltipEffects.tint(Component.literal("•\u00a0")
                    .append(Component.translatable(prefix + "detail_" + i)),
                    theme, DiskTooltipEffects.Tone.MUTED));
        }
    }
}
