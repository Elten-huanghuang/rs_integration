package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.doll.DollBlockItem;
import com.huanghuang.rsintegration.feature.doll.DollFlightSync.State;
import com.huanghuang.rsintegration.feature.doll.DollTitle;
import com.huanghuang.rsintegration.util.CuriosAccess;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderTooltipEvent;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;

/** 晃晃玩偶的 Shift 故事与 Alt 能力面板。 */
@OnlyIn(Dist.CLIENT)
public final class DollTooltipClient {

    private static final int TITLE_COLOR = 0xFFE07D;
    private static final int BODY_COLOR = 0xF5EFE0;
    private static final int HINT_COLOR = 0xD6C38E;
    private static final int READY_COLOR = 0xB6E6AD;
    private static final int FLIGHT_COLOR = 0x9AE6F2;
    private static final String ABILITY = "item.rs_integration.huang_love_doll.ability.";

    private DollTooltipClient() {}

    @SubscribeEvent
    public static void onItemTooltip(ItemTooltipEvent event) {
        if (!(event.getItemStack().getItem() instanceof DollBlockItem)) return;
        boolean showAbilities = showAbilities();
        if (showAbilities && Screen.hasAltDown()) {
            appendAbilities(event.getToolTip(), DollFlightClient.localState());
        }
        appendStory(event.getToolTip(), Screen.hasShiftDown());
        if (showAbilities && !Screen.hasAltDown()) {
            event.getToolTip().add(line("expand", HINT_COLOR));
        }
        if (CuriosAccess.isPresent()) {
            event.getToolTip().add(Component.translatable(DollTitle.KEY + "hint")
                    .withStyle(s -> s.withColor(HINT_COLOR)));
        }
    }

    @SubscribeEvent
    public static void onTooltipColor(RenderTooltipEvent.Color event) {
        if (event.getItemStack().getItem() instanceof DollBlockItem && showAbilities() && Screen.hasAltDown()) {
            event.setBackground(0xF017201C);
            event.setBorderStart(0xFFFFD181);
            event.setBorderEnd(0xFF628C79);
        }
    }

    private static boolean showAbilities() {
        return RSIntegrationConfig.enabled(RSIntegrationConfig.CLIENT_SPEC, RSIntegrationConfig.DOLL_SHOW_ABILITY_TOOLTIP);
    }

    private static void appendAbilities(List<Component> tooltip, State state) {
        tooltip.add(Component.empty());
        tooltip.add(Component.translatable(ABILITY + "title").withStyle(style -> style.withColor(TITLE_COLOR).withBold(true)));
        tooltip.add(line(state == State.NO_CURIOS ? "requires_curios" : "slots", BODY_COLOR));
        if (state == State.NO_CURIOS) return;
        tooltip.add(line("unique", HINT_COLOR));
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

    static void appendStory(List<Component> tooltip, boolean expanded) {
        String lore = DollBlockItem.LORE_PREFIX;
        if (!expanded) {
            tooltip.add(Component.translatable(lore + "expand")
                    .withStyle(style -> style.withColor(HINT_COLOR)));
            return;
        }

        tooltip.add(Component.empty());
        tooltip.add(Component.translatable(lore + "title")
                .withStyle(style -> style.withColor(TITLE_COLOR).withBold(true)));
        for (int line = 1; line <= DollBlockItem.LORE_LINE_COUNT; line++) {
            tooltip.add(Component.translatable(lore + line)
                    .withStyle(style -> style.withColor(BODY_COLOR)));
        }
    }
}
