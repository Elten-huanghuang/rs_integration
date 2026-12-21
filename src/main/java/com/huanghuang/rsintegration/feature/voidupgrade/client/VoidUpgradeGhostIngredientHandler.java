package com.huanghuang.rsintegration.feature.voidupgrade.client;

import mezz.jei.api.gui.handlers.IGhostIngredientHandler;
import mezz.jei.api.ingredients.ITypedIngredient;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.function.Consumer;

public final class VoidUpgradeGhostIngredientHandler
        implements IGhostIngredientHandler<VoidUpgradeScreen> {
    @Override
    @SuppressWarnings("unchecked")
    public <I> List<Target<I>> getTargetsTyped(VoidUpgradeScreen screen,
                                                ITypedIngredient<I> ingredient,
                                                boolean doStart) {
        if (!(ingredient.getIngredient() instanceof ItemStack stack) || stack.isEmpty()) return List.of();
        return List.of(target(screen.getGhostIngredientArea(), screen::acceptGhostIngredient),
                target(screen.getProbeArea(), screen::testStack), target(screen.getRuleArea(), screen::addStack));
    }

    private static <I> Target<I> target(Rect2i area, Consumer<ItemStack> action) {
        return new Target<>() {
            @Override public Rect2i getArea() { return area; }
            @Override public void accept(I value) {
                if (value instanceof ItemStack dropped) action.accept(dropped.copy());
            }
        };
    }

    @Override
    public void onComplete() {}
}
