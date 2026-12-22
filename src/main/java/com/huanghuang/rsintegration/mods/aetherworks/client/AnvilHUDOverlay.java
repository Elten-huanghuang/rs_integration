package com.huanghuang.rsintegration.mods.aetherworks.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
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

        Font font = mc.font;
        int x = w / 2 + 20;
        int y = h / 2 - 30;
        int color = 0xFFFFFF;
        int goodColor = 0x55FF55;
        int badColor = 0xFF5555;
        int warnColor = 0xFFFF55;
        int lineHeight = 12;
        int gap = 2;

        // Item name
        if (!item.isEmpty()) {
            graphics.drawString(font, item.getHoverName().getString(), x, y, 0xFFAA00);
        } else {
            graphics.drawString(font, Component.translatable("rsi.aetherworks.hud.empty"), x, y, 0xAAAAAA);
        }
        y += lineHeight + gap;

        if (isAnvil) {
            // Progress — always visible, with or without a matched recipe
            int hits = AetherworksHelper.getAnvilProgress(machine);
            if (recipe != null) {
                int total = AetherworksHelper.getRecipeHits(recipe);
                graphics.drawString(font,
                        Component.translatable("rsi.aetherworks.hud.progress", hits, total), x, y, color);
            } else {
                graphics.drawString(font,
                        Component.translatable("rsi.aetherworks.hud.hits", hits), x, y, color);
            }
            y += lineHeight;

            // Forge heat / ember
            if (forge != null) {
                double heat = AetherworksHelper.getForgeHeat(forge);
                double ember = AetherworksHelper.getForgeEmber(forge);
                double emberMax = AetherworksHelper.getForgeEmberCapacity(forge);

                if (recipe != null) {
                    int minT = AetherworksHelper.getRecipeTempMin(recipe);
                    int maxT = AetherworksHelper.getRecipeTempMax(recipe);
                    boolean tempOk = heat >= minT && heat <= maxT;
                    graphics.drawString(font,
                            Component.translatable("rsi.aetherworks.hud.temp_range",
                                    String.format("%.0f", heat), minT, maxT),
                            x, y, tempOk ? goodColor : badColor);
                    y += lineHeight;

                    int cost = AetherworksHelper.getRecipeEmberPerHit(recipe);
                    boolean emberOk = ember >= cost;
                    graphics.drawString(font,
                            Component.translatable("rsi.aetherworks.hud.ember_cost",
                                    String.format("%.0f", ember), String.format("%.0f", emberMax), cost),
                            x, y, emberOk ? goodColor : badColor);
                } else {
                    graphics.drawString(font,
                            Component.translatable("rsi.aetherworks.hud.temp", String.format("%.0f", heat)),
                            x, y, color);
                    y += lineHeight;
                    graphics.drawString(font,
                            Component.translatable("rsi.aetherworks.hud.ember",
                                    String.format("%.0f", ember), String.format("%.0f", emberMax)),
                            x, y, color);
                }
                y += lineHeight;
            } else {
                graphics.drawString(font, Component.translatable("rsi.aetherworks.warn.no_forge"), x, y, warnColor);
                y += lineHeight;
            }

            // Mistakes (recipe-dependent)
            if (recipe != null) {
                int mistakes = AetherworksHelper.getAnvilMistakes(machine);
                if (mistakes > 0) {
                    int mcColor = mistakes >= 2 ? badColor : warnColor;
                    graphics.drawString(font,
                            Component.translatable("rsi.aetherworks.hud.mistakes", mistakes, 3), x, y, mcColor);
                    y += lineHeight;
                }
            }

            // No-recipe warning (after progress + forge, so those are visible)
            if (recipe == null && !item.isEmpty()) {
                graphics.drawString(font, Component.translatable("rsi.aetherworks.hud.no_recipe"), x, y, badColor);
                y += lineHeight;
            }
        } else if (isTs) {
            // Tool station: show forge heat, ember, temp rate
            if (forge != null) {
                double heat = AetherworksHelper.getForgeHeat(forge);
                double ember = AetherworksHelper.getForgeEmber(forge);
                double emberMax = AetherworksHelper.getForgeEmberCapacity(forge);
                if (recipe != null) {
                    int target = AetherworksHelper.getTsRecipeTemp(recipe);
                    double rate = AetherworksHelper.getTsRecipeTempRate(recipe);
                    boolean tempOk = Math.abs(heat - target) <= 50;
                    graphics.drawString(font,
                            Component.translatable("rsi.aetherworks.hud.temp_target",
                                    String.format("%.0f", heat), target),
                            x, y, tempOk ? goodColor : badColor);
                    y += lineHeight;
                    if (rate > 0) {
                        graphics.drawString(font,
                                Component.translatable("rsi.aetherworks.hud.temp_rate",
                                        String.format("%.1f", rate)),
                                x, y, color);
                        y += lineHeight;
                    }
                    graphics.drawString(font,
                            Component.translatable("rsi.aetherworks.hud.ember",
                                    String.format("%.0f", ember), String.format("%.0f", emberMax)),
                            x, y, ember > 0 ? goodColor : warnColor);
                } else {
                    graphics.drawString(font,
                            Component.translatable("rsi.aetherworks.hud.temp", String.format("%.0f", heat)),
                            x, y, color);
                    y += lineHeight;
                    graphics.drawString(font,
                            Component.translatable("rsi.aetherworks.hud.ember",
                                    String.format("%.0f", ember), String.format("%.0f", emberMax)),
                            x, y, color);
                }
                y += lineHeight;
            } else if (recipe != null) {
                int target = AetherworksHelper.getTsRecipeTemp(recipe);
                double rate = AetherworksHelper.getTsRecipeTempRate(recipe);
                graphics.drawString(font,
                        Component.translatable("rsi.aetherworks.hud.temp_required", target),
                        x, y, target > 0 ? color : warnColor);
                y += lineHeight;
                if (rate > 0) {
                    graphics.drawString(font,
                            Component.translatable("rsi.aetherworks.hud.temp_rate",
                                    String.format("%.1f", rate)),
                            x, y, color);
                    y += lineHeight;
                }
                graphics.drawString(font, Component.translatable("rsi.aetherworks.warn.no_forge"), x, y, warnColor);
                y += lineHeight;
            }

            if (recipe == null && !item.isEmpty()) {
                graphics.drawString(font, Component.translatable("rsi.aetherworks.hud.no_recipe"), x, y, badColor);
                y += lineHeight;
            }
        } else if (!item.isEmpty()) {
            graphics.drawString(font, Component.translatable("rsi.aetherworks.hud.no_recipe"), x, y, badColor);
            y += lineHeight;
        }

        // Separator + temp range
        y += gap;
        graphics.drawString(font,
                Component.translatable("rsi.aetherworks.hud.temp_control",
                        LeverBinder.getTempMin(), LeverBinder.getTempMax()),
                x, y, color);
        y += lineHeight;

        // Lever status
        if (LeverBinder.isBound()) {
            graphics.drawString(font, Component.translatable("rsi.aetherworks.hud.lever_bound"), x, y, goodColor);
        } else {
            graphics.drawString(font, Component.translatable("rsi.aetherworks.hud.lever_unbound"), x, y, 0xAAAAAA);
        }
        y += lineHeight;

        // Auto-refill
        boolean refillOn = LeverBinder.isAutoRefillEnabled();
        graphics.drawString(font,
                Component.translatable("rsi.aetherworks.hud.auto_refill",
                        Component.translatable(refillOn ? "options.on" : "options.off")),
                x, y, refillOn ? goodColor : 0xAAAAAA);
        y += lineHeight;

    }
}
