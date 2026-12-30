package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.DollTitle;
import com.huanghuang.rsintegration.feature.doll.DollTitles.State;
import com.huanghuang.rsintegration.feature.doll.DollTitles.Update;
import com.huanghuang.rsintegration.feature.doll.GooseTitle;
import com.huanghuang.rsintegration.feature.doll.LovinTitle;
import com.huanghuang.rsintegration.feature.doll.PhoebeTitle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderNameTagEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

public final class DollTitleClient {
    private static State local;

    private DollTitleClient() {}

    static void openScreen() {
        Minecraft.getInstance().pushGuiLayer(new DollTitleScreen(() -> local));
    }

    static void accept(Update update) {
        Minecraft client = Minecraft.getInstance();
        local = update.state().unlocked() == 0 ? null : update.state();
        if (local == null && client.screen instanceof DollTitleScreen screen) screen.onClose();
        for (DollTitle tier : DollTitle.TIERS) {
            if (tier.available(update.newlyUnlocked())) {
                SystemToast.add(client.getToasts(), SystemToast.SystemToastIds.TUTORIAL_HINT,
                        Component.translatable(DollTitle.KEY + "unlocked"), tier.label());
            }
        }
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        local = null;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onChat(ClientChatReceivedEvent.Player event) {
        // 只处理普通公聊的显示组件。正文沿用客户端过滤后的对象，避免读取签名原文。
        Component message = event.getMessage();
        if (!(message.getContents() instanceof TranslatableContents tr) || !tr.getKey().equals("chat.type.text")) return;
        Object[] args = tr.getArgs();
        if (args.length != 2 || !(args[0] instanceof Component sender) || !(args[1] instanceof Component body)) return;
        DollTitle tier = DollTitle.displayedIn(sender);
        MutableComponent styled;
        if (tier != DollTitle.HIDDEN) {
            styled = tier.chatName(sender);
        } else {
            int lovin = LovinTitle.displayedIn(sender);
            if (lovin != LovinTitle.HIDDEN) {
                styled = LovinTitle.chatName(lovin, sender);
            } else {
                int goose = GooseTitle.displayedIn(sender);
                if (goose >= 0) {
                    styled = GooseTitle.chatName(goose, sender);
                } else {
                    int phoebe = PhoebeTitle.displayedIn(sender);
                    if (phoebe < 0) return;
                    styled = PhoebeTitle.chatName(phoebe, sender);
                }
            }
        }
        styled.setStyle(message.getStyle()).append(" ").append(body);
        message.getSiblings().forEach(styled::append);
        event.setMessage(styled);
    }

    @SubscribeEvent
    public static void onNameTag(RenderNameTagEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        var connection = Minecraft.getInstance().getConnection();
        if (connection == null) return;
        var info = connection.getPlayerInfo(player.getUUID());
        if (info == null) return;
        // 只取服务器写入的头衔，保留名牌原有的队伍、昵称和可见性。
        Component tab = info.getTabListDisplayName();
        if (tab == null) return;
        DollTitle tier = DollTitle.displayedIn(tab);
        if (tier != DollTitle.HIDDEN) {
            event.setContent(tier.prefix(event.getContent(), player.getScoreboardName()));
        } else {
            int lovin = LovinTitle.displayedIn(tab);
            if (lovin != LovinTitle.HIDDEN) {
                event.setContent(LovinTitle.prefix(lovin, event.getContent(), player.getScoreboardName()));
            } else {
                int goose = GooseTitle.displayedIn(tab);
                if (goose != GooseTitle.HIDDEN) {
                    event.setContent(GooseTitle.prefix(goose, event.getContent(), player.getScoreboardName()));
                } else {
                    int phoebe = PhoebeTitle.displayedIn(tab);
                    if (phoebe >= 0) event.setContent(PhoebeTitle.prefix(phoebe, event.getContent(), player.getScoreboardName()));
                }
            }
        }
    }
}
