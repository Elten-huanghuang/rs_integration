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

/** FTB Quests opens from the inventory, a key binding or a book. Count the resulting screen only. */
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
        // Closing is also posted when a sync replaces the current QuestScreen with a new one.
        // Wait for the final screen instead of counting that transition as a close/reopen.
        if (inBook && event.phase == TickEvent.Phase.END && Minecraft.getInstance().screen == null) {
            inBook = false;
        }
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        inBook = false;
    }

    /** Keep optional FTB descriptors out of the eagerly registered subscriber. */
    private static final class Ftb {
        static boolean isBook(Screen screen) {
            return screen instanceof ScreenWrapper wrapper && wrapper.getGui() instanceof QuestScreen;
        }

        static boolean hasBookParent(Screen screen) {
            // FTB child pages can open their own wrapper and then return to the book.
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
