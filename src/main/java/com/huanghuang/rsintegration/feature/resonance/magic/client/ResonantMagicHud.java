package com.huanghuang.rsintegration.feature.resonance.magic.client;

import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicStorage;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import net.minecraft.client.Minecraft;
import com.huanghuang.rsintegration.client.ui.SceneHud;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/** 看向共振方块时显示原生能量库存，避免常驻 HUD 遮挡游戏画面。 */
@OnlyIn(Dist.CLIENT)
public final class ResonantMagicHud {
    private ResonantMagicHud() {}

    @SubscribeEvent
    public static void render(RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null
                || !(mc.hitResult instanceof BlockHitResult hit)) return;
        BlockEntity raw = mc.level.getBlockEntity(hit.getBlockPos());
        if (!(raw instanceof ResonantMagicStorage entity) || !entity.isBound()) return;
        long value = entity.currentAmount(), max = entity.resourceCapacity();
        String amount = CompactQuantityFormat.format(value)
                + " / " + CompactQuantityFormat.format(max);
        Component text = Component.translatable(entity.resourceKind().translationKey())
                .append("  ").append(amount);
        SceneHud.magic(event.getGuiGraphics(), SceneHud.icon(raw.getBlockState().getBlock()),
                text.getString(), value, max, entity.reachable(),
                !ResonantMagicBindingHintOverlay.terminal(mc).isEmpty()
                        ? Component.translatable("gui.rs_integration.binding_hint.unbind").getString() : "");
    }
}
