package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;

/**
 * 客户端自动合成聊天栏统一输出口，避免各界面混用 displayClientMessage 与 gui.getChat().addMessage。
 */
@OnlyIn(Dist.CLIENT)
public final class CraftClientChat {
    private CraftClientChat() {}

    public static void send(CraftChatNotifier.Level level, @Nullable Component body) {
        if (body == null) return;
        sendRaw(CraftChatNotifier.format(level, body));
    }

    public static void sendSuccess(Component body) {
        send(CraftChatNotifier.Level.SUCCESS, body);
    }

    public static void sendWarn(Component body) {
        send(CraftChatNotifier.Level.WARN, body);
    }

    public static void sendWarn(String translationKey, Object... args) {
        send(CraftChatNotifier.Level.WARN, Component.translatable(translationKey, args));
    }

    public static void sendError(Component body) {
        send(CraftChatNotifier.Level.ERROR, body);
    }

    public static void sendError(String translationKey, Object... args) {
        send(CraftChatNotifier.Level.ERROR, Component.translatable(translationKey, args));
    }

    public static void sendRaw(@Nullable Component formattedMessage) {
        if (formattedMessage == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null && minecraft.gui != null) {
            minecraft.gui.getChat().addMessage(formattedMessage);
        }
    }
}
