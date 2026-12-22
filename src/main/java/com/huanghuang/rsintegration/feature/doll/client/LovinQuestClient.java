package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.doll.LovinGate;
import dev.ftb.mods.ftblibrary.ui.ScreenWrapper;
import dev.ftb.mods.ftbquests.client.gui.quests.QuestScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** 无论从背包、按键还是书本打开 FTB 任务书，都只统计最终显示的页面。 */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID, value = Dist.CLIENT)
public final class LovinQuestClient {
    private static boolean inBook;

    private LovinQuestClient() {}

    @SubscribeEvent
    public static void initialized(ScreenEvent.Init.Post event) {
        if (!LovinClient.active()) {
            inBook = false;
            return;
        }
        Screen screen = event.getScreen();
        if (!LovinGate.quests() || Minecraft.getInstance().screen != screen) return;
        if (Ftb.isBook(screen)) {
            if (!inBook) {
                inBook = true;
                LovinClient.openBook();
            }
        } else if (inBook && !Ftb.hasBookParent(screen)) {
            inBook = false;
        }
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) {
        // 同步替换任务界面也会触发关闭事件。
        // 等界面稳定后再判断，避免把替换算作重新打开。
        if (inBook && event.phase == TickEvent.Phase.END && Minecraft.getInstance().screen == null) {
            inBook = false;
        }
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        inBook = false;
    }

    /** 提前注册的监听器不直接引用可选的 FTB 类型。 */
    private static final class Ftb {
        static boolean isBook(Screen screen) {
            return screen instanceof ScreenWrapper wrapper && wrapper.getGui() instanceof QuestScreen;
        }

        static boolean hasBookParent(Screen screen) {
            // FTB 子页面可能先打开包装界面，再回到任务书。
            for (int depth = 0; depth < 16 && screen instanceof ScreenWrapper wrapper; depth++) {
                Screen parent = wrapper.getGui().getPrevScreen();
                if (parent == screen) return false;
                if (isBook(parent)) return true;
                screen = parent;
            }
            return false;
        }
    }
}
