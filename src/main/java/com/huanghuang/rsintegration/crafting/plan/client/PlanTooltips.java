package com.huanghuang.rsintegration.crafting.plan.client;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * 统一合成计划界面所有按钮与状态控件的悬浮提示规范：
 * <ul>
 *   <li>第 1 行（标题）：青色 {@link ChatFormatting#AQUA}，或按语义使用绿 / 金 / 红。</li>
 *   <li>第 2 行（说明）：清晰浅灰 {@link ChatFormatting#GRAY}，解释当前含义或作用。</li>
 *   <li>第 3 行（可选操作 / 快捷键 / 持久化提示）：柔和天蓝 {@link #HINT_COLOR}，深底高可读，绝不使用难辨认的深灰。</li>
 * </ul>
 * 至少保留标题 + 说明两行结构，使原版与 Legendary Tooltips 等提示框模组视觉完全统一。
 */
@OnlyIn(Dist.CLIENT)
public final class PlanTooltips {

    /** 操作指引、快捷键与记住偏好的统一提示色（24 位 RGB 柔和天蓝，供 TextColor.fromRgb 使用，不与警告金 / 阻断红冲突）。 */
    public static final int HINT_COLOR = 0x93C5FD;
    public static final Style HINT_STYLE = Style.EMPTY.withColor(HINT_COLOR);

    private PlanTooltips() {}

    public static MutableComponent title(String key, Object... args) {
        return title(ChatFormatting.AQUA, key, args);
    }

    public static MutableComponent title(ChatFormatting color, String key, Object... args) {
        return Component.translatable(key, args).withStyle(color);
    }

    public static MutableComponent titleText(ChatFormatting color, String text) {
        return Component.literal(text).withStyle(color);
    }

    public static MutableComponent keyValueTitle(ChatFormatting color, String labelKey, String value) {
        return Component.translatable("rsi.plan.tooltip.kv",
                Component.translatable(labelKey), value).withStyle(color);
    }

    public static MutableComponent keyValueTitle(ChatFormatting color, String labelKey, Component value) {
        return Component.translatable("rsi.plan.tooltip.kv",
                Component.translatable(labelKey), value).withStyle(color);
    }

    public static MutableComponent body(String key, Object... args) {
        return Component.translatable(key, args).withStyle(ChatFormatting.GRAY);
    }

    public static MutableComponent body(ChatFormatting color, String key, Object... args) {
        return Component.translatable(key, args).withStyle(color);
    }

    public static MutableComponent bodyText(String text) {
        return Component.literal(text).withStyle(ChatFormatting.GRAY);
    }

    public static MutableComponent hint(String key, Object... args) {
        return Component.translatable(key, args).withStyle(HINT_STYLE);
    }

    public static List<Component> of(Component title, Component body) {
        return List.of(title, body);
    }

    public static List<Component> of(Component title, Component body, @Nullable Component hint) {
        return hint == null ? List.of(title, body) : List.of(title, body, hint);
    }

    public static List<Component> of(Component title, List<Component> bodyLines, @Nullable Component hint) {
        List<Component> lines = new ArrayList<>(1 + bodyLines.size() + (hint == null ? 0 : 1));
        lines.add(title);
        lines.addAll(bodyLines);
        if (hint != null) lines.add(hint);
        return lines;
    }

    public static List<Component> action(String titleKey, String bodyKey) {
        return List.of(title(titleKey), body(bodyKey));
    }

    public static List<Component> action(String titleKey, String bodyKey, String hintKey) {
        return List.of(title(titleKey), body(bodyKey), hint(hintKey));
    }

    /** 将统一的多行提示转换为原版 {@link Tooltip}，用于 Button.setTooltip(...)。 */
    public static Tooltip toWidgetTooltip(List<Component> lines) {
        List<Component> valid = new ArrayList<>(lines.size());
        for (Component line : lines) {
            if (line != null) valid.add(line);
        }
        if (valid.isEmpty()) return Tooltip.create(Component.empty());
        MutableComponent combined = Component.empty();
        for (int i = 0; i < valid.size(); i++) {
            if (i > 0) combined.append(Component.literal("\n"));
            combined.append(valid.get(i));
        }
        return Tooltip.create(combined);
    }
}
