package com.huanghuang.rsintegration.feature.villager.client;

import com.huanghuang.rsintegration.feature.restock.client.RestockToastRenderer;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockRequestPacket;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockResultPacket;
import com.huanghuang.rsintegration.mixin.minecraft.accessor.MerchantScreenAccessor;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.lwjgl.glfw.GLFW;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

public final class VillagerRestockClient {
    private record Feedback(Component text, boolean success, List<RestockToastRenderer.Icon> icons, long visibleUntil) {}

    private static Feedback feedback;
    private static boolean initialized;
    private static MerchantScreen trading;
    private static MerchantOffer selectedOffer;
    private static int selectedIndex;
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
        if (!refill.pending()) return;
        if (refill.cancelled) {
            refill.reset();
            return;
        }
        if (trading != null) {
            if (refill.accept(result)) return;
            stop();
        }
        refill.reset();
        showResult(result);
    }

    private static void showResult(VillagerRestockResultPacket result) {
        for (var missing : result.missing()) RestockToastRenderer.bookmarkIfMissing(missing.stack());
        show(message(result), result.status() == VillagerRestockResultPacket.Status.COMPLETE,
                result.missing().stream().map(m -> new RestockToastRenderer.Icon(m.stack(), "-" + m.count())).toList());
    }

    private static void show(Component text, boolean ok, List<RestockToastRenderer.Icon> items) {
        feedback = new Feedback(text, ok, items, System.currentTimeMillis() + 4500L);
        RestockToastRenderer.playFeedbackSound(ok);
    }

    public static void markTradeSelected(MerchantScreen screen) {
        SELECTED_SCREENS.add(screen);
        if (trading != null && (screen != trading || selected(screen) != selectedIndex)) stop();
    }

    private static void stop() {
        trading = null;
        selectedOffer = null;
        refill.cancel();
    }

    @SubscribeEvent
    public static void close(ScreenEvent.Closing event) {
        if (event.getScreen() == trading) stop();
        if (event.getScreen() instanceof MerchantScreen screen) {
            SELECTED_SCREENS.remove(screen);
            refill.cancel();
            feedback = null;
        }
    }

    enum Decision { STOP, WAIT, MOVE, RESTOCK, FULL, CONFLICT }

    static boolean paymentReady(MerchantOffer offer, ItemStack first, ItemStack second) {
        if (offer == null || offer.getCostA().isEmpty()) return false;
        ItemStack a = first.copy(), b = second.copy();
        return offer.take(a, b) || offer.take(b, a);
    }

    static boolean canAcceptOneResult(Iterable<ItemStack> inventory, ItemStack result) {
        if (result == null || result.isEmpty()) return false;
        return hasSpace(inventory, result, 1);
    }

    private static boolean hasSpace(Iterable<ItemStack> inventory, ItemStack result, int trades) {
        long need = (long) result.getCount() * trades;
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
        private boolean cancelled;
        private int submittedUses = -1;
        private VillagerRestockResultPacket response;

        void reset() {
            ticks = 0;
            resolved = false;
            cancelled = false;
            submittedUses = -1;
            response = null;
        }

        boolean pending() { return ticks > 0 && !resolved; }

        void cancel() {
            // 同一时刻只允许一个请求在途；停止后丢弃迟到的回包，不再提示或收藏。
            if (pending()) cancelled = true;
            else reset();
        }

        boolean accept(VillagerRestockResultPacket result) {
            // 没有网络或提取权限也可能已经从背包补足了付款。
            if (!pending() || result.status() == VillagerRestockResultPacket.Status.INVALID
                    || result.inventoryCount() <= 0 && result.rsCount() <= 0) return false;
            response = result;
            resolved = true;
            ticks = 10;
            return true;
        }

        void advanceIdle() {
            if (pending() && --ticks <= 0) reset();
        }

        void request() {
            ticks = 100;
        }

        Decision step(MerchantMenu menu, int index, Iterable<ItemStack> inventory) {
            MerchantOffer offer = menu.getOffers().get(index);
            // 原版快速移动可能连续成交多笔；只有成交次数确实增加，才允许开启下一批。
            if (offer.isOutOfStock() || offer.getUses() <= submittedUses
                    || !(menu.getSlot(2).container instanceof MerchantContainer container)) return Decision.STOP;
            ItemStack first = menu.getSlot(0).getItem(), second = menu.getSlot(1).getItem();
            ItemStack result = menu.getSlot(2).getItem();
            if (result.isEmpty() && !pending() && !canAcceptOneResult(inventory, offer.getResult())) return Decision.FULL;
            Decision action = next(!result.isEmpty(), result.isEmpty() && paymentReady(offer, first, second));
            if (action != Decision.MOVE) return action;
            if (container.getActiveOffer() != offer || !ItemStack.matches(offer.getResult(), result)) return Decision.CONFLICT;
            Decision batch = checkBatch(inventory, menu.getOffers(), index, first, second);
            if (batch != Decision.MOVE) return batch;
            reset();
            submittedUses = offer.getUses();
            return Decision.MOVE;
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
            request();
            return Decision.RESTOCK;
        }
    }

    // 一次快速移动会连续成交。只检查第一笔时，末笔可能被全额扣款却只放入部分产物。
    static Decision checkBatch(Iterable<ItemStack> inventory, MerchantOffers offers, int index,
                               ItemStack first, ItemStack second) {
        MerchantOffer offer = offers.get(index);
        if (offer.getCostA().isEmpty() || offer.isOutOfStock()) return Decision.STOP;
        ItemStack result = offer.getResult();
        int limit = Math.min(64, result.getMaxStackSize());
        if (result.isEmpty() || result.getCount() > limit) return Decision.STOP;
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
                    if (next != null && !next.isOutOfStock() && ItemStack.isSameItem(next.getResult(), result)) {
                        return Decision.CONFLICT;
                    }
                    break;
                }
            }
            if (trades >= remaining) break;
        }
        if (trades == 0) return Decision.STOP;
        return hasSpace(inventory, result, trades) ? Decision.MOVE : Decision.FULL;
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
                || menu.getOffers().get(selectedIndex) != selectedOffer) {
            stop();
            return;
        }
        switch (refill.step(menu, selectedIndex, mc.player.getInventory().items)) {
            case WAIT -> { }
            case RESTOCK -> PacketRegistrar.sendToServer(new VillagerRestockRequestPacket(selectedIndex));
            case MOVE -> mc.gameMode.handleInventoryMouseClick(menu.containerId, 2, 0, ClickType.QUICK_MOVE, mc.player);
            case FULL -> {
                show(Component.translatable("rsi.villager.restock.full"), false, List.of());
                stop();
            }
            case CONFLICT -> {
                show(Component.translatable("rsi.villager.restock.conflict"), false, List.of());
                stop();
            }
            case STOP -> {
                if (!selectedOffer.isOutOfStock() && refill.response != null) showResult(refill.response);
                stop();
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void keyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!(event.getScreen() instanceof MerchantScreen screen)
                || event.getKeyCode() != GLFW.GLFW_KEY_SPACE || event.getModifiers() != 0
                || !SELECTED_SCREENS.contains(screen)) return;
        event.setCanceled(true);
        requestOnce(screen, selected(screen));
    }

    private static void requestOnce(MerchantScreen screen, int index) {
        if (trading != null || refill.pending() || index < 0 || screen.getMenu().getOffers().get(index).isOutOfStock()
                || !screen.getMenu().getCarried().isEmpty()) return;
        refill.request();
        PacketRegistrar.sendToServer(new VillagerRestockRequestPacket(index));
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
        var action = VillagerTradeControls.at(screen, event.getMouseX(), event.getMouseY());
        if (action == null) return;
        event.setCanceled(true);
        Minecraft mc = Minecraft.getInstance();
        var menu = screen.getMenu();
        if (event.getButton() != 0 || mc.player == null || mc.gameMode == null || mc.player.containerMenu != menu
                || !menu.getCarried().isEmpty()) return;
        switch (action) {
            case AUTO -> {
                if (trading == screen) stop();
                else if (!offer.isOutOfStock() && !refill.pending()) {
                    trading = screen;
                    selectedIndex = index;
                    selectedOffer = offer;
                    feedback = null;
                    refill.reset();
                }
            }
            case REFILL -> requestOnce(screen, index);
            case RETURN -> {
                if (refill.pending()) return;
                stop();
                for (int i = 0; i < 2; i++) {
                    if (menu.getSlot(i).hasItem() && menu.getSlot(i).mayPickup(mc.player)) {
                        mc.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, ClickType.QUICK_MOVE, mc.player);
                    }
                }
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void render(ScreenEvent.Render.Post event) {
        if (!(event.getScreen() instanceof MerchantScreen screen)) return;
        int index = selected(screen);
        if (index < 0) return;
        VillagerTradeControls.draw(event, screen, screen.getMenu().getOffers().get(index), screen == trading, refill.pending());
        if (feedback != null && System.currentTimeMillis() < feedback.visibleUntil()) {
            RestockToastRenderer.render(event.getGuiGraphics(), screen, feedback.text(),
                    feedback.success(), feedback.icons());
        }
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
