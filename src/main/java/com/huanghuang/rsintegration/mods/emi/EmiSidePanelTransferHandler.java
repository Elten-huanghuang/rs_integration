package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.sidepanel.RSInventoryTransferPacket;
import com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelState;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import dev.emi.emi.api.recipe.EmiPlayerInventory;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.recipe.handler.EmiCraftContext;
import dev.emi.emi.api.recipe.handler.EmiRecipeHandler;
import dev.emi.emi.registry.EmiRecipeFiller;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.AbstractContainerMenu;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.BiFunction;

/** 开启 RS 侧边栏时，为任意打开容器兜底支持 EMI “+” 配方转移，复用 RSInventoryTransferPacket。 */
final class EmiSidePanelTransferHandler implements EmiRecipeHandler<AbstractContainerMenu> {
    private static final EmiSidePanelTransferHandler INSTANCE = new EmiSidePanelTransferHandler();

    private EmiSidePanelTransferHandler() {}

    static void install() {
        if (!(EmiRecipeFiller.extraHandlers instanceof Fallback)) {
            EmiRecipeFiller.extraHandlers = new Fallback(EmiRecipeFiller.extraHandlers);
        }
    }

    private record Fallback(BiFunction<AbstractContainerMenu, EmiRecipe, EmiRecipeHandler<?>> previous)
            implements BiFunction<AbstractContainerMenu, EmiRecipe, EmiRecipeHandler<?>> {
        @Override
        public EmiRecipeHandler<?> apply(AbstractContainerMenu menu, EmiRecipe recipe) {
            if (previous != null) {
                EmiRecipeHandler<?> existing = previous.apply(menu, recipe);
                if (existing != null) return existing;
            }
            if (menu == null || menu instanceof GridContainerMenu) return null;
            return INSTANCE.supportsRecipe(recipe) ? INSTANCE : null;
        }
    }

    @Override
    public EmiPlayerInventory getInventory(AbstractContainerScreen<AbstractContainerMenu> screen) {
        var player = screen.getMinecraft().player;
        return player == null ? new EmiPlayerInventory(List.of()) : new EmiPlayerInventory(player);
    }

    @Override
    public boolean supportsRecipe(EmiRecipe recipe) {
        return transferId(recipe) != null;
    }

    @Nullable
    private static ResourceLocation transferId(EmiRecipe recipe) {
        if (!SidePanelState.panelVisible || SidePanelState.panelHidden || !RSIntegrationConfig.ENABLE_RS_SIDE_PANEL.get()
                || recipe == null || recipe.getInputs().isEmpty()) return null;
        var level = Minecraft.getInstance().level;
        ResourceLocation id = EmiCraftButtonResolver.recipeId(recipe);
        return level != null && id != null && level.getRecipeManager().byKey(id).isPresent() ? id : null;
    }

    @Override
    public boolean canCraft(EmiRecipe recipe, EmiCraftContext<AbstractContainerMenu> context) {
        return !(context.getScreenHandler() instanceof GridContainerMenu) && supportsRecipe(recipe);
    }

    @Override
    public boolean craft(EmiRecipe recipe, EmiCraftContext<AbstractContainerMenu> context) {
        if (context.getScreenHandler() instanceof GridContainerMenu) return false;
        ResourceLocation recipeId = transferId(recipe);
        if (recipeId == null) return false;
        NetworkHandler.CHANNEL.sendToServer(new RSInventoryTransferPacket(recipeId));
        return true;
    }
}
