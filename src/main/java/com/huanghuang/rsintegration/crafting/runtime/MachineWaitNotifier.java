package com.huanghuang.rsintegration.crafting.runtime;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;

/** 整条合成链只发送一次可恢复等待提示，避免反复补能造成聊天栏刷屏。 */
public final class MachineWaitNotifier {
    private boolean notified;

    public void notifyWait(ServerPlayer player, @Nullable Component reason) {
        if (notified || player == null || reason == null) return;
        notified = true;
        CraftChatNotifier.sendWarn(player, reason);
    }
}
