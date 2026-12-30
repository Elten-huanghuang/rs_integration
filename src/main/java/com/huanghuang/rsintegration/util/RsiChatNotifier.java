package com.huanghuang.rsintegration.util;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

import javax.annotation.Nullable;

/**
 * 全模组聊天栏统一通知出口。客户端只需传入本地玩家。
 * 按功能通道统一前缀与等级配色，严格只定向发送给目标在线玩家，避免样式割裂或向离线/无效玩家发消息。
 */
public final class RsiChatNotifier {
    public enum Channel {
        CRAFTING("rsi.chat.prefix"),
        MACHINE("rsi.chat.prefix.machine"),
        QUEST("rsi.chat.prefix.quest"),
        STORAGE("rsi.chat.prefix.storage"),
        LOVIN("rsi.chat.prefix.lovin"),
        PHOEBE("rsi.chat.prefix.phoebe");

        private final String prefixKey;

        Channel(String prefixKey) {
            this.prefixKey = prefixKey;
        }

        public String prefixKey() {
            return prefixKey;
        }
    }

    public enum Level {
        SUCCESS(ChatFormatting.GREEN),
        INFO(ChatFormatting.GRAY),
        WARN(ChatFormatting.YELLOW),
        ERROR(ChatFormatting.RED);

        private final ChatFormatting color;

        Level(ChatFormatting color) {
            this.color = color;
        }

        public ChatFormatting color() {
            return color;
        }
    }

    private RsiChatNotifier() {}

    public static MutableComponent format(Channel channel, Level level, Component body) {
        MutableComponent prefix = Component.translatable(channel.prefixKey())
                .withStyle(ChatFormatting.AQUA);
        return Component.empty().append(prefix).append(" ").append(formatBody(level, body));
    }

    public static MutableComponent format(Channel channel, Level level, String translationKey, Object... args) {
        return format(channel, level, Component.translatable(translationKey, args));
    }

    /** 为快捷栏等无需聊天前缀的位置格式化提示。 */
    public static MutableComponent formatBody(Level level, String translationKey, Object... args) {
        return formatBody(level, Component.translatable(translationKey, args));
    }

    private static MutableComponent formatBody(Level level, Component body) {
        return body.copy().withStyle(level.color());
    }

    public static void send(@Nullable Player player, Channel channel, Level level, @Nullable Component body) {
        if (body != null && canReceive(player)) player.sendSystemMessage(format(channel, level, body));
    }

    /** 用于自带前缀的通知，保留多行样式和交互事件。未发送时调用方可稍后重试。 */
    public static boolean sendFormatted(@Nullable Player player, Component... lines) {
        if (!canReceive(player) || lines.length == 0) return false;
        for (Component line : lines) player.sendSystemMessage(line);
        return true;
    }

    private static boolean canReceive(@Nullable Player player) {
        return player != null && !player.isRemoved()
                && (!(player instanceof ServerPlayer serverPlayer) || !serverPlayer.hasDisconnected());
    }

    public static void sendSuccess(@Nullable ServerPlayer player, Channel channel, Component body) {
        send(player, channel, Level.SUCCESS, body);
    }

    public static void sendSuccess(@Nullable ServerPlayer player, Channel channel, String translationKey, Object... args) {
        send(player, channel, Level.SUCCESS, Component.translatable(translationKey, args));
    }

    public static void sendInfo(@Nullable ServerPlayer player, Channel channel, Component body) {
        send(player, channel, Level.INFO, body);
    }

    public static void sendInfo(@Nullable ServerPlayer player, Channel channel, String translationKey, Object... args) {
        send(player, channel, Level.INFO, Component.translatable(translationKey, args));
    }

    public static void sendWarn(@Nullable ServerPlayer player, Channel channel, Component body) {
        send(player, channel, Level.WARN, body);
    }

    public static void sendWarn(@Nullable ServerPlayer player, Channel channel, String translationKey, Object... args) {
        send(player, channel, Level.WARN, Component.translatable(translationKey, args));
    }

    public static void sendError(@Nullable ServerPlayer player, Channel channel, Component body) {
        send(player, channel, Level.ERROR, body);
    }

    public static void sendError(@Nullable ServerPlayer player, Channel channel, String translationKey, Object... args) {
        send(player, channel, Level.ERROR, Component.translatable(translationKey, args));
    }
}
