package com.huanghuang.rsintegration.feature.resonance.magic.client;

import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBlockMarker;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantNetworkBindable;
import com.huanghuang.rsintegration.network.binding.RSBindingHook;
import net.minecraft.client.Minecraft;
import com.huanghuang.rsintegration.client.ui.SceneHud;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/** RS 专用的共振方块绑定提示，避免可选 RS 类型进入通用客户端事件类。 */
@OnlyIn(Dist.CLIENT)
public final class ResonantMagicBindingHintOverlay {

    private ResonantMagicBindingHintOverlay() {}

    @SubscribeEvent
    public static void onRender(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null
                || !(mc.hitResult instanceof BlockHitResult hit)) return;
        var block = mc.level.getBlockState(hit.getBlockPos()).getBlock();
        if (!(block instanceof ResonantMagicBlockMarker)) return;
        ResonantNetworkBindable entity = mc.level.getBlockEntity(hit.getBlockPos())
                instanceof ResonantNetworkBindable magic ? magic : null;

        // 绑定存储的按键提示由库存卡片绘制。
        if (entity != null && entity.isBound()) return;
        ItemStack held = terminal(mc);
        if (held.isEmpty()) return;
        SceneHud.bindingHint(event.getGuiGraphics(), SceneHud.icon(block), false,
                Component.translatable("gui.rs_integration.binding_hint.gesture"));
    }

    static ItemStack terminal(Minecraft mc) {
        ItemStack held = mc.player.getMainHandItem();
        if (RSBindingHook.INSTANCE.matches(held)) return held;
        held = mc.player.getOffhandItem();
        return RSBindingHook.INSTANCE.matches(held) ? held : ItemStack.EMPTY;
    }
}
