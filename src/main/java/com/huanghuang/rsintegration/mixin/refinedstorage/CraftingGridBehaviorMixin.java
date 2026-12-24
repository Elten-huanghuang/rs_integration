package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.INetworkAwareGrid;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.refinedmods.refinedstorage.apiimpl.network.grid.CraftingGridBehavior;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.ItemHandlerHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 对合成网格 JEI 配方填充做两阶段条件式 NBT 匹配：
 * 原版流程先完成全部槽位的精确 NBT 提取；本 Mixin 在末尾仅对仍为空的槽位，
 * 且仅针对不带非空 NBT 的配方候选，按“网络优先、背包其次”做忽略 NBT 降级填充。
 */
@Mixin(value = CraftingGridBehavior.class, remap = false)
public class CraftingGridBehaviorMixin {

    @Inject(method = "onRecipeTransfer", at = @At("TAIL"), remap = false)
    private void rsi$fallbackLooseTransfer(INetworkAwareGrid grid, Player player, ItemStack[][] recipe,
                                           CallbackInfo ci) {
        if (grid.getGridType() != GridType.CRAFTING) {
            return;
        }
        CraftingContainer craftingMatrix = grid.getCraftingMatrix();
        if (craftingMatrix == null || recipe == null) {
            return;
        }

        INetwork network = grid.getNetwork();
        boolean canExtractFromNetwork = network != null
                && grid.isGridActive()
                && network.getSecurityManager().hasPermission(Permission.EXTRACT, player);
        IComparer comparer = API.instance().getComparer();

        int limit = Math.min(craftingMatrix.getContainerSize(), recipe.length);
        for (int slot = 0; slot < limit; slot++) {
            if (!craftingMatrix.getItem(slot).isEmpty()) {
                continue;
            }
            ItemStack[] possibilities = recipe[slot];
            if (possibilities == null || possibilities.length == 0) {
                continue;
            }

            if (canExtractFromNetwork && rsi$extractLooseFromNetwork(network, player, craftingMatrix, slot, possibilities)) {
                continue;
            }
            rsi$extractLooseFromInventory(comparer, player, craftingMatrix, slot, possibilities);
        }
    }

    @Unique
    private static boolean rsi$extractLooseFromNetwork(INetwork network, Player player,
                                                       CraftingContainer craftingMatrix, int slot,
                                                       ItemStack[] possibilities) {
        for (ItemStack candidate : possibilities) {
            if (candidate == null || candidate.isEmpty() || rsi$requiresNbt(candidate)) {
                continue;
            }
            ItemStack extracted = network.extractItem(candidate, candidate.getCount(), 0, Action.PERFORM);
            if (!extracted.isEmpty()) {
                craftingMatrix.setItem(slot, extracted);
                network.getItemStorageTracker().changed(player, extracted.copy());
                return true;
            }
        }
        return false;
    }

    @Unique
    private static void rsi$extractLooseFromInventory(IComparer comparer, Player player,
                                                      CraftingContainer craftingMatrix, int slot,
                                                      ItemStack[] possibilities) {
        int invSize = player.getInventory().getContainerSize();
        int fallbackSlot = -1;
        for (ItemStack candidate : possibilities) {
            if (candidate == null || candidate.isEmpty() || rsi$requiresNbt(candidate)) {
                continue;
            }
            for (int invSlot = 0; invSlot < invSize; invSlot++) {
                ItemStack stackInSlot = player.getInventory().getItem(invSlot);
                if (stackInSlot.isEmpty() || !comparer.isEqual(candidate, stackInSlot, 0)) {
                    continue;
                }
                // 优先取无非空 NBT 的槽位（例如仅带空 {} tag 的物品），避免误用带附魔/自定义 NBT 的物品。
                if (!rsi$requiresNbt(stackInSlot)) {
                    craftingMatrix.setItem(slot, ItemHandlerHelper.copyStackWithSize(stackInSlot, 1));
                    player.getInventory().removeItem(invSlot, 1);
                    return;
                }
                if (fallbackSlot < 0) {
                    fallbackSlot = invSlot;
                }
            }
        }
        if (fallbackSlot >= 0) {
            ItemStack stackInSlot = player.getInventory().getItem(fallbackSlot);
            craftingMatrix.setItem(slot, ItemHandlerHelper.copyStackWithSize(stackInSlot, 1));
            player.getInventory().removeItem(fallbackSlot, 1);
        }
    }

    @Unique
    private static boolean rsi$requiresNbt(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        CompoundTag tag = stack.getTag();
        if (tag == null || tag.isEmpty()) {
            return false;
        }
        // 可损坏物品构造时会自动写入默认 {Damage: 0}，不视为显式 NBT 要求。
        if (stack.isDamageableItem() && tag.size() == 1
                && tag.contains("Damage", Tag.TAG_INT) && tag.getInt("Damage") == 0) {
            return false;
        }
        return true;
    }
}
