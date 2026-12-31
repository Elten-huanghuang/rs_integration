package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.util.SharedText;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.client.recipe.CraftButtonTextures;
import com.huanghuang.rsintegration.client.recipe.screen.RecipeAvailabilityClient;
import com.huanghuang.rsintegration.mods.embers.EmbersMachineHints;
import com.huanghuang.rsintegration.client.recipe.screen.AltarCraftButtons;
import dev.emi.emi.api.widget.Bounds;
import dev.emi.emi.api.widget.Widget;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.ArrayList;

final class EmiCraftButtonWidget extends Widget {
    private static final int SIZE = 10;

    private final Bounds bounds;
    private final EmiCraftButtonSpec spec;
    private final boolean machineButton;

    EmiCraftButtonWidget(int x, int y, EmiCraftButtonSpec spec, boolean machineButton) {
        this.bounds = new Bounds(x, y, SIZE, SIZE);
        this.spec = spec;
        this.machineButton = machineButton;
    }

    @Override
    public Bounds getBounds() {
        return bounds;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        if (!machineButton && !isVisible()) return;
        boolean hovered = bounds.contains(mouseX, mouseY);
        if (machineButton) {
            renderMachineButton(graphics, hovered);
        } else {
            renderCraftButton(graphics, hovered);
        }
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (button != 0 || !bounds.contains(mouseX, mouseY)) return false;
        if (!machineButton && !isVisible()) return false;

        Runnable action = machineButton ? spec.machineAction() : spec.craftAction();
        if (action == null) return false;
        if (!machineButton && isDuplicateRequest()) return true;

        try {
            action.run();
        } catch (RuntimeException exception) {
            RsiCore.LOGGER.error("[RSI-EMI] Button action failed for {}", spec.recipeId(), exception);
        }
        return true;
    }

    @Override
    public List<ClientTooltipComponent> getTooltip(int mouseX, int mouseY) {
        if (!machineButton && !isVisible()) return List.of();
        Component description = machineButton ? SharedText.OPEN_BOUND_MACHINE.text() : spec.tooltip();
        var action = ClientTooltipComponent.create(description.getVisualOrderText());
        if (machineButton) return List.of(action);
        List<ClientTooltipComponent> tooltip = new ArrayList<>();
        tooltip.add(action);
        for (String hint : EmbersMachineHints.tooltipKeys(spec.modType())) {
            tooltip.add(ClientTooltipComponent.create(Component.translatable(hint).getVisualOrderText()));
        }
        if (spec.availabilityKey() != null) {
            var state = RecipeAvailabilityClient.get(spec.availabilityKey());
            tooltip.add(ClientTooltipComponent.create(
                    Component.translatable(state.translationKey()).getVisualOrderText()));
            tooltip.add(ClientTooltipComponent.create(
                    Component.translatable("rsi.recipe.materials.scope").getVisualOrderText()));
        }
        return List.copyOf(tooltip);
    }

    private boolean isVisible() {
        return spec.pattern() != null ? spec.pattern().visible()
                : AltarCraftButtons.isVisible(spec.recipeId(), spec.modType());
    }

    private boolean isDuplicateRequest() {
        return AltarCraftButtons.isDuplicateRequest(spec.recipeId(), "[RSI-EMI]");
    }

    private void renderCraftButton(GuiGraphics graphics, boolean hovered) {
        CraftButtonTextures.craft(graphics, bounds.x(), bounds.y(), bounds.width(), bounds.height(),
                RecipeAvailabilityClient.get(spec.availabilityKey()), hovered);
    }

    private void renderMachineButton(GuiGraphics graphics, boolean hovered) {
        CraftButtonTextures.machine(graphics, bounds.x(), bounds.y(), bounds.width(), bounds.height(), hovered);
    }
}
