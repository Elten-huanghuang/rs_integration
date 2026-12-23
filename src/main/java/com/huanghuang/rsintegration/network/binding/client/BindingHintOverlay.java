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
import com.huanghuang.rsintegration.client.ui.SceneHud;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;

/** 手持网络终端时的交互提示。 */
@OnlyIn(Dist.CLIENT)
public final class BindingHintOverlay {

    private BindingHintOverlay() {}

    private static BlockPos lastCachedPos;
    private static ResourceLocation lastCachedDimension;
    private static ItemStack lastCachedHeld = ItemStack.EMPTY;
    private static long lastCachedTick = Long.MIN_VALUE;
    private static BindingStorage.BindingEntry lastCachedEntry;
    private static BlockPos lastIconTarget;
    private static Block lastIconBlock;

    @SubscribeEvent
    public static void onRender(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null) return;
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
                SceneHud.hint(event.getGuiGraphics(), SceneHud.icon(block), Component.translatable("gui.rs_integration.cauldron_hint.open"), Color.READY.value());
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
            SceneHud.hint(event.getGuiGraphics(), SceneHud.icon(block), text, Color.READY.value());
            return;
        }

        var target = BindingEventHandler.bindingTargetPos(mc.level, hitPos);
        if (target == null) return;
        // 使用与绑定操作相同的根方块，避免多方块结构的外壳显示为空气。
        Block root = target.equals(hitPos) ? block : mc.level.getBlockState(target).getBlock();
        var dimension = mc.level.dimension().location();
        long tick = mc.level.getGameTime();
        BindingStorage.BindingEntry targetEntry;
        if (target.equals(lastIconTarget) && lastIconBlock == root && dimension.equals(lastCachedDimension) && hitPos.equals(lastCachedPos)
                && held == lastCachedHeld && tick >= lastCachedTick && tick - lastCachedTick < 5L) {
            targetEntry = lastCachedEntry;
        } else {
            targetEntry = null;
            for (BindingStorage.BindingEntry entry : ClientBindingLookup.getBindings(held)) {
                if (!dimension.equals(entry.dim())) continue;
                if (entry.pos().equals(target) || entry.pos().equals(hitPos)
                        || target.equals(BindingEventHandler.bindingTargetPos(mc.level, entry.pos()))) {
                    targetEntry = entry;
                    break;
                }
            }
            lastCachedPos = hitPos.immutable();
            lastCachedDimension = dimension;
            lastCachedHeld = held;
            lastCachedTick = tick;
            lastCachedEntry = targetEntry;
            lastIconTarget = target.immutable();
            lastIconBlock = root;
        }
        var itemId = ForgeRegistries.ITEMS.getKey(held.getItem());
        boolean bdTerminal = itemId != null
                && ModIds.BEYOND_DIMENSIONS.equals(itemId.getNamespace())
                && ModIds.BEYOND_DIMENSIONS_TERMINAL_ITEM_PATH.equals(itemId.getPath());
        Component gesture = bdTerminal ? Component.keybind("key.rsi.bind_machine")
                : Component.translatable("gui.rs_integration.binding_hint.gesture");
        SceneHud.bindingHint(event.getGuiGraphics(), displayIcon(root, block, targetEntry), targetEntry != null, gesture);
    }

    static ItemStack displayIcon(Block root, Block part, BindingStorage.BindingEntry entry) {
        ItemStack icon = entry == null ? ItemStack.EMPTY : entry.displayStack();
        if (icon == null || icon.isEmpty()) icon = SceneHud.icon(root);
        if ((icon == null || icon.isEmpty()) && entry != null) {
            icon = BindingEventHandler.resolveBlockIcon(entry.blockRegKey(), entry.blockKey(), entry.displayStack());
        }
        if (icon.isEmpty()) {
            // 部分控制器只有代理方块，优先使用同步记录或已登记的整机物品。
            String mapped = BindingEventHandler.MULTI_PART_ROOT_MAP.get(root.getDescriptionId());
            if (mapped != null || entry != null && entry.blockRegKey() != null) {
                var id = ResourceLocation.tryParse(mapped != null ? mapped : entry.blockRegKey());
                var item = id == null ? null : ForgeRegistries.ITEMS.getValue(id);
                if (item != null) icon = item.getDefaultInstance();
            }
        }
        if (icon.isEmpty() && part != root) icon = SceneHud.icon(part);
        if (!icon.isEmpty() && entry != null && !entry.customName().isBlank()) {
            return icon.copy().setHoverName(Component.literal(entry.customName()));
        }
        return icon;
    }
}
