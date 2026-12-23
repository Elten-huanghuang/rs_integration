package com.huanghuang.rsintegration.feature.villager.client;

import com.huanghuang.rsintegration.feature.restock.client.RestockStrip;
import com.huanghuang.rsintegration.feature.restock.client.RestockToastRenderer;
import com.huanghuang.rsintegration.feature.restock.client.RestockToastRenderer.BannerStyle;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockRequestPacket;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockResultPacket;
import com.huanghuang.rsintegration.mixin.minecraft.accessor.MerchantScreenAccessor;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraftforge.event.TickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.lwjgl.glfw.GLFW;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

public final class VillagerRestockClient {
    private static VillagerRestockResultPacket last;
    private static long visibleUntil;
    private static boolean initialized;
    private static MerchantScreen trading;
    private static MerchantOffer selectedOffer;
    private static int selectedIndex;
    private static boolean submitted;
    private static final Refill refill = new Refill();
    private static final Set<MerchantScreen> SELECTED_SCREENS = Collections.newSetFromMap(new WeakHashMap<>());

    private VillagerRestockClient() {}

    public static void init() {
        if (!initialized) {
            initialized = true;
            MinecraftForge.EVENT_BUS.register(VillagerRestockClient.class);
        }
    }

    public static void accept(VillagerRestockResultPacket result) {
        if (refill.pending() && trading == null) refill.reset();
        else if (trading != null && refill.pending()) {
            // 服务端先同步槽位再返回补货结果。“不足一组”仍可能足够完成多笔。
            if (refill.accept(result)) return;
            stop();
        }
        last = result;
        visibleUntil = System.currentTimeMillis() + 4500L;
        for (var missing : result.missing()) RestockToastRenderer.bookmarkIfMissing(missing.stack());
        RestockToastRenderer.playFeedbackSound(result.missing().isEmpty());
    }

    public static void markTradeSelected(MerchantScreen screen) {
        SELECTED_SCREENS.add(screen);
        if (trading != null && (screen != trading || selected(screen) != selectedIndex)) stop();
    }

    private static void stop() {
        trading = null;
        selectedOffer = null;
        submitted = false;
        if (!refill.pending()) refill.reset();
    }

    @SubscribeEvent
    public static void close(ScreenEvent.Closing event) {
        if (event.getScreen() == trading) stop();
        if (event.getScreen() instanceof MerchantScreen screen) SELECTED_SCREENS.remove(screen);
    }

    enum Decision { STOP, WAIT, MOVE, RESTOCK }

    static Decision decide(MerchantOffer expected, MerchantOffer active, ItemStack result, boolean sent) {
        if (expected.isOutOfStock()) return Decision.STOP;
        if (result.isEmpty()) return Decision.WAIT;
        if (sent || active != expected || !ItemStack.matches(expected.getResult(), result)) return Decision.STOP;
        return Decision.MOVE;
    }

    static boolean paymentReady(MerchantOffer offer, ItemStack first, ItemStack second) {
        if (offer == null || offer.getCostA().isEmpty()) return false;
        ItemStack a = first.copy(), b = second.copy();
        return offer.take(a, b) || offer.take(b, a);
    }

    static boolean canAcceptOneResult(Iterable<ItemStack> inventory, ItemStack result) {
        if (result == null || result.isEmpty()) return false;
        int need = result.getCount();
        int limit = Math.min(64, result.getMaxStackSize());
        for (ItemStack stack : inventory) {
            if (stack.isEmpty()) need -= limit;
            else if (result.isStackable() && ItemStack.isSameItemSameTags(stack, result)) {
                need -= Math.max(0, Math.min(limit, stack.getMaxStackSize()) - stack.getCount());
            }
            if (need <= 0) return true;
        }
        return false;
    }

    static final class Refill {
        private int ticks;
        private boolean resolved;

        void reset() {
            ticks = 0;
            resolved = false;
        }

        boolean pending() { return ticks > 0 && !resolved; }

        boolean accept(VillagerRestockResultPacket result) {
            if (!pending() || (result.status() != VillagerRestockResultPacket.Status.COMPLETE
                    && result.status() != VillagerRestockResultPacket.Status.PARTIAL)
                    || result.inventoryCount() + result.rsCount() <= 0) return false;
            resolved = true;
            ticks = 10;
            return true;
        }

        void advanceIdle() {
            if (pending() && --ticks <= 0) reset();
        }

        // 没有回包或回包后仍未出现交易产物时停止，不再次取物。
        Decision next(boolean hasResult, boolean paid) {
            if (pending()) return --ticks > 0 ? Decision.WAIT : Decision.STOP;
            if (hasResult) return Decision.MOVE;
            if (resolved || paid) {
                if (!resolved) {
                    resolved = true;
                    ticks = 10;
                }
                return --ticks > 0 ? Decision.WAIT : Decision.STOP;
            }
            ticks = 100;
            return Decision.RESTOCK;
        }
    }

