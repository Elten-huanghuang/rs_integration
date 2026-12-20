package com.huanghuang.rsintegration.mods.aetherworks.client;

import net.minecraft.client.Minecraft;
import com.huanghuang.rsintegration.client.ui.SceneHud;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;

@OnlyIn(Dist.CLIENT)
public final class AnvilHUDOverlay implements IGuiOverlay {

    public static final AnvilHUDOverlay INSTANCE = new AnvilHUDOverlay();

    private AnvilHUDOverlay() {}

    @Override
    public void render(ForgeGui gui, GuiGraphics graphics, float partialTick, int w, int h) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui) return;
        if (mc.screen != null) return;

        BlockEntity machine = AetherworksHelper.getTargetAnvil();
        if (machine == null) return;

        boolean isTs = AetherworksHelper.isToolStation(machine);
        boolean isAnvil = AetherworksHelper.isAnvil(machine);

        ItemStack item;
        Object recipe;
        BlockEntity forge = AetherworksHelper.findForge(mc.level, machine.getBlockPos());

        if (isTs) {
            item = AetherworksHelper.getTsSlot(machine, 0);
            recipe = AetherworksHelper.findTsRecipe(mc.level, item);
        } else {
            item = AetherworksHelper.getAnvilSlot(machine, 0);
            recipe = AetherworksHelper.findRecipe(mc.level, item);
        }

        boolean matched = recipe != null;
        int min = !matched ? 0 : isTs ? AetherworksHelper.getTsRecipeTemp(recipe)
                : AetherworksHelper.getRecipeTempMin(recipe);
        SceneHud.smith(graphics, new SceneHud.ForgeState(item, isAnvil, matched, forge != null,
                isAnvil ? AetherworksHelper.getAnvilProgress(machine) : 0,
                isAnvil && matched ? AetherworksHelper.getRecipeHits(recipe) : 0,
                isAnvil && matched ? AetherworksHelper.getAnvilMistakes(machine) : 0,
                forge == null ? 0 : AetherworksHelper.getForgeHeat(forge), min,
                isAnvil && matched ? AetherworksHelper.getRecipeTempMax(recipe) : min,
                isTs && matched ? AetherworksHelper.getTsRecipeTempRate(recipe) : 0,
                forge == null ? 0 : AetherworksHelper.getForgeEmber(forge),
                forge == null ? 0 : AetherworksHelper.getForgeEmberCapacity(forge),
                isAnvil && matched ? AetherworksHelper.getRecipeEmberPerHit(recipe) : 0,
                LeverBinder.getTempMin(), LeverBinder.getTempMax(),
                LeverBinder.isBound(), LeverBinder.isAutoRefillEnabled()));
    }
}
