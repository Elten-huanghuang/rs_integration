package com.huanghuang.rsintegration.crafting;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;

/**
 * 自动合成相关的统一聊天栏提示出口。
 * 统一前缀与级别配色；在执行链调用机器适配器期间可开启错误捕获作用域，
 * 将机器具体报错收拢进失败报告，避免聊天栏双发。
 */
public final class CraftChatNotifier {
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

    private static final ThreadLocal<ErrorCaptureScope> ACTIVE_CAPTURE = new ThreadLocal<>();

    public static final class ErrorCaptureScope implements AutoCloseable {
        @Nullable private final ErrorCaptureScope parent;
        @Nullable private Component firstError;
        private boolean closed;

        private ErrorCaptureScope(@Nullable ErrorCaptureScope parent) {
            this.parent = parent;
        }

        private void record(Component body) {
            if (firstError == null) firstError = body.copy();
        }

        @Nullable
        public Component firstError() {
            return firstError == null ? null : firstError.copy();
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (parent == null) ACTIVE_CAPTURE.remove();
            else ACTIVE_CAPTURE.set(parent);
        }
    }

    private CraftChatNotifier() {}

    /** 在当前线程开启错误捕获作用域：期间 sendError 不直接发聊天栏，仅保留首条具体错误。 */
    public static ErrorCaptureScope captureErrors() {
        ErrorCaptureScope scope = new ErrorCaptureScope(ACTIVE_CAPTURE.get());
        ACTIVE_CAPTURE.set(scope);
        return scope;
    }

    public static MutableComponent format(Level level, Component body) {
        MutableComponent prefix = Component.translatable("rsi.chat.prefix")
                .withStyle(ChatFormatting.AQUA);
        MutableComponent content = body.copy().withStyle(level.color());
        return Component.empty().append(prefix).append(" ").append(content);
    }

    public static MutableComponent format(Level level, String translationKey, Object... args) {
        return format(level, Component.translatable(translationKey, args));
    }

    public static void send(@Nullable ServerPlayer player, Level level, @Nullable Component body) {
        if (body == null) return;
        if (level == Level.ERROR) {
            ErrorCaptureScope scope = ACTIVE_CAPTURE.get();
            if (scope != null) {
                scope.record(body);
                return;
            }
        }
        if (player == null || player.hasDisconnected() || player.isRemoved()) return;
        player.sendSystemMessage(format(level, body));
    }

    public static void sendSuccess(@Nullable ServerPlayer player, Component body) {
        send(player, Level.SUCCESS, body);
    }

    public static void sendSuccess(@Nullable ServerPlayer player, String translationKey, Object... args) {
        send(player, Level.SUCCESS, Component.translatable(translationKey, args));
    }

    public static void sendInfo(@Nullable ServerPlayer player, Component body) {
        send(player, Level.INFO, body);
    }

    public static void sendInfo(@Nullable ServerPlayer player, String translationKey, Object... args) {
        send(player, Level.INFO, Component.translatable(translationKey, args));
    }

    public static void sendWarn(@Nullable ServerPlayer player, Component body) {
        send(player, Level.WARN, body);
    }

    public static void sendWarn(@Nullable ServerPlayer player, String translationKey, Object... args) {
        send(player, Level.WARN, Component.translatable(translationKey, args));
    }

    public static void sendError(@Nullable ServerPlayer player, Component body) {
        send(player, Level.ERROR, body);
    }

    public static void sendError(@Nullable ServerPlayer player, String translationKey, Object... args) {
        send(player, Level.ERROR, Component.translatable(translationKey, args));
    }
}
