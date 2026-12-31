package com.huanghuang.rsintegration.feature.resonance.magic.client;

import com.huanghuang.rsintegration.feature.resonance.magic.ResonantEssentiaStorage;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicStorage;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantVisStorage;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import net.minecraft.client.Minecraft;
import com.huanghuang.rsintegration.client.ui.SceneHud;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.Locale;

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
        String unbindHint = !ResonantMagicBindingHintOverlay.terminal(mc).isEmpty()
                ? Component.translatable("gui.rs_integration.binding_hint.unbind").getString() : "";
        if (raw instanceof ResonantMagicStorage entity) {
            if (!entity.isBound()) return;
            long value = entity.currentAmount(), max = entity.resourceCapacity();
            String amount = CompactQuantityFormat.format(value)
                    + " / " + CompactQuantityFormat.format(max);
            Component text = Component.translatable(entity.resourceKind().translationKey())
                    .append("  ").append(amount);
            SceneHud.magic(event.getGuiGraphics(), SceneHud.icon(raw.getBlockState().getBlock()),
                    text.getString(), value, max, entity.reachable(), unbindHint);
        } else if (raw instanceof ResonantEssentiaStorage jar) {
            if (!jar.isBound()) return;
            long max = jar.essentiaCapacity();
            ResourceLocation filter = jar.filterAspect();
            long value;
            Component text;
            if (filter != null) {
                value = jar.storedAmount(filter);
                text = Component.translatable("hud.rs_integration.resonant_essentia_jar.filtered",
                        formatAspectLabel(filter),
                        CompactQuantityFormat.format(value),
                        CompactQuantityFormat.format(max));
            } else {
                value = jar.totalStoredEssentia();
                int aspectCount = jar.storedAspectCount();
                if (value <= 0L || aspectCount <= 0) {
                    text = Component.translatable("hud.rs_integration.resonant_essentia_jar.empty",
                            CompactQuantityFormat.format(max));
                } else {
                    text = Component.translatable("hud.rs_integration.resonant_essentia_jar.multi",
                            aspectCount,
                            CompactQuantityFormat.format(value),
                            CompactQuantityFormat.format(max));
                }
            }
            SceneHud.magic(event.getGuiGraphics(), SceneHud.icon(raw.getBlockState().getBlock()),
                    text.getString(), value, max, jar.reachable(), unbindHint);
        } else if (raw instanceof ResonantVisStorage relay) {
            if (!relay.isBound()) return;
            long total = relay.totalBufferedCentivis();
            long maxTotal = Math.max(1L, relay.visBufferCapacityPerPrimal() * 6L);
            Component text = Component.translatable("hud.rs_integration.resonant_vis_relay.summary",
                    CompactQuantityFormat.format(total),
                    CompactQuantityFormat.format(maxTotal));
            SceneHud.magic(event.getGuiGraphics(), SceneHud.icon(raw.getBlockState().getBlock()),
                    text.getString(), total, maxTotal, relay.reachable(), unbindHint);
        }
    }

    private static String formatAspectLabel(ResourceLocation aspectId) {
        String path = aspectId.getPath();
        if (path.isEmpty()) return aspectId.toString();
        return Character.toUpperCase(path.charAt(0)) + path.substring(1).toLowerCase(Locale.ROOT);
    }
}
