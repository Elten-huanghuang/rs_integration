package com.huanghuang.rsintegration.feature.sidepanel;



import com.huanghuang.rsintegration.network.packet.NetworkHandler;import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.util.ModIds;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.transfer.IUniversalRecipeTransferHandler;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.fml.ModList;

import java.util.Optional;

/**
 * JEI 通用配方转移处理器：任意打开的容器都能启用标准 JEI “+” 按钮，无需打开 RS 网格界面。
 * <p>
 * RS 自带的 {@code GridRecipeTransferHandler} 只匹配 {@code GridContainerMenu}，
 * 关闭网格后 “+” 按钮会消失；本处理器匹配任意 {@code AbstractContainerMenu}，
 * 在开启 RS 侧栏时提供同样的 JEI→RS→物品栏一键转移。
 */
public final class RSInventoryTransferHandler
        implements IUniversalRecipeTransferHandler<AbstractContainerMenu> {

    @Override
    public Class<? extends AbstractContainerMenu> getContainerClass() {
        return AbstractContainerMenu.class;
    }

    @Override
    public Optional<MenuType<AbstractContainerMenu>> getMenuType() {
        return Optional.empty();
    }

    @Override
    public IRecipeTransferError transferRecipe(AbstractContainerMenu container, Object recipe,
                                                IRecipeSlotsView recipeSlots,
                                                Player player, boolean maxTransfer,
                                                boolean doTransfer) {
        if (!doTransfer) return null;
        if (!RSIntegrationConfig.ENABLE_RS_SIDE_PANEL.get()) return null;
        if (!ModList.get().isLoaded(ModIds.REFINED_STORAGE)) return null;

        ResourceLocation recipeId = extractRecipeId(recipe);
        if (recipeId == null) return null;

        NetworkHandler.CHANNEL.sendToServer(
                new RSInventoryTransferPacket(recipeId));
        return null;
    }

    private static ResourceLocation extractRecipeId(Object recipe) {
        if (recipe instanceof Recipe<?> r) {
            return r.getId();
        }
        try {
            return (ResourceLocation) recipe.getClass().getMethod("getId").invoke(recipe);
        } catch (Exception e) {
            return null;
        }
    }
}
