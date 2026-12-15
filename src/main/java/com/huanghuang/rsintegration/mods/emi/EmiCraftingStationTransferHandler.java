package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationAccess;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationAvailability;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationMode;
import com.huanghuang.rsintegration.network.craftingstation.CraftingStationJeiTransferPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import dev.emi.emi.api.recipe.EmiPlayerInventory;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.recipe.VanillaEmiRecipeCategories;
import dev.emi.emi.api.recipe.handler.EmiCraftContext;
import dev.emi.emi.api.recipe.handler.EmiRecipeHandler;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** 将 EMI 锻造 / 切石 / 铁砧配方一键填入 RS 终端内嵌工作站，复用现有网络包。 */
final class EmiCraftingStationTransferHandler implements EmiRecipeHandler<GridContainerMenu> {

    @Override
    public EmiPlayerInventory getInventory(AbstractContainerScreen<GridContainerMenu> screen) {
        // of(player) 会重新进入首个处理器的 getInventory。
        var player = screen.getMinecraft().player;
        return player == null ? new EmiPlayerInventory(List.of()) : new EmiPlayerInventory(player);
    }

    @Override
    public boolean supportsRecipe(EmiRecipe recipe) {
        var player = Minecraft.getInstance().player;
        return player != null && player.containerMenu instanceof GridContainerMenu menu
                && transfer(recipe, menu) != null;
    }

    @Override
    public boolean canCraft(EmiRecipe recipe, EmiCraftContext<GridContainerMenu> context) {
        return transfer(recipe, context.getScreenHandler()) != null;
    }

    @Override
    public boolean craft(EmiRecipe recipe, EmiCraftContext<GridContainerMenu> context) {
        GridContainerMenu menu = context.getScreenHandler();
        Transfer transfer = transfer(recipe, menu);
        if (transfer == null) return false;

        CraftingStationAccess access = CraftingStationAccess.access(menu);
        access.rsi$setCraftingStationMode(transfer.mode());
        access.rsi$refreshCraftingStationSlots();
        NetworkHandler.CHANNEL.sendToServer(new CraftingStationJeiTransferPacket(transfer.mode(), transfer.options(),
                transfer.mode() == CraftingStationMode.STONECUTTER ? EmiCraftButtonResolver.recipeId(recipe) : null));
        return true;
    }

    private record Transfer(CraftingStationMode mode, List<List<ItemStack>> options) {}

    @Nullable
    private static Transfer transfer(EmiRecipe recipe, GridContainerMenu menu) {
        if (!(menu instanceof CraftingStationAccess) || menu.getGrid() == null
                || menu.getGrid().getGridType() != GridType.CRAFTING) return null;
        CraftingStationMode mode = targetMode(recipe);
        if (mode == null || !CraftingStationAvailability.isAvailable(mode)) return null;
        var options = collectInputOptions(recipe, inputSlotCount(mode));
        return options.isEmpty() ? null : new Transfer(mode, options);
    }

    static List<List<ItemStack>> collectInputOptions(EmiRecipe recipe, int maxSlots) {
        var inputs = recipe.getInputs();
        if (inputs.size() != maxSlots) return List.of();
        List<List<ItemStack>> options = new ArrayList<>();
        for (EmiIngredient input : inputs) {
            List<ItemStack> candidates = new ArrayList<>();
            if (input != null && !input.isEmpty()) {
                for (EmiStack entry : input.getEmiStacks()) {
                    ItemStack stack = entry.getItemStack();
                    if (!stack.isEmpty()) {
                        int count = (int) Math.max(1L, Math.min(stack.getMaxStackSize(), input.getAmount()));
                        candidates.add(stack.copyWithCount(count));
                    }
                }
            }
            if (candidates.isEmpty()) return List.of();
            options.add(candidates);
        }
        return options;
    }

    @Nullable
    static CraftingStationMode targetMode(@Nullable EmiRecipe recipe) {
        if (recipe == null) return null;
        EmiRecipeCategory category = recipe.getCategory();
        if (category == VanillaEmiRecipeCategories.SMITHING) return CraftingStationMode.SMITHING;
        if (category == VanillaEmiRecipeCategories.STONECUTTING) return CraftingStationMode.STONECUTTER;
        if (category == VanillaEmiRecipeCategories.ANVIL_REPAIRING) return CraftingStationMode.ANVIL;
        Recipe<?> backing = EmiCraftButtonResolver.safeBackingRecipe(recipe);
        if (backing instanceof SmithingRecipe) return CraftingStationMode.SMITHING;
        if (backing instanceof StonecutterRecipe) return CraftingStationMode.STONECUTTER;
        return null;
    }

    private static int inputSlotCount(CraftingStationMode mode) {
        return switch (mode) {
            case SMITHING -> 3;
            case ANVIL -> 2;
            case STONECUTTER -> 1;
            default -> 0;
        };
    }
}
