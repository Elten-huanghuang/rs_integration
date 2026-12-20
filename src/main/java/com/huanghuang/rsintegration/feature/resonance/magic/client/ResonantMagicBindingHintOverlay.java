package com.huanghuang.rsintegration.feature.resonance.magic.client;

import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBlockMarker;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicStorage;
import com.huanghuang.rsintegration.network.binding.RSBindingHook;
import net.minecraft.client.Minecraft;
import com.huanghuang.rsintegration.client.ui.SceneHud;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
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
        ResonantMagicStorage entity = mc.level.getBlockEntity(hit.getBlockPos())
                instanceof ResonantMagicStorage magic ? magic : null;

        // Bound storage renders the keycap in its stock card.
        if (entity != null && entity.isBound()) return;
        ItemStack held = terminal(mc);
        if (held.isEmpty()) return;
        SceneHud.hint(event.getGuiGraphics(), SceneHud.icon(block), held,
                Component.translatable("gui.rs_integration.binding_hint.bind"), Color.READY.value());
    }

    static ItemStack terminal(Minecraft mc) {
        ItemStack held = mc.player.getMainHandItem();
        if (RSBindingHook.INSTANCE.matches(held)) return held;
        held = mc.player.getOffhandItem();
        return RSBindingHook.INSTANCE.matches(held) ? held : ItemStack.EMPTY;
    }
}
