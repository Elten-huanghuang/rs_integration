package com.huanghuang.rsintegration.feature.anvilmemory;

import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.client.recipe.JeiNetworkItemCache;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.client.ui.HostSkin;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

public final class AnvilMemoryClient {
    private static final Component TITLE = Component.translatableWithFallback("rsi.anvil_memory.title", "材料记忆");
    private static final Component COMPACT = Component.translatableWithFallback("rsi.anvil_memory.compact", "记忆");
    private static final Component FIRST = Component.translatableWithFallback("rsi.anvil_memory.first", "补充首项");
    private static final String[] names = new String[AnvilMemoryData.LIMIT];
    private static final String[] amounts = new String[AnvilMemoryData.LIMIT];
    private static PlanGraphics canvas;
    private static int refreshIn;
    private static boolean initialized;
    private static String activeAdapter;
    private static List<ItemStack> memories = List.of();
    private static List<Boolean> lockedMemories = List.of();
    private static AnvilMemorySyncPacket lastResult;
    private static long resultUntil;
    private static int ipnRestockTicks = -1;
    private static int ipnContainerId = -1;
    private static String ipnAdapterId;

    private AnvilMemoryClient() {}

    public static void init() {
        if (initialized) return;
        initialized = true;
        MinecraftForge.EVENT_BUS.register(AnvilMemoryClient.class);
    }

