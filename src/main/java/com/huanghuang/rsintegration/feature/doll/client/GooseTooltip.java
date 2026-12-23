package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.DollTitle;
import com.huanghuang.rsintegration.feature.doll.GooseState;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.List;

/** Structured tooltip content for the Goose Doll, aligned with Lovin/Huang keepsake formatting. */
final class GooseTooltip {
    private static final String KEY = "item.rs_integration.goose_doll.";
    private static final String SHARED = "item.rs_integration.huang_love_doll.ability.";
    private static final int LORE_LINE_COUNT = 6;
    private static final int TITLE = 0xFFE07D;
    private static final int STORY_TITLE = 0xFFD391;
    private static final int BODY = 0xF5EFE0;
    private static final int STORY = 0xF1EBDB;
    private static final int DETAIL = 0x9AE6F2;
    private static final int SUBTLE = 0xA8B4C2;
    private static final int HINT = 0xD6C38E;
    private static final int READY = 0xB6E6AD;

    private GooseTooltip() {}

    static void append(List<Component> lines, GooseState state, boolean curios,
                       boolean shift, boolean alt, boolean showAbilities) {
        if (showAbilities && alt) {
            appendAbilities(lines, state, curios);
        }
        if (shift) {
            lines.add(line("lore.title", STORY_TITLE).withStyle(s -> s.withBold(true)));
            for (int i = 1; i <= LORE_LINE_COUNT; i++) {
                lines.add(line("lore." + i, STORY));
            }
        } else {
            lines.add(line("lore.expand", HINT));
        }
        if (showAbilities && !alt) {
            lines.add(line("ability.expand", HINT));
        }
        if (curios) {
            lines.add(Component.translatable(DollTitle.KEY + "hint").withStyle(s -> s.withColor(HINT)));
        }
    }

    private static void appendAbilities(List<Component> lines, GooseState state, boolean curios) {
        lines.add(line("ability.title", TITLE).withStyle(s -> s.withBold(true)));
        if (!curios) {
            lines.add(Component.translatable(SHARED + "requires_curios").withStyle(s -> s.withColor(HINT)));
            return;
        }
        lines.add(Component.translatable(SHARED + "slots").withStyle(s -> s.withColor(BODY)));
        lines.add(Component.translatable(SHARED + "unique").withStyle(s -> s.withColor(HINT)));
        if (!state.wearing()) {
            lines.add(line("ability.equip", HINT));
        }

        lines.add(line("ability.talent", BODY));
        lines.add(line("ability.always", DETAIL));
        if (state.active()) {
            lines.add(line("ability.drop", DETAIL, GooseTitleScreen.formatNumber(state.dropChance() * 100.0)));

            double percent = state.total() > 0 ? (state.collected() * 100.0 / state.total()) : 0.0;
            String percentText = GooseTitleScreen.formatNumber(percent);
            Component countBadge = Component.literal(state.collected() + " / " + state.total())
                    .withStyle(s -> s.withColor(state.awake() ? READY : DETAIL));
            lines.add(line("ability.feast", BODY, countBadge));

            MutableComponent healthLine = line("ability.health", DETAIL,
                    GooseTitleScreen.formatNumber(state.healthPerModel() * state.collected()));
            healthLine.append(line("ability.per_model", SUBTLE,
                    GooseTitleScreen.formatNumber(state.healthPerModel())));
            lines.add(healthLine);
            if (!state.awake() || state.collected() < state.total()) {
                lines.add(line("ability.feed", HINT));
            }

            Component awakeBadge = line(state.awake() ? "ability.awake_badge" : "ability.dormant_badge",
                    state.awake() ? READY : HINT, percentText);
            lines.add(line("ability.awakening", BODY, awakeBadge));
            if (state.awake()) {
                MutableComponent luckLine = line("ability.awake", READY,
                        GooseTitleScreen.formatNumber(state.luckPerModel() * state.collected()));
                luckLine.append(line("ability.per_model", SUBTLE,
                        GooseTitleScreen.formatNumber(state.luckPerModel())));
                lines.add(luckLine);
            } else {
                lines.add(line("ability.dormant", HINT,
                        GooseTitleScreen.formatNumber(state.awakeningRatio() * 100.0),
                        GooseTitleScreen.formatNumber(state.luckPerModel())));
            }
        } else {
            lines.add(line("ability.collection.unavailable", HINT));
        }
    }

    private static MutableComponent line(String key, int color, Object... args) {
        return Component.translatable(KEY + key, args).withStyle(s -> s.withColor(color));
    }
}
