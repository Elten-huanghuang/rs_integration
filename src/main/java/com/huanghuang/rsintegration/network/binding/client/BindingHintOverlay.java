package com.huanghuang.rsintegration.network.binding.client;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;

import com.huanghuang.rsintegration.machine.client.ClientBindingLookup;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.goety.brewing.CauldronAccess;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBlockMarker;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.Font;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;

/** One-line, non-modal hint for the only two terminal binding actions. */
@OnlyIn(Dist.CLIENT)
public final class BindingHintOverlay {
    private static final int BG = 0xC0101418;
    private static final int BIND = 0xFF69D6A3;
    private static final int UNBIND = 0xFF78B7FF;
    private static final int PADDING_X = 8;
    private static final int PADDING_Y = 5;
    private static final int BOTTOM_OFFSET = 96;

    private BindingHintOverlay() {}

    private static BlockPos lastCachedPos;
    private static ItemStack lastCachedHeld = ItemStack.EMPTY;
    private static long lastCachedTick = Long.MIN_VALUE;
    private static boolean lastCachedBound;

    @SubscribeEvent
    public static void onRender(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null) return;
        if (!(mc.hitResult instanceof BlockHitResult hit)) return;
        // 先检查玩家双手是否持有绑定终端，99% 未持终端帧跳过世界方块/BE 读取。
        ItemStack held = mc.player.getMainHandItem();
        if (held.isEmpty() && mc.player.getOffhandItem().isEmpty()) return;
        if (AltarBindingRegistry.findHook(held).isEmpty()) {
            held = mc.player.getOffhandItem();
            if (held.isEmpty() || AltarBindingRegistry.findHook(held).isEmpty()) return;
        }
        BlockPos hitPos = hit.getBlockPos();
        var block = mc.level.getBlockState(hitPos).getBlock();
        if (block instanceof ResonantMagicBlockMarker) return;
        if (CauldronAccess.isTarget(block)) {
            if (RSIntegrationConfig.isGoetyCauldronEnabled()) {
                drawHint(event, Component.translatable("gui.rs_integration.cauldron_hint.open"), BIND);
            }
            return;
        }
        var blockEntity = mc.level.getBlockEntity(hitPos);
        if (blockEntity != null
                && "dev.shadowsoffire.apotheosis.spawn.spawner.ApothSpawnerTile"
                .equals(blockEntity.getClass().getName())) {
            var itemId = ForgeRegistries.ITEMS.getKey(held.getItem());
            boolean bdTerminal = itemId != null
                    && ModIds.BEYOND_DIMENSIONS.equals(itemId.getNamespace())
                    && ModIds.BEYOND_DIMENSIONS_TERMINAL_ITEM_PATH.equals(itemId.getPath());
            Component text = Component.translatable(bdTerminal
                    ? "gui.rs_integration.spawner_hint.open_alt"
                    : "gui.rs_integration.spawner_hint.open");
            drawHint(event, text, BIND);
            return;
        }

        var target = BindingEventHandler.bindingTargetPos(mc.level, hitPos);
        if (target == null) return;
        // Multiblock/代理方块 targets can resolve to a root position on the
        // server while the client ray trace still points at a visible part.
        var dimension = mc.level.dimension().location();
        boolean bound = ClientBindingLookup.hasBinding(held, dimension, target)
                || ClientBindingLookup.hasBinding(held, dimension, hitPos);
        if (!bound) {
            long tick = mc.level.getGameTime();
            if (hitPos.equals(lastCachedPos) && held == lastCachedHeld && tick - lastCachedTick < 5L) {
                bound = lastCachedBound;
            } else {
                for (BindingStorage.BindingEntry entry : ClientBindingLookup.getBindings(held)) {
                    if (!dimension.equals(entry.dim())) continue;
                    BlockPos storedTarget = BindingEventHandler.bindingTargetPos(mc.level, entry.pos());
                    if (target.equals(storedTarget)) { bound = true; break; }
                }
                lastCachedPos = hitPos.immutable();
                lastCachedHeld = held;
                lastCachedTick = tick;
                lastCachedBound = bound;
            }
        }
        var itemId = ForgeRegistries.ITEMS.getKey(held.getItem());
        boolean bdTerminal = itemId != null
                && ModIds.BEYOND_DIMENSIONS.equals(itemId.getNamespace())
                && ModIds.BEYOND_DIMENSIONS_TERMINAL_ITEM_PATH.equals(itemId.getPath());
        String key = bdTerminal
                ? (bound ? "gui.rs_integration.binding_hint.unbind_alt"
                        : "gui.rs_integration.binding_hint.bind_alt")
                : (bound ? "gui.rs_integration.binding_hint.unbind"
                        : "gui.rs_integration.binding_hint.bind");
        Component text = Component.translatable(key);
        int color = bound ? UNBIND : BIND;

        drawHint(event, text, color);
    }

    private static void drawHint(RenderGuiOverlayEvent.Post event, Component text, int color) {
        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        int width = font.width(text) + PADDING_X * 2;
        int x = (mc.getWindow().getGuiScaledWidth() - width) / 2;
        int y = mc.getWindow().getGuiScaledHeight() - BOTTOM_OFFSET;
        GuiGraphics g = event.getGuiGraphics();
        g.fill(x, y, x + width, y + font.lineHeight + PADDING_Y * 2, BG);
        g.drawString(font, text, x + PADDING_X, y + PADDING_Y, color, true);
    }
}
