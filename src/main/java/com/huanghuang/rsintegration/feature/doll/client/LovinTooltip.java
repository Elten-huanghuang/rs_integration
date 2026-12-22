package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.DollBlockItem;
import com.huanghuang.rsintegration.feature.doll.DollTitle;
import com.huanghuang.rsintegration.feature.doll.LovinState;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;

import java.math.BigDecimal;
import java.util.List;

/** Lovin 的提示只读取本人收到的有效配置和进度。原版和其他模组也能直接读取全部文字。 */
final class LovinTooltip {
    private static final String KEY = "item.rs_integration.lovin_doll.";
    private static final String SHARED = "item.rs_integration.huang_love_doll.ability.";
    private static final int BODY = 0xF5EFE0;
    private static final int HINT = 0xD6C38E;
    private static final int READY = 0xB6E6AD;

    private LovinTooltip() {}

    static void append(List<Component> lines, LovinState state, boolean curios, boolean shift,
                       boolean alt, boolean showAbilities) {
        if (!state.active()) return;
        if (showAbilities && alt) {
            if (curios) {
                appendAbilities(lines, state);
            } else {
                lines.add(line("collection.count", HINT, count(state)));
            }
        }
        if (shift) {
            lines.add(line("lore.title", 0xFFD391).withStyle(s -> s.withBold(true)));
            // 每段交给实际渲染字体一次性测宽和换行，不在标点处提前切行。
            for (int i = 1; i <= 7; i++) lines.add(line("lore." + i, 0xF1EBDB));
        } else {
            lines.add(hint(DollBlockItem.LORE_PREFIX + "expand"));
        }
        if (showAbilities && !alt) {
            lines.add(hint(curios ? SHARED + "expand" : KEY + "collection.expand"));
        }
        if (curios) lines.add(hint(DollTitle.KEY + "hint"));
    }

    private static void appendAbilities(List<Component> lines, LovinState state) {
        lines.add(line("ability.title", 0xFFE07D).withStyle(s -> s.withBold(true)));
        lines.add(Component.translatable(SHARED + "slots").withStyle(s -> s.withColor(BODY)));
        lines.add(hint(SHARED + "unique"));
        if (!state.wearing()) lines.add(line("ability.equip", HINT));

        if (state.looting() > 0 || state.luck() > 0) {
            lines.add(line("ability.loot", BODY));
            MutableComponent stats = Component.empty();
            if (state.looting() > 0) stats.append(Component.translatable(KEY + "ability.looting", state.looting()));
            if (state.looting() > 0 && state.luck() > 0) stats.append("　");
            if (state.luck() > 0) stats.append(Component.translatable(KEY + "ability.luck", number(state.luck(), 0)));
            lines.add(line("ability.stats", 0x9AE6F2, stats));
        }

        if (!state.immunities().isEmpty()) {
            lines.add(line("ability.not_bug", BODY));
            lines.add(line("ability.immune", HINT, damageTypes(state.immunities())));
        }

        Component progress = line(state.awake() ? "ability.awake" : "ability.dormant",
                state.awake() ? READY : HINT, count(state));
        lines.add(line("ability.awakening", BODY, progress));
        if (!state.awake()) {
            lines.add(line("ability.collect", HINT));
        } else if (state.experienceBonus() > 0 || state.wingEnabled()) {
            MutableComponent benefits = Component.empty();
            if (state.experienceBonus() > 0) {
                benefits.append(Component.translatable(KEY + "ability.experience", number(state.experienceBonus(), 2)));
            }
            if (state.experienceBonus() > 0 && state.wingEnabled()) benefits.append("　");
            if (state.wingEnabled()) benefits.append(Component.translatable(KEY + "ability.wing"));
            lines.add(line("ability.stats", READY, benefits));
        }
    }

    private static Component damageTypes(List<ResourceLocation> ids) {
        MutableComponent names = Component.empty();
        for (int i = 0; i < ids.size(); i++) {
            ResourceLocation id = ids.get(i);
            if (i > 0) names.append(Component.translatable(KEY + (i == ids.size() - 1
                    ? "ability.and" : "ability.separator")));
            if (id.getNamespace().equals("minecraft")) {
                names.append(Component.translatableWithFallback(KEY + "feature." + id.getPath(), id.toString()));
            } else {
                names.append(id.toString());
            }
        }
        return names;
    }

    private static int count(LovinState state) {
        return Integer.bitCount(state.fed() & 0x1FFF);
    }

    private static String number(double value, int places) {
        return BigDecimal.valueOf(value).movePointRight(places).stripTrailingZeros().toPlainString();
    }

    private static Component hint(String key) {
        return Component.translatable(key).withStyle(s -> s.withColor(HINT));
    }

    private static MutableComponent line(String key, int color, Object... args) {
        return Component.translatable(KEY + key, args).withStyle(s -> s.withColor(color));
    }
}