    @SubscribeEvent
    public static void onInit(ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> screen)) return;
        AnvilMemoryClientAdapter adapter = AnvilMemoryClientAdapters.find(screen);
        if (adapter == null) return;
        activeAdapter = null;
        canvas = null;
        memories = List.of();
        lockedMemories = List.of();
        NetworkHandler.CHANNEL.sendToServer(new AnvilMemoryRequestPacket(
                AnvilMemoryRequestPacket.Action.SYNC, adapter.id(), 0));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onClose(ScreenEvent.Closing event) {
        if (event.getScreen() instanceof AbstractContainerScreen<?> screen
                && AnvilMemoryClientAdapters.find(screen) != null) {
            activeAdapter = null; memories = List.of(); lockedMemories = List.of(); lastResult = null;
            canvas = null;
            clearIpnRestock();
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onMouse(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> screen)) return;
        AnvilMemoryClientAdapter adapter = AnvilMemoryClientAdapters.find(screen);
        if (adapter == null || !adapter.id().equals(activeAdapter)) return;
        var panel = adapter.memoryPanel(screen);
        double mx = event.getMouseX(), my = event.getMouseY();
        if (panel.contains(mx, my)) {
            // A panel click is never an outside-container item drop.
            event.setCanceled(true);
            if (event.getButton() > 1) return;
            for (int i = 0; i < memories.size(); i++) {
                var row = row(panel, i);
                if (!row.contains(mx, my)) continue;
                boolean lock = event.getButton() == 1 || (expanded(panel) && mx >= row.x() + row.width() - 18);
                send(lock ? AnvilMemoryRequestPacket.Action.TOGGLE_LOCK
                        : AnvilMemoryRequestPacket.Action.RESTOCK, adapter.id(), i);
                return;
            }
            if (expanded(panel) && !memories.isEmpty() && event.getButton() == 0 && first(panel).contains(mx, my))
                send(AnvilMemoryRequestPacket.Action.RESTOCK, adapter.id(), 0);
            return;
        }
        if (event.getButton() != 0) return;
        if (adapter.swapButton(screen).contains(event.getMouseX(), event.getMouseY())) {
            send(AnvilMemoryRequestPacket.Action.SWAP, adapter.id(), 0);
            event.setCanceled(true); return;
        }
        if (ipnFastRenameEnabled() && adapter.resultSlot(screen).contains(
                event.getMouseX(), event.getMouseY())) {
            scheduleIpnRestock(screen, adapter);
        }
        if (adapter.resultSlot(screen).contains(event.getMouseX(), event.getMouseY())) {
            send(AnvilMemoryRequestPacket.Action.REMEMBER_RESULT, adapter.id(), 0);
        }
    }

    /** The same rectangle is reserved by the recipe viewers before the sync reply arrives. */
    public static Rect2i extraArea(Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?> container)) return null;
        var adapter = AnvilMemoryClientAdapters.find(container);
        if (adapter == null) return null;
        var r = adapter.memoryPanel(container);
        return new Rect2i(r.x(), r.y(), r.width(), r.height());
    }

    // Legacy third-party adapters may still provide the original icon-only strip.
    private static boolean expanded(AnvilMemoryClientAdapter.Bounds p) {
        return p.width() >= 58 && p.height() >= 46 + 20 * AnvilMemoryData.LIMIT;
    }

    private static AnvilMemoryClientAdapter.Bounds row(AnvilMemoryClientAdapter.Bounds p, int i) {
        return expanded(p)
                ? new AnvilMemoryClientAdapter.Bounds(p.x() + 6, p.y() + 19 + 20 * i, p.width() - 12, 18)
                : new AnvilMemoryClientAdapter.Bounds(p.x() + 2, p.y() + 2 + i * 20, 18, 18);
    }

    private static AnvilMemoryClientAdapter.Bounds first(AnvilMemoryClientAdapter.Bounds p) {
        return new AnvilMemoryClientAdapter.Bounds(p.x() + 6, p.y() + p.height() - 25, p.width() - 12, 19);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onRender(ScreenEvent.Render.Post event) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> screen)) return;
        AnvilMemoryClientAdapter adapter = AnvilMemoryClientAdapters.find(screen);
        if (adapter == null || !adapter.id().equals(activeAdapter)) return;
        GuiGraphics graphics = event.getGuiGraphics();
        if (canvas == null || !canvas.matches(graphics, 1, screen.width, screen.height))
            canvas = new PlanGraphics(graphics, 1, screen.width, screen.height);
        canvas.draw(graphics, g -> {
            renderSwap(g, adapter.swapButton(screen), event.getMouseX(), event.getMouseY());
            renderMemories(g, adapter.memoryPanel(screen), event.getMouseX(), event.getMouseY());
        });
        renderResult(graphics, screen);
    }

    public static void accept(AnvilMemorySyncPacket packet) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!(minecraft.screen instanceof AbstractContainerScreen<?> screen)) return;
        AnvilMemoryClientAdapter adapter = AnvilMemoryClientAdapters.find(screen);
        if (adapter == null || !adapter.id().equals(packet.adapterId())) return;
        if (packet.status() == AnvilMemorySyncPacket.Status.INVALID) {
            activeAdapter = null; memories = List.of(); lockedMemories = List.of(); return;
        }
        activeAdapter = packet.adapterId();
        memories = packet.memories();
        lockedMemories = packet.locked();
        refreshIn = 0;
        if (packet.status() != AnvilMemorySyncPacket.Status.SYNC) {
            lastResult = packet; resultUntil = System.currentTimeMillis() + 4500;
            if (packet.missingCount() > 0 && !packet.missingStack().isEmpty()) bookmark(packet.missingStack());
            if (minecraft.player != null) minecraft.player.playSound(
                    packet.status() == AnvilMemorySyncPacket.Status.COMPLETE
                            || packet.status() == AnvilMemorySyncPacket.Status.SWAPPED
                            ? SoundEvents.EXPERIENCE_ORB_PICKUP : SoundEvents.NOTE_BLOCK_BASS.value(),
                    0.8F, 1.0F);
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (refreshIn > 0) refreshIn--;
        if (ipnRestockTicks < 0) return;
        if (ipnRestockTicks-- > 0) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof AbstractContainerScreen<?> screen
                && screen.getMenu().containerId == ipnContainerId) {
            AnvilMemoryClientAdapter adapter = AnvilMemoryClientAdapters.find(screen);
            if (adapter != null && adapter.id().equals(ipnAdapterId)) {
                send(AnvilMemoryRequestPacket.Action.IPN_RESTOCK, adapter.id(), 0);
            }
        }
        clearIpnRestock();
    }

    private static void scheduleIpnRestock(AbstractContainerScreen<?> screen,
                                           AnvilMemoryClientAdapter adapter) {
        if (memories.isEmpty()) return;
        ipnRestockTicks = 3;
        ipnContainerId = screen.getMenu().containerId;
        ipnAdapterId = adapter.id();
    }

    private static void clearIpnRestock() {
        ipnRestockTicks = -1;
        ipnContainerId = -1;
        ipnAdapterId = null;
    }

    private static boolean ipnFastRenameEnabled() {
        if (!ModList.get().isLoaded("inventoryprofilesnext")) {
            return false;
        }
        try {
            Class<?> settingsClass = Class.forName("org.anti_ad.mc.ipnext.config.GuiSettings");
            Object settings = settingsClass.getField("INSTANCE").get(null);
            Method getter = settingsClass.getMethod("getFAST_RENAME_SAVED_VALUE");
            Object option = getter.invoke(settings);
            Method valueGetter = option.getClass().getMethod("getBooleanValue");
            return (boolean) valueGetter.invoke(option);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return false;
        }
    }

    private static void renderSwap(GuiGraphics graphics, AnvilMemoryClientAdapter.Bounds bounds,
                                   double mouseX, double mouseY) {
        boolean hover = bounds.contains(mouseX, mouseY);
        HostSkin.button(graphics, bounds.x(), bounds.y(), bounds.width(), bounds.height(), hover, true);
        drawGlyph(graphics, bounds.x() + (bounds.width() - 10) / 2, bounds.y() + (bounds.height() - 10) / 2,
                SWAP, HostSkin.buttonText(true));
        if (hover) graphics.renderTooltip(Minecraft.getInstance().font,
                Component.translatable("rsi.anvil_memory.swap"), (int) mouseX, (int) mouseY);
    }

    // Ten-pixel silhouettes, independent of the active font and its Unicode fallback.
    private static final int[] SWAP = {
            0b0000000100, 0b0000000010, 0b1111111111, 0b0000000010, 0b0000000100,
            0b0010000000, 0b0100000000, 0b1111111111, 0b0100000000, 0b0010000000
    };
    private static final int[] LOCKED = {
            0b0001111000, 0b0011001100, 0b0010000100, 0b0010000100, 0b0111111110,
            0b0111001110, 0b0111001110, 0b0111001110, 0b0111111110, 0b0011111100
    };
    private static final int[] OPEN = {
            0b0000011100, 0b0000100010, 0b0000100010, 0b0000100000, 0b1111111100,
            0b1000000100, 0b1000000100, 0b1000000100, 0b1000000100, 0b1111111100
    };

    private static void drawGlyph(GuiGraphics g, int x, int y, int[] glyph, int color) {
        for (int row = 0; row < glyph.length; row++) {
            int bits = glyph[row];
            while (bits != 0) {
                int start = Integer.numberOfTrailingZeros(bits);
                int end = start + Integer.numberOfTrailingZeros(~(bits >>> start));
                g.fill(x + 10 - end, y + row, x + 10 - start, y + row + 1, color);
                bits &= -1 << end;
            }
        }
    }

    private static void updateAmounts(Minecraft mc, int nameWidth) {
        if (refreshIn > 0 || mc.player == null) return;
        refreshIn = 5;
        var network = JeiNetworkItemCache.INSTANCE;
        for (int i = 0; i < memories.size(); i++) {
            var stack = memories.get(i);
            names[i] = PlanWorkspaceChrome.fitText(mc.font, stack.getHoverName().getString(), nameWidth);
            int owned = 0;
            for (var item : mc.player.getInventory().items)
                if (ItemStack.isSameItemSameTags(item, stack)) owned += item.getCount();
            amounts[i] = owned + " / " + (network.isConnected()
                    ? CompactQuantityFormat.format(network.amount(stack)) : "—");
        }
    }

    private static void renderMemories(GuiGraphics g, AnvilMemoryClientAdapter.Bounds panel,
                                       double mouseX, double mouseY) {
        Minecraft mc = Minecraft.getInstance();
        boolean wide = expanded(panel);
        updateAmounts(mc, Math.max(0, panel.width() - 56));
        HostSkin.frame(g, panel.x(), panel.y(), panel.width(), panel.height());
        if (wide) {
            String count = memories.size() + "/" + AnvilMemoryData.LIMIT;
            boolean room = panel.width() >= 94;
            String title = PlanWorkspaceChrome.fitText(mc.font, (room ? TITLE : COMPACT).getString(),
                    panel.width() - 15 - mc.font.width(count));
            g.drawString(mc.font, title, panel.x() + 6, panel.y() + 6, Color.TEXT.value(), false);
            g.drawString(mc.font, count, panel.x() + panel.width() - 6 - mc.font.width(count), panel.y() + 6, Color.ACCENT.value(), false);
            var b = first(panel);
            boolean active = !memories.isEmpty();
            HostSkin.button(g, b.x(), b.y(), b.width(), b.height(), b.contains(mouseX, mouseY), active);
            String label = PlanWorkspaceChrome.fitText(mc.font, FIRST.getString(), b.width() - 4);
            g.drawString(mc.font, label, b.x() + (b.width() - mc.font.width(label)) / 2, b.y() + 5,
                    HostSkin.buttonText(active), false);
        }
        int hovered = -1;
        for (int i = 0; i < AnvilMemoryData.LIMIT; i++) {
            var b = row(panel, i);
            boolean hover = b.contains(mouseX, mouseY) && i < memories.size();
            boolean locked = i < lockedMemories.size() && lockedMemories.get(i);
            int x = b.x(), y = b.y(), w = b.width();
            if (hover && mouseX < x + w - 18) g.fill(x, y, x + w - 18, y + 18, Color.HOVER.value());
            HostSkin.slot(g, x, y);
            if (i >= memories.size()) continue;
            ItemStack stack = memories.get(i);
            g.renderItem(stack, x + 1, y + 1);
            if (wide) {
                if (w >= 56) g.drawString(mc.font, names[i], x + 21, y + 5, Color.TEXT.value(), false);
                int lx = x + w - 18;
                HostSkin.button(g, lx, y, 18, 18, hover && mouseX >= lx, true);
                drawGlyph(g, lx + 4, y + 4, locked ? LOCKED : OPEN, HostSkin.buttonText(true));
            } else if (locked) {
                g.fill(x + 12, y + 1, x + 17, y + 6, UiDepth.ABOVE_ITEMS, Color.ACCENT.value());
            }
            if (hover) hovered = i;
        }
        if (hovered >= 0) {
            var stack = memories.get(hovered);
            var tooltip = new ArrayList<Component>();
            tooltip.add(stack.getHoverName());
            tooltip.add(Component.translatableWithFallback("rsi.anvil_memory.stock", "物品栏 / 存储网络  %s", amounts[hovered]));
            tooltip.add(Component.translatable("rsi.anvil_memory.restock"));
            tooltip.add(Component.translatable(lockedMemories.get(hovered)
                    ? "rsi.anvil_memory.unlock" : "rsi.anvil_memory.lock"));
            g.renderTooltip(mc.font, tooltip, stack.getTooltipImage(), (int) mouseX, (int) mouseY);
        }
    }

    private static void renderResult(GuiGraphics graphics, AbstractContainerScreen<?> screen) {
        if (lastResult == null || System.currentTimeMillis() >= resultUntil) return;
        var font = Minecraft.getInstance().font;
        String message = PlanWorkspaceChrome.fitText(font, message(lastResult).getString(), screen.width - 32);
        int width = font.width(message) + 24;
        int x = (screen.width - width) / 2, y = 5;
        boolean ok = lastResult.status() == AnvilMemorySyncPacket.Status.COMPLETE
                || lastResult.status() == AnvilMemorySyncPacket.Status.SWAPPED;
        int color = ok ? Color.READY.value() : Color.WARNING.value();
        PlanGraphics.renderLayer(graphics, 1000, () -> {
            HostSkin.frame(graphics, x, y, width, 22);
            graphics.drawString(font, message, x + 12, y + 7, color, false);
        });
    }

    private static Component message(AnvilMemorySyncPacket result) {
        return switch (result.status()) {
            case COMPLETE -> Component.translatable("rsi.anvil_memory.complete", result.inventoryCount(), result.rsCount());
            case PARTIAL -> Component.translatable("rsi.anvil_memory.partial", result.missingCount());
            case NO_NETWORK -> Component.translatable("rsi.anvil_memory.no_network", result.missingCount());
            case NO_PERMISSION -> Component.translatable("rsi.anvil_memory.no_permission", result.missingCount());
            case OCCUPIED -> Component.translatable("rsi.anvil_memory.occupied");
            case REJECTED -> Component.translatable("rsi.anvil_memory.rejected");
            case SWAPPED -> Component.translatable("rsi.anvil_memory.swapped");
            default -> Component.translatable("rsi.anvil_memory.invalid");
        };
    }

    private static void send(AnvilMemoryRequestPacket.Action action, String id, int index) {
        NetworkHandler.CHANNEL.sendToServer(new AnvilMemoryRequestPacket(action, id, index));
    }

    private static void bookmark(ItemStack stack) {
        RecipeBrowserBridge.addFavorite(stack);
    }
}
