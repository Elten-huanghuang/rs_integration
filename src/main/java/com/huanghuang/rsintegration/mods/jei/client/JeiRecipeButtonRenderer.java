package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.client.recipe.screen.AltarCraftButtons;
import com.huanghuang.rsintegration.client.recipe.screen.AltarCraftButtons.ButtonBounds;
import com.huanghuang.rsintegration.client.recipe.CraftButtonTextures;
import com.huanghuang.rsintegration.client.recipe.screen.RecipeAvailabilityClient;
import com.huanghuang.rsintegration.crafting.availability.RecipeAvailabilityKey;
import com.huanghuang.rsintegration.mods.embers.EmbersMachineHints;
import com.huanghuang.rsintegration.util.SharedText;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

/** 绘制合成与机器按钮，并显示当前悬停提示。 */
final class JeiRecipeButtonRenderer {
    private JeiRecipeButtonRenderer() {}

    static void drawButtons(GuiGraphics guiGraphics, int mouseX, int mouseY, List<ButtonBounds> positions,
                            Map<Integer, RecipeAvailabilityKey> availabilityKeys,
                            IntConsumer refreshAvailability) {
        if (positions.isEmpty()) return;
        List<Component> tooltip = null;
        for (int i = 0; i < positions.size(); i++) {
            // JEI can invoke draw during a layout swap.  The layout list and
            // the button metadata are rebuilt in separate callbacks; skip a
            // transient entry instead of drawing a stale/misaligned button.
            if (i >= availabilityKeys.size()
                    && i >= AltarCraftButtons.getButtonCount()) continue;
            if (!AltarCraftButtons.isVisible(i)) continue;
            refreshAvailability.accept(i);
            ButtonBounds pos = positions.get(i);
            boolean hovered = pos.contains(mouseX, mouseY);

            var state = RecipeAvailabilityClient.get(availabilityKeys.get(i));
            CraftButtonTextures.craft(guiGraphics, pos.x(), pos.y(), pos.width(), pos.height(), state, hovered);
            if (hovered) {
                var data = AltarCraftButtons.getButtonData(i);
                tooltip = new ArrayList<>();
                if (data != null) {
                    tooltip.add(data.tooltip());
                    for (String key : EmbersMachineHints.tooltipKeys(data.modType())) {
                        tooltip.add(Component.translatable(key));
                    }
                }
                if (availabilityKeys.containsKey(i)) {
                    tooltip.add(Component.translatable(state.translationKey()));
                    tooltip.add(Component.translatable("rsi.recipe.materials.scope"));
                }
            }
        }

        // Draw machine GUI buttons (gear icon to the right of "+" buttons)
        for (int i = 0; i < AltarCraftButtons.getMachineGuiCount(); i++) {
            var pos = AltarCraftButtons.getMachineGuiBounds(i);
            boolean hovered = pos.contains(mouseX, mouseY);
            CraftButtonTextures.machine(guiGraphics, pos.x(), pos.y(), pos.width(), pos.height(), hovered);
            if (hovered) tooltip = List.of(SharedText.OPEN_BOUND_MACHINE.text());
        }
        if (tooltip != null) guiGraphics.renderComponentTooltip(Minecraft.getInstance().font, tooltip, mouseX, mouseY);
    }
}
