package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.api.RSIItemRetrievalInput;
import com.huanghuang.rsintegration.client.input.RSIKeyBindings;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.jei.support.JeiCheatDropPacket;
import com.huanghuang.rsintegration.mods.jei.support.JeiStoragePullPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.mojang.blaze3d.platform.InputConstants;
import dev.emi.emi.api.EmiApi;
import dev.emi.emi.config.EmiConfig;
import dev.emi.emi.screen.EmiScreenManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.lang.reflect.Field;

/** 对着 EMI 侧边栏悬停物品按快捷键，直接从存储拉取或作弊丢出（复用现有网络协议）。 */
public final class EmiStorageShortcuts {
    private static boolean registered;

    private EmiStorageShortcuts() {}

    public static void register() {
        if (registered) return;
        registered = true;
        MinecraftForge.EVENT_BUS.register(EmiStorageShortcuts.class);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (handleInput(event.getScreen(), InputConstants.Type.MOUSE.getOrCreate(event.getButton()),
                (int) Math.floor(event.getMouseX()), (int) Math.floor(event.getMouseY()))) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        int mouseX = (int) Math.floor(mc.mouseHandler.xpos() * mc.getWindow().getGuiScaledWidth()
                / Math.max(1, mc.getWindow().getScreenWidth()));
        int mouseY = (int) Math.floor(mc.mouseHandler.ypos() * mc.getWindow().getGuiScaledHeight()
                / Math.max(1, mc.getWindow().getScreenHeight()));
        if (handleInput(event.getScreen(), InputConstants.getKey(event.getKeyCode(), event.getScanCode()),
                mouseX, mouseY)) {
            event.setCanceled(true);
        }
    }

    private static boolean handleInput(Screen screen, InputConstants.Key input, int mouseX, int mouseY) {
        boolean pull = matches(RSIKeyBindings.KEY_JEI_PULL_STORAGE, input);
        boolean drop = matches(RSIKeyBindings.KEY_JEI_DROP, input);
        if (!pull && !drop) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || screen == null || hasTextFocus(screen) || RecipeBrowserBridge.hasSearchFocus()) {
            return false;
        }
        boolean enabled = ClientSyncedConfig.isSynced()
                ? ClientSyncedConfig.ENABLE_JEI : RSIntegrationConfig.ENABLE_JEI.get();
        if (!enabled) return false;

        var interaction = EmiApi.getHoveredStack(mouseX, mouseY, false);
        if (!(interaction instanceof EmiScreenManager.SidebarEmiStackInteraction) || interaction.isEmpty()) return false;
        ItemStack stack = RSEmiPlugin.firstItemStack(interaction.getStack());
        if (stack.isEmpty()) return false;

        var connection = mc.getConnection();
        if (connection == null || !NetworkHandler.CHANNEL.isRemotePresent(connection.getConnection())) {
            return false;
        }

        int count = stack.getMaxStackSize();
        if (count <= 0) return false;
        ItemStack request = stack.copyWithCount(count);
        if (pull) {
            if (RSIItemRetrievalInput.dispatch(new RSIItemRetrievalInput.Context(
                    new RSIItemRetrievalInput.Jei(screen), request, input,
                    RSIItemRetrievalInput.Modifiers.current()))) {
                return true;
            }
            NetworkHandler.CHANNEL.sendToServer(new JeiStoragePullPacket(request));
            return true;
        }
        if (!isEmiCheatEnabled(mc.player)) return false;
        NetworkHandler.CHANNEL.sendToServer(new JeiCheatDropPacket(request));
        return true;
    }

    /** 兼容 EMI 1.1.20（boolean）与 1.1.24+（CheatMode 枚举）。 */
    static boolean isEmiCheatEnabled(Player player) {
        try {
            Field field = EmiConfig.class.getField("cheatMode");
            Object value = field.get(null);
            if (value instanceof Boolean flag) return flag;
            if (value instanceof Enum<?> mode) {
                return "TRUE".equals(mode.name())
                        || ("CREATIVE".equals(mode.name()) && player != null && player.isCreative());
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // 无法读取时不启用作弊丢出。
        }
        return false;
    }

    private static boolean matches(KeyMapping mapping, InputConstants.Key input) {
        return mapping != null && !mapping.isUnbound() && mapping.isActiveAndMatches(input);
    }

    private static boolean hasTextFocus(Screen screen) {
        GuiEventListener focused = screen.getFocused();
        while (focused != null) {
            if (focused instanceof EditBox) return true;
            for (Class<?> type = focused.getClass(); type != null; type = type.getSuperclass()) {
                if (type.getSimpleName().endsWith("EditBox")
                        || type.getSimpleName().endsWith("TextField")) return true;
            }
            GuiEventListener next = focused instanceof ContainerEventHandler container
                    ? container.getFocused() : null;
            if (next == focused) break;
            focused = next;
        }
        return false;
    }
}