    // 一次快速移动会连续成交。只检查第一笔时，末笔可能被全额扣款却只放入部分产物。
    static boolean fitsBatch(Iterable<ItemStack> inventory, MerchantOffers offers, int index,
                             ItemStack first, ItemStack second) {
        MerchantOffer offer = offers.get(index);
        if (offer.getCostA().isEmpty() || offer.isOutOfStock()) return false;
        ItemStack result = offer.getResult();
        int limit = Math.min(64, result.getMaxStackSize());
        if (result.isEmpty() || result.getCount() > limit) return false;
        ItemStack a = first.copy(), b = second.copy();
        int trades = 0;
        int remaining = offer.getMaxUses() - offer.getUses();
        // 原版每笔都重新匹配付款顺序，首行还可能匹配到其他同产物交易。
        while (offer.take(a, b) || offer.take(b, a)) {
            trades++;
            if (index == 0) {
                var next = offers.getRecipeFor(a, b, index);
                if (next == null || next.isOutOfStock() || next == offer && trades >= remaining) {
                    next = offers.getRecipeFor(b, a, index);
                }
                if (next != offer) {
                    if (next != null && !next.isOutOfStock() && ItemStack.isSameItem(next.getResult(), result)) return false;
                    break;
                }
            }
            if (trades >= remaining) break;
        }
        if (trades == 0) return false;
        long needed = (long) result.getCount() * trades;
        for (ItemStack stack : inventory) {
            if (stack.isEmpty()) needed -= limit;
            else if (result.isStackable() && ItemStack.isSameItemSameTags(stack, result)) {
                needed -= Math.max(0, limit - stack.getCount());
            }
            if (needed <= 0) return true;
        }
        return false;
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (trading == null) {
            refill.advanceIdle();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        var menu = trading.getMenu();
        if (mc.screen != trading || mc.player == null || mc.gameMode == null || mc.player.containerMenu != menu
                || !menu.getCarried().isEmpty() || selected(trading) != selectedIndex
                || menu.getOffers().get(selectedIndex) != selectedOffer
                || !(menu.getSlot(2).container instanceof MerchantContainer container)) {
            stop();
            return;
        }
        ItemStack result = menu.getSlot(2).getItem();
        boolean ready = paymentReady(selectedOffer, menu.getSlot(0).getItem(), menu.getSlot(1).getItem());
        if (result.isEmpty() && !ready) {
            if (!canAcceptOneResult(mc.player.getInventory().items, selectedOffer.getResult())) {
                stop();
                return;
            }
            Decision action = refill.next(false, false);
            if (action == Decision.WAIT) return;
            if (action == Decision.STOP) {
                stop();
                return;
            }
            if (action == Decision.RESTOCK) {
                PacketRegistrar.sendToServer(new VillagerRestockRequestPacket(selectedIndex));
                return;
            }
        }
        Decision decision = decide(selectedOffer, container.getActiveOffer(), result, submitted);
        if (decision == Decision.STOP) {
            stop();
            return;
        }
        if (decision == Decision.WAIT) return;
        if (!fitsBatch(mc.player.getInventory().items, menu.getOffers(), selectedIndex,
                menu.getSlot(0).getItem(), menu.getSlot(1).getItem())) {
            stop();
            return;
        }
        refill.reset();
        submitted = true;
        mc.gameMode.handleInventoryMouseClick(menu.containerId, 2, 0, ClickType.QUICK_MOVE, mc.player);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void keyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!(event.getScreen() instanceof MerchantScreen screen)
                || event.getKeyCode() != GLFW.GLFW_KEY_SPACE || event.getModifiers() != 0
                || !SELECTED_SCREENS.contains(screen)) return;
        if (trading == screen) {
            event.setCanceled(true);
            return;
        }
        PacketRegistrar.sendToServer(new VillagerRestockRequestPacket(((MerchantScreenAccessor) screen).rsIntegration$getShopItem()));
    }

    private static int selected(MerchantScreen screen) {
        if (!SELECTED_SCREENS.contains(screen)) return -1;
        int index = ((MerchantScreenAccessor) screen).rsIntegration$getShopItem();
        return index < screen.getMenu().getOffers().size() ? index : -1;
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void click(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!(event.getScreen() instanceof MerchantScreen screen)) return;
        int index = selected(screen);
        if (index < 0) return;
        var offer = screen.getMenu().getOffers().get(index);
        if (RestockStrip.click(event, 0, offer)) {
            if (trading == screen) stop();
            else if (!offer.isOutOfStock() && !refill.pending()) {
                trading = screen;
                selectedIndex = index;
                selectedOffer = offer;
                submitted = false;
                refill.reset();
            }
        } else if (event.isCanceled() && event.getButton() == 0) stop();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void render(ScreenEvent.Render.Post event) {
        if (!(event.getScreen() instanceof MerchantScreen screen)) return;
        int index = selected(screen);
        var offer = index >= 0 ? screen.getMenu().getOffers().get(index) : null;
        RestockStrip.draw(event, 0, offer == null ? ItemStack.EMPTY : offer.getCostA(), offer, screen == trading);
        if (last == null || System.currentTimeMillis() >= visibleUntil) return;
        var icons = last.missing().stream()
                .map(m -> new RestockToastRenderer.Icon(m.stack(), "-" + m.count())).toList();
        RestockToastRenderer.renderBanner(event.getGuiGraphics(), event.getScreen(), message(last),
                last.status() == VillagerRestockResultPacket.Status.COMPLETE, icons, BannerStyle.VILLAGER);
    }

    private static Component message(VillagerRestockResultPacket r) {
        return switch (r.status()) {
            case COMPLETE -> Component.translatable("rsi.villager.restock.complete", r.inventoryCount(), r.rsCount());
            case PARTIAL -> Component.translatable("rsi.villager.restock.partial");
            case NO_NETWORK -> Component.translatable("rsi.villager.restock.no_network");
            case NO_PERMISSION -> Component.translatable("rsi.villager.restock.no_permission");
            case INVALID -> Component.translatable("rsi.villager.restock.invalid");
        };
    }
}
