package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.util.RsiChatNotifier;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * 自动合成相关的统一聊天栏提示出口。
 * 统一前缀与级别配色；在执行链调用机器适配器期间可开启按玩家隔离的错误捕获作用域，
 * 将该玩家的机器具体报错收拢进失败报告，避免聊天栏双发，也不会误截其他玩家消息。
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
        @Nullable private final UUID ownerId;
        @Nullable private Component firstError;
        private boolean closed;

        private ErrorCaptureScope(@Nullable ErrorCaptureScope parent, @Nullable UUID ownerId) {
            this.parent = parent;
            this.ownerId = ownerId;
        }

        private boolean matches(@Nullable ServerPlayer player) {
            return ownerId == null || player == null || ownerId.equals(player.getUUID());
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
        return captureErrors((UUID) null);
    }

    /** 在当前线程开启按玩家隔离的错误捕获作用域，仅捕获目标归属玩家的报错。 */
    public static ErrorCaptureScope captureErrors(@Nullable ServerPlayer owner) {
        return captureErrors(owner == null ? null : owner.getUUID());
    }

    /** 在当前线程开启按玩家 UUID 隔离的错误捕获作用域，避免串台或误截其他玩家报错。 */
    public static ErrorCaptureScope captureErrors(@Nullable UUID ownerId) {
        ErrorCaptureScope scope = new ErrorCaptureScope(ACTIVE_CAPTURE.get(), ownerId);
        ACTIVE_CAPTURE.set(scope);
        return scope;
    }

    @Nullable
    private static ErrorCaptureScope findMatchingScope(@Nullable ServerPlayer player) {
        for (ErrorCaptureScope scope = ACTIVE_CAPTURE.get(); scope != null; scope = scope.parent) {
            if (scope.matches(player)) return scope;
        }
        return null;
    }

    public static MutableComponent format(Level level, Component body) {
        return RsiChatNotifier.format(RsiChatNotifier.Channel.CRAFTING, toSharedLevel(level), body);
    }

    public static MutableComponent format(Level level, String translationKey, Object... args) {
        return format(level, Component.translatable(translationKey, args));
    }

    public static void send(@Nullable ServerPlayer player, Level level, @Nullable Component body) {
        if (body == null) return;
        if (level == Level.ERROR) {
            ErrorCaptureScope scope = findMatchingScope(player);
            if (scope != null) {
                scope.record(body);
                return;
            }
        }
        RsiChatNotifier.send(player, RsiChatNotifier.Channel.CRAFTING, toSharedLevel(level), body);
    }

    private static RsiChatNotifier.Level toSharedLevel(Level level) {
        return switch (level) {
            case SUCCESS -> RsiChatNotifier.Level.SUCCESS;
            case INFO -> RsiChatNotifier.Level.INFO;
            case WARN -> RsiChatNotifier.Level.WARN;
            case ERROR -> RsiChatNotifier.Level.ERROR;
        };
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
