package com.huanghuang.rsintegration.mods.jei;

import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationAccess;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationAvailability;
import com.huanghuang.rsintegration.network.craftingstation.CraftingStationJeiTransferPacket;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationMode;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.refinedmods.refinedstorage.RS;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.integration.jei.GridRecipeTransferHandler;
import com.refinedmods.refinedstorage.network.grid.GridTransferMessage;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandler;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandlerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.vanilla.IJeiAnvilRecipe;
import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** 将原版/模组锻造配方填入 RSI 内嵌锻造台。 */
public final class SmithingJeiTransferHandler implements IRecipeTransferHandler<GridContainerMenu, Object> {
    @Nullable
    private static SmithingJeiTransferHandler activeHandler;
    /** 在保留 RS 库存预检查时跳过 RSI 的再次拦截。 */
    private static final ThreadLocal<Boolean> BYPASS_INTERCEPT =
            ThreadLocal.withInitial(() -> false);
    private final IRecipeTransferHandlerHelper helper;

    public SmithingJeiTransferHandler(IRecipeTransferHandlerHelper helper) {
        this.helper = helper;
        activeHandler = this;
    }

    @Override
    public Class<GridContainerMenu> getContainerClass() {
        return GridContainerMenu.class;
    }

    @Override
    public Optional<MenuType<GridContainerMenu>> getMenuType() {
        return Optional.empty();
    }

    @Override
    @SuppressWarnings("unchecked")
    public RecipeType<Object> getRecipeType() {
        return null;
    }

    public static IRecipeTransferError intercept(GridContainerMenu container, Object recipe,
                                                  IRecipeSlotsView recipeSlots, Player player,
                                                  boolean maxTransfer, boolean doTransfer) {
        if (BYPASS_INTERCEPT.get()) return null;
        SmithingJeiTransferHandler handler = activeHandler;
        return handler == null ? null : handler.transferRecipe(container, recipe, recipeSlots,
                player, maxTransfer, doTransfer);
    }

    /** 调用 RS 原版处理器执行库存预检查，保留 JEI 加号的缺料提示。 */
    private static IRecipeTransferError refinedStoragePreflight(GridContainerMenu container, Object recipe,
                                                                  IRecipeSlotsView recipeSlots, Player player,
                                                                  boolean maxTransfer) {
        boolean previous = BYPASS_INTERCEPT.get();
        BYPASS_INTERCEPT.set(true);
        try {
            return GridRecipeTransferHandler.INSTANCE.transferRecipe(container, recipe, recipeSlots,
                    player, maxTransfer, false);
        } finally {
            BYPASS_INTERCEPT.set(previous);
        }
    }

    public static boolean isPreflightInProgress() {
        return BYPASS_INTERCEPT.get();
    }

    /** 直接发送 RS 网格转移消息，将不可用工作站的材料放进 3x3 网格。 */
    public static IRecipeTransferError fallbackToRefinedStorage(GridContainerMenu container, Object recipe,
                                                                 IRecipeSlotsView recipeSlots, Player player,
                                                                 boolean maxTransfer, boolean doTransfer) {
        if (!doTransfer) return null;
        List<List<ItemStack>> inputs = new ArrayList<>();
        for (IRecipeSlotView view : recipeSlots.getSlotViews(RecipeIngredientRole.INPUT)) {
            inputs.add(view.getItemStacks().map(ItemStack::copy).toList());
        }
        RS.NETWORK_HANDLER.sendToServer(new GridTransferMessage(inputs));
        return null;
    }

    @Override
    public IRecipeTransferError transferRecipe(GridContainerMenu container, Object recipe,
                                                IRecipeSlotsView recipeSlots, Player player,
                                                boolean maxTransfer, boolean doTransfer) {
        // 样板终端需要 RS 原生加工样板协议，同时填入输入、输出和流体。
        if (container.getGrid() == null
                || container.getGrid().getGridType() != GridType.CRAFTING) {
            return GridRecipeTransferHandler.INSTANCE.transferRecipe(container, recipe, recipeSlots,
                    player, maxTransfer, doTransfer);
        }
        CraftingStationMode targetMode = targetMode(recipe);
        if (targetMode == null) {
            return GridRecipeTransferHandler.INSTANCE.transferRecipe(container, recipe, recipeSlots,
                    player, maxTransfer, doTransfer);
        }
        if (!doTransfer) {
            return refinedStoragePreflight(container, recipe, recipeSlots, player, maxTransfer);
        }
        // 虚拟工作站不可用时，交还给 RS 原版处理器，将材料填入 3x3 合成网格。
        if (!CraftingStationAvailability.isAvailable(targetMode)) {
            return fallbackToRefinedStorage(container, recipe, recipeSlots, player, maxTransfer, doTransfer);
        }
        List<List<ItemStack>> options = new ArrayList<>();
        for (IRecipeSlotView view : recipeSlots.getSlotViews(RecipeIngredientRole.INPUT)) {
            options.add(view.getItemStacks().map(ItemStack::copy).toList());
            int targetSlots = inputSlotCount(targetMode);
            if (options.size() == targetSlots) break;
        }
        // 模式校验、切换和物品提取全部由服务端按顺序完成。
        CraftingStationAccess access = CraftingStationAccess.access(container);
        access.rsi$setCraftingStationMode(targetMode);
        access.rsi$refreshCraftingStationSlots();
        NetworkHandler.CHANNEL.sendToServer(new CraftingStationJeiTransferPacket(targetMode, options,
                recipe instanceof StonecutterRecipe stonecutter ? stonecutter.getId() : null));
        return null;
    }

    @Nullable
    static CraftingStationMode targetMode(@Nullable Object recipe) {
        if (recipe instanceof SmithingRecipe) return CraftingStationMode.SMITHING;
        if (recipe instanceof IJeiAnvilRecipe) return CraftingStationMode.ANVIL;
        if (recipe instanceof StonecutterRecipe) return CraftingStationMode.STONECUTTER;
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
