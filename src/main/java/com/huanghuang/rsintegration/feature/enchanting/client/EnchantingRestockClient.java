package com.huanghuang.rsintegration.feature.enchanting.client;

import com.huanghuang.rsintegration.feature.enchanting.EnchantingRestockRequestPacket;
import com.huanghuang.rsintegration.feature.enchanting.EnchantingRestockResultPacket;
import com.huanghuang.rsintegration.feature.restock.client.RestockStrip;
import com.huanghuang.rsintegration.feature.restock.client.RestockToastRenderer;
import com.huanghuang.rsintegration.feature.restock.client.RestockToastRenderer.BannerStyle;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.lwjgl.glfw.GLFW;

import java.util.List;

public final class EnchantingRestockClient {
    private static EnchantingRestockResultPacket last;
    private static long visibleUntil;
    private static boolean initialized;
    private static final ItemStack LAPIS = new ItemStack(Items.LAPIS_LAZULI);

    private EnchantingRestockClient() {}

    public static void init() {
        if (!initialized) {
            initialized = true;
            MinecraftForge.EVENT_BUS.register(EnchantingRestockClient.class);
        }
    }

    public static void accept(EnchantingRestockResultPacket result) {
        last = result;
        visibleUntil = System.currentTimeMillis() + 4500L;
        if (result.missing() > 0) RestockToastRenderer.bookmarkIfMissing(new ItemStack(Items.LAPIS_LAZULI));
        RestockToastRenderer.playFeedbackSound(result.status() == EnchantingRestockResultPacket.Status.COMPLETE);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void keyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!(event.getScreen() instanceof EnchantmentScreen)
                || event.getKeyCode() != GLFW.GLFW_KEY_SPACE || event.getModifiers() != 0) return;
        PacketRegistrar.sendToServer(new EnchantingRestockRequestPacket());
        event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void click(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getScreen() instanceof EnchantmentScreen)
            RestockStrip.click(event, 1, true, () -> PacketRegistrar.sendToServer(new EnchantingRestockRequestPacket()));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void render(ScreenEvent.Render.Post event) {
        if (!(event.getScreen() instanceof EnchantmentScreen)) return;
        RestockStrip.draw(event, 1, LAPIS, null);
        if (last == null || System.currentTimeMillis() >= visibleUntil) return;
        var icon = new RestockToastRenderer.Icon(LAPIS, last.missing() > 0 ? "-" + last.missing() : null);
        RestockToastRenderer.renderBanner(event.getGuiGraphics(), event.getScreen(), message(last),
                last.status() == EnchantingRestockResultPacket.Status.COMPLETE, List.of(icon), BannerStyle.ENCHANTING);
    }

    private static Component message(EnchantingRestockResultPacket r) {
        return switch (r.status()) {
            case COMPLETE -> r.inserted() == 0
                    ? Component.translatable("rsi.enchanting.restock.full")
                    : Component.translatable("rsi.enchanting.restock.complete", r.inserted());
            case PARTIAL -> Component.translatable("rsi.enchanting.restock.partial", r.inserted(), r.missing());
            case NO_NETWORK -> Component.translatable("rsi.enchanting.restock.no_network");
            case NO_PERMISSION -> Component.translatable("rsi.enchanting.restock.no_permission");
            case INVALID -> Component.translatable("rsi.enchanting.restock.invalid");
        };
    }
}
