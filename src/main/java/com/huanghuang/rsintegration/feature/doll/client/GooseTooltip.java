package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.doll.DollTitle;
import com.huanghuang.rsintegration.feature.doll.GooseState;
import com.huanghuang.rsintegration.feature.doll.MobModelDollItem;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.RegisterItemDecorationsEvent;

import java.util.List;

/** Structured tooltip content for the Goose Doll, aligned with Lovin/Huang keepsake formatting. */
final class GooseTooltip {
    private static final String KEY = "item.rs_integration.goose_doll.";
    private static final String MODEL = "item.rs_integration.mob_model_doll.";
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

    /** 未收到图鉴、功能关闭或模型失效时不显示标记，避免误报为未喂食。 */
    private static long feedCount(ItemStack stack) {
        if (!GooseClient.state().active()) return -1;
        ResourceLocation id = MobModelDollItem.rawEntityId(stack);
        return id == null ? -1 : GooseClient.book().getOrDefault(id, -1L);
    }

    static void registerDecorations(RegisterItemDecorationsEvent event) {
        event.register(RsiItems.MOB_MODEL_DOLL.get(), (g, font, stack, x, y) -> {
            long count = feedCount(stack);
            if (count < 0) return false;
            // 左上角留给收集标记，避开右下角堆叠数。像素图形不依赖资源包字体。
            drawMark(g, x + 1, y + 1, 200, count > 0, 0xFF000000);
            drawMark(g, x, y, 201, count > 0, 0xFF000000 | (count > 0 ? READY : TITLE));
            return false;
        });
    }

    private static void drawMark(GuiGraphics g, int x, int y, int z, boolean fed, int color) {
        if (fed) {
            for (int i = 0; i < 5; i++) {
                int top = y + 3 - Math.abs(i - 1);
                g.fill(x + i, top, x + i + 1, top + 2, z, color);
            }
        } else {
            g.fill(x, y + 2, x + 5, y + 3, z, color);
            g.fill(x + 2, y, x + 3, y + 5, z, color);
        }
    }

    static void appendModel(List<Component> lines, ItemStack stack) {
        long count = feedCount(stack);
        if (count < 0) return;
        lines.add(count > 0
                ? Component.translatable(MODEL + "fed", count).withStyle(s -> s.withColor(READY))
                : Component.translatable(MODEL + "unfed").withStyle(s -> s.withColor(TITLE)));
        lines.add(Component.translatable(MODEL + "help").withStyle(ChatFormatting.GRAY));
        if (GooseClient.state().wearing()) {
            lines.add(Component.translatable(MODEL + "help_worn").withStyle(s -> s.withColor(DETAIL)));
        }
    }

    static void append(List<Component> lines, GooseState state, boolean curios,
                       boolean shift, boolean alt, boolean showAbilities) {
        if (showAbilities && state.active() && (!alt || !curios)) {
            lines.add(collection(state));
        }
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
            lines.add(collection(state));

            MutableComponent healthLine = line("ability.health", DETAIL,
                    GooseTitleScreen.formatNumber(state.healthPerModel() * state.collected()));
            healthLine.append(line("ability.per_model", SUBTLE,
                    GooseTitleScreen.formatNumber(state.healthPerModel())));
            lines.add(healthLine);
            lines.add(line("ability.feed", HINT));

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

    private static Component collection(GooseState state) {
        Component count = Component.literal(state.collected() + " / " + state.total())
                .withStyle(s -> s.withColor(state.awake() ? READY : DETAIL));
        return line("ability.feast", BODY, count);
    }

    private static MutableComponent line(String key, int color, Object... args) {
        return Component.translatable(KEY + key, args).withStyle(s -> s.withColor(color));
    }
}
