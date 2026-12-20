package com.huanghuang.rsintegration.feature.reforging.client;

import com.huanghuang.rsintegration.feature.reforging.ReforgingRestockRequestPacket;
import com.huanghuang.rsintegration.feature.reforging.ReforgingRestockResultPacket;
import com.huanghuang.rsintegration.feature.restock.client.RestockStrip;
import com.huanghuang.rsintegration.feature.restock.client.RestockToastRenderer;
import com.huanghuang.rsintegration.feature.restock.client.RestockToastRenderer.BannerStyle;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Set;

public final class ReforgingRestockClient {
    private static final ResourceLocation SIGIL_ID = ResourceLocation.fromNamespaceAndPath("apotheosis", "sigil_of_rebirth");
    private static final Set<String> SUPPORTED_SCREENS = Set.of(
            "dev.shadowsoffire.apotheosis.adventure.affix.reforging.ReforgingScreen",
            "com.ianm1647.ancientreforging.screen.AncientReforgingScreen");
    private static boolean initialized;
    private static ReforgingRestockResultPacket last;
    private static long visibleUntil;
    private static long lastRequestAt;
    private static boolean suppressNextRefresh;

    private ReforgingRestockClient() {}

    public static void init() {
        if (!initialized) {
            initialized = true;
            MinecraftForge.EVENT_BUS.register(ReforgingRestockClient.class);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void keyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!SUPPORTED_SCREENS.contains(event.getScreen().getClass().getName())
                || event.getKeyCode() != GLFW.GLFW_KEY_SPACE || event.getModifiers() != 0) return;
        event.setCanceled(true);
        request();
    }

    private static void request() {
        long now = System.currentTimeMillis();
        if (now - lastRequestAt < 250L) return;
        lastRequestAt = now;
        suppressNextRefresh = true;
        PacketRegistrar.sendToServer(new ReforgingRestockRequestPacket());
    }

    public static boolean consumeRefreshSuppression() {
        if (!suppressNextRefresh) return false;
        suppressNextRefresh = false;
        return true;
    }

    public static void accept(ReforgingRestockResultPacket result) {
        if (Minecraft.getInstance().player == null) return;
        suppressNextRefresh = false;
        last = result;
        visibleUntil = System.currentTimeMillis() + 4500L;
        if (result.missing() > 0) RestockToastRenderer.bookmarkIfMissing(sigilStack().copy());
        RestockToastRenderer.playFeedbackSound(result.missing() == 0);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void click(ScreenEvent.MouseButtonPressed.Pre event) {
        if (SUPPORTED_SCREENS.contains(event.getScreen().getClass().getName()) && !sigilStack().isEmpty())
            RestockStrip.click(event, 2, true, ReforgingRestockClient::request);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void render(ScreenEvent.Render.Post event) {
        if (!SUPPORTED_SCREENS.contains(event.getScreen().getClass().getName())) return;
        ItemStack sigil = sigilStack();
        if (!sigil.isEmpty()) RestockStrip.draw(event, 2, sigil, null);
        if (last == null || System.currentTimeMillis() >= visibleUntil) return;
        List<RestockToastRenderer.Icon> icons = !sigil.isEmpty() && (last.inserted() > 0 || last.missing() > 0)
                ? List.of(new RestockToastRenderer.Icon(sigil, last.inserted() > 0 && last.missing() == 0
                        ? "+" + last.inserted() : (last.missing() > 0 ? "-" + last.missing() : null)))
                : List.of();
        RestockToastRenderer.renderBanner(event.getGuiGraphics(), event.getScreen(), message(last),
                last.status() == ReforgingRestockResultPacket.Status.COMPLETE, icons, BannerStyle.REFORGING);
    }

    private static Component message(ReforgingRestockResultPacket r) {
        return switch (r.status()) {
            case COMPLETE -> Component.translatable("rsi.reforging.restock.complete", r.inserted());
            case PARTIAL -> Component.translatable("rsi.reforging.restock.partial", r.inserted(), r.missing());
            case NO_NETWORK -> Component.translatable("rsi.reforging.restock.no_network", r.missing());
            case NO_PERMISSION -> Component.translatable("rsi.reforging.restock.no_permission", r.missing());
            case INVALID -> Component.translatable("rsi.reforging.restock.invalid");
        };
    }

    private static ItemStack sigil;

    private static ItemStack sigilStack() {
        if (sigil != null) return sigil;
        var item = ForgeRegistries.ITEMS.getValue(SIGIL_ID);
        sigil = item == null ? ItemStack.EMPTY : new ItemStack(item);
        return sigil;
    }
}
