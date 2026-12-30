package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.client.storage.GooseTooltipPanel;
import com.huanghuang.rsintegration.client.storage.LovinTooltipPanel;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.doll.DollBlockItem;
import com.huanghuang.rsintegration.feature.doll.DollFlightSync.State;
import com.huanghuang.rsintegration.feature.doll.DollTitle;
import com.huanghuang.rsintegration.feature.doll.MobModelDollItem;
import com.huanghuang.rsintegration.util.CuriosAccess;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RegisterClientTooltipComponentFactoriesEvent;
import net.minecraftforge.client.event.RenderTooltipEvent;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;

/** 玩偶共用 Shift 故事和 Alt 能力交互，各自展示对应内容。 */
@OnlyIn(Dist.CLIENT)
public final class DollTooltipClient {

    private static final int TITLE_COLOR = 0xFFE07D;
    private static final int BODY_COLOR = 0xF5EFE0;
    private static final int HINT_COLOR = 0xD6C38E;
    private static final int READY_COLOR = 0xB6E6AD;
    private static final int FLIGHT_COLOR = 0x9AE6F2;
    private static final String ABILITY = "item.rs_integration.huang_love_doll.ability.";
    private static final String KK = "item.rs_integration.kk_doll.";

    private DollTooltipClient() {}

    public static void registerFactory(RegisterClientTooltipComponentFactoriesEvent event) {
        event.register(LovinTooltipPanel.class, panel -> panel);
        event.register(GooseTooltipPanel.class, panel -> panel);
    }

    @SubscribeEvent
    public static void onItemTooltip(ItemTooltipEvent event) {
        if (event.getItemStack().getItem() instanceof MobModelDollItem) {
            GooseTooltip.appendModel(event.getToolTip(), event.getItemStack());
            return;
        }
        if (RsiItems.PHOEBE_DOLL.isPresent() && event.getItemStack().is(RsiItems.PHOEBE_DOLL.get())) {
            PhoebeClient.tooltip(event.getToolTip(), Screen.hasShiftDown(), Screen.hasAltDown(), showAbilities());
            return;
        }
        if (RsiItems.GOOSE_DOLL.isPresent() && event.getItemStack().is(RsiItems.GOOSE_DOLL.get())) {
            GooseTooltip.append(event.getToolTip(), GooseClient.state(), CuriosAccess.isPresent(),
                    Screen.hasShiftDown(), Screen.hasAltDown(), showAbilities());
            return;
        }
        if (RsiItems.LOVIN_DOLL.isPresent() && event.getItemStack().is(RsiItems.LOVIN_DOLL.get())) {
            LovinTooltip.append(event.getToolTip(), LovinClient.state(), CuriosAccess.isPresent(),
                    Screen.hasShiftDown(), Screen.hasAltDown(), showAbilities());
            return;
        }
        boolean kk = event.getItemStack().is(RsiItems.KK_DOLL.get());
        if (!kk && !(event.getItemStack().getItem() instanceof DollBlockItem)) return;
        List<Component> tooltip = event.getToolTip();
        boolean showAbilities = showAbilities();
        boolean alt = showAbilities && Screen.hasAltDown();
        if (alt) appendAbilities(tooltip, kk);
        appendStory(tooltip, kk, Screen.hasShiftDown());
        if (showAbilities && !alt) {
            tooltip.add(Component.translatable(kk ? KK + "ability.expand" : ABILITY + "expand")
                    .withStyle(s -> s.withColor(HINT_COLOR)));
        }
        if (!kk && CuriosAccess.isPresent()) {
            tooltip.add(Component.translatable(DollTitle.KEY + "hint")
                    .withStyle(s -> s.withColor(HINT_COLOR)));
        }
    }

    @SubscribeEvent
    public static void onTooltipColor(RenderTooltipEvent.Color event) {
        if ((event.getItemStack().getItem() instanceof DollBlockItem
                || event.getItemStack().is(RsiItems.KK_DOLL.get())
                || (RsiItems.GOOSE_DOLL.isPresent() && event.getItemStack().is(RsiItems.GOOSE_DOLL.get())))
                && showAbilities() && Screen.hasAltDown()) {
            event.setBackground(0xF017201C);
            event.setBorderStart(0xFFFFD181);
            event.setBorderEnd(0xFF628C79);
        }
    }

