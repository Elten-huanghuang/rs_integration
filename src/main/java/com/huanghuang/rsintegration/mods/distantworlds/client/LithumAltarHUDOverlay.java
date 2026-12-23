package com.huanghuang.rsintegration.mods.distantworlds.client;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.distantworlds.LithumAltarRecipeResolver;
import com.huanghuang.rsintegration.mods.distantworlds.LithumAltarStatusSnapshot;
import com.huanghuang.rsintegration.reflection.probes.DistantWorldsReflection;
import net.minecraft.client.Minecraft;
import com.huanghuang.rsintegration.client.ui.SceneHud;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;
import net.minecraft.world.phys.BlockHitResult;
import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import net.minecraftforge.common.capabilities.ForgeCapabilities;

import java.util.List;

@OnlyIn(Dist.CLIENT)
public final class LithumAltarHUDOverlay implements IGuiOverlay {
    public static final LithumAltarHUDOverlay INSTANCE = new LithumAltarHUDOverlay();
    private static final List<int[]> PEDESTALS = List.of(
            new int[]{-2, -1}, new int[]{-1, -2}, new int[]{1, -2}, new int[]{2, -1},
            new int[]{2, 1}, new int[]{1, 2}, new int[]{-1, 2}, new int[]{-2, 1});

    private LithumAltarHUDOverlay() {}

    private static boolean distantWorldsEnabled() {
        return ClientSyncedConfig.isSynced()
                ? ClientSyncedConfig.ENABLE_DISTANT_WORLDS
                : RSIntegrationConfig.ENABLE_DISTANT_WORLDS.get();
    }

    @Override
    public void render(ForgeGui gui, GuiGraphics graphics, float partialTick, int width, int height) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null
                || !RSIntegrationConfig.ENABLE_DISTANT_WORLDS_HUD.get()
                // The overlay is registered at client setup, before any server is
                // known; honour the server's COMMON toggle here instead.
                || !distantWorldsEnabled()) return;
        if (!(mc.hitResult instanceof BlockHitResult hit) || DistantWorldsReflection.lithumCoreBlockClass == null
                || !DistantWorldsReflection.lithumCoreBlockClass.isInstance(
                mc.level.getBlockState(hit.getBlockPos()).getBlock())) return;

        BlockEntity core = mc.level.getBlockEntity(hit.getBlockPos());
        if (core == null || DistantWorldsReflection.lithumCoreBEClass == null
                || !DistantWorldsReflection.lithumCoreBEClass.isInstance(core)) return;

        LithumAltarStatusSnapshot snapshot = LithumAltarStatusCache.current();
        boolean matchingSnapshot = snapshot != null
                && snapshot.dimension().equals(mc.level.dimension().location())
                && snapshot.pos().equals(hit.getBlockPos());
        String current = matchingSnapshot
                ? snapshot.currentRecipe() : core.getPersistentData().getString("CurrentRecipe");
        double energy = matchingSnapshot
                ? snapshot.currentEnergy() : core.getPersistentData().getDouble("CurrentEnergy");
        double maxEnergy = matchingSnapshot
                ? snapshot.maxEnergy() : core.getPersistentData().getDouble("MaxEnergy");
        double recovery = matchingSnapshot
                ? snapshot.recovery() : core.getPersistentData().getDouble("Recovery");
        var definition = LithumAltarRecipeResolver.resolveCurrentRecipe(current);
        String recipe = current.isEmpty() || definition == null ? current : definition.output().getHoverName().getString();
        ItemStack[] items = new ItemStack[PEDESTALS.size()];
        int index = 0;
        for (int[] offset : PEDESTALS) {
            BlockEntity pedestal = mc.level.getBlockEntity(hit.getBlockPos().offset(offset[0], 0, offset[1]));
            items[index++] = pedestal == null ? ItemStack.EMPTY : getSlot(pedestal, 0);
        }
        SceneHud.altar(graphics, SceneHud.icon(core.getBlockState().getBlock()),
                recipe, energy, maxEnergy, recovery, items);
    }

    private static ItemStack getSlot(BlockEntity be, int slot) {
        var capability = be.getCapability(ForgeCapabilities.ITEM_HANDLER, null);
        return capability.resolve().map(handler -> handler.getStackInSlot(slot)).orElse(ItemStack.EMPTY);
    }
}
