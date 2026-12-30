package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.PhoebeState;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

final class PhoebeClient {
    static PhoebeState state;

    private PhoebeClient() {}

    static void register() {
        ClientPacketBridge.bind(PhoebeState.class, next -> state = next);
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> state = null);
    }

    static boolean wearing() { return state != null && state.wearing(); }

    static MutableComponent text(String key, Object... args) {
        return Component.translatable("phoebe.rs_integration." + key, args);
    }

    static String number(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    static List<Component> rewards(PhoebeState s) {
        var r = s.rules();
        return List.of(
                r.speedRate() == 0 ? text("speed.off") :
                        text("speed", number(s.speed()), r.speedCap() > 0 ? number(r.speedCap()) + "%" : "∞"),
                r.luckRate() == 0 ? text("luck.off") :
                        text("luck", number(s.luck()), r.luckCap() > 0 ? number(r.luckCap()) : "∞"),
                r.looting() == 0 ? text("loot.off") :
                        text("loot", s.looting() > 0 ? "✓" : "–", r.looting(), r.biomeThreshold()),
                r.slots() == 0 ? text("slot.off") :
                        text("slot", s.slots() > 0 ? "✓" : "–", r.slots(), r.structureThreshold()));
    }

    static void tooltip(List<Component> lines, boolean shift, boolean alt, boolean abilities) {
        lines.add(text("quote").withStyle(ChatFormatting.AQUA));
        if (state != null) {
            lines.add(text("counts", state.biomes(), state.structures()));
            if (abilities && alt) {
                lines.add(text("rewards").withStyle(ChatFormatting.GOLD));
                lines.addAll(rewards(state));
                lines.add(text("wear").withStyle(ChatFormatting.GRAY));
            } else if (abilities) {
                lines.add(text("alt").withStyle(ChatFormatting.YELLOW));
            }
        }
        if (shift) {
            lines.add(text("story").withStyle(ChatFormatting.GOLD));
            for (int i = 0; i < 8; i++) lines.add(text("story." + i).withStyle(ChatFormatting.GRAY));
        } else lines.add(text("shift").withStyle(ChatFormatting.GRAY));
    }
}