    private static boolean showAbilities() {
        return RSIntegrationConfig.enabled(RSIntegrationConfig.CLIENT_SPEC, RSIntegrationConfig.DOLL_SHOW_ABILITY_TOOLTIP);
    }

    private static void appendAbilities(List<Component> tooltip, boolean kk) {
        tooltip.add(Component.empty());
        tooltip.add(Component.translatable(kk ? KK + "ability.title" : ABILITY + "title")
                .withStyle(s -> s.withColor(TITLE_COLOR).withBold(true)));
        State state = kk ? null : DollFlightClient.localState();
        if (!CuriosAccess.isPresent() || state == State.NO_CURIOS) {
            tooltip.add(line("requires_curios", BODY_COLOR));
            return;
        }
        tooltip.add(line("slots", BODY_COLOR));
        tooltip.add(line("unique", HINT_COLOR));
        if (kk) {
            tooltip.add(Component.translatable(KK + "ability.saturation").withStyle(s -> s.withColor(BODY_COLOR)));
            tooltip.add(line("equip", HINT_COLOR));
        } else {
            appendHuangAbilities(tooltip, state);
        }
    }

    private static void appendHuangAbilities(List<Component> tooltip, State state) {
        Component flightStatus = state == null ? line("checking", HINT_COLOR) : switch (state) {
            case DISABLED -> line("disabled", HINT_COLOR);
            case LOCKED -> line("locked", TITLE_COLOR);
            case UNLOCKED -> line("unlocked", READY_COLOR);
            case EQUIPPED -> line("ready", READY_COLOR);
            case FLYING -> line("flying", FLIGHT_COLOR);
            case NO_CURIOS -> line("requires_curios", HINT_COLOR);
        };
        tooltip.add(Component.translatable(ABILITY + "flight", flightStatus).withStyle(style -> style.withColor(BODY_COLOR)));
        if (state == State.LOCKED) {
            Component title = Component.translatable("advancements.end.elytra.title")
                    .withStyle(style -> style.withColor(TITLE_COLOR));
            tooltip.add(Component.translatable(ABILITY + "requirement", title)
                    .withStyle(style -> style.withColor(HINT_COLOR)));
        } else if (state == State.UNLOCKED) {
            tooltip.add(line("equip", HINT_COLOR));
        } else if (state != null && state.hasWings()) {
            tooltip.add(Component.translatable(ABILITY + "takeoff",
                    Component.keybind("key.jump").withStyle(style -> style.withColor(TITLE_COLOR)))
                    .withStyle(style -> style.withColor(HINT_COLOR)));
        }
        Component visionStatus = DollVisionClient.isUnlocked()
                ? line("vision_awake", READY_COLOR) : line("vision_dormant", HINT_COLOR);
        tooltip.add(Component.translatable(ABILITY + "vision", visionStatus)
                .withStyle(style -> style.withColor(BODY_COLOR)));
    }

    private static Component line(String key, int color) {
        return Component.translatable(ABILITY + key).withStyle(style -> style.withColor(color));
    }

    private static void appendStory(List<Component> tooltip, boolean kk, boolean expanded) {
        if (!expanded) {
            tooltip.add(Component.translatable(DollBlockItem.LORE_PREFIX + "expand")
                    .withStyle(style -> style.withColor(HINT_COLOR)));
            return;
        }

        tooltip.add(Component.empty());
        String lore = kk ? KK + "lore." : DollBlockItem.LORE_PREFIX;
        int count = kk ? 5 : DollBlockItem.LORE_LINE_COUNT;
        if (!kk) {
            tooltip.add(Component.translatable(lore + "title")
                    .withStyle(style -> style.withColor(TITLE_COLOR).withBold(true)));
        }
        for (int line = 1; line <= count; line++) {
            int color = kk ? (line == count ? 0xFFE1A8 : 0xDCEBFA) : BODY_COLOR;
            tooltip.add(Component.translatable(lore + line)
                    .withStyle(style -> style.withColor(color)));
        }
    }
}
