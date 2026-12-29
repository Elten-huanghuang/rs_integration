package com.huanghuang.rsintegration.feature.goety.brewing;

import com.Polarice3.Goety.common.blocks.BrewCauldronBlock;
import com.Polarice3.Goety.common.blocks.entities.BrewCauldronBlockEntity;
import com.Polarice3.Goety.utils.BrewUtils;
import com.Polarice3.Goety.utils.SEHelper;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.*;
import net.minecraft.world.item.alchemy.*;
import net.minecraft.world.phys.*;

public final class NativeCauldronActions {
    private NativeCauldronActions() {}
    /** 调用方校验巨勺与供能后直接启动原生炼制，不改动玩家手持物品。 */
    public static boolean stir(ServerPlayer player, BrewCauldronBlockEntity be) {
        GoetyCauldronCompat.brew(be, player);
        return be.isBrewing;
    }
    /** 使用一个玻璃瓶执行原生装瓶，并返回实际产物；失败时返回空栈。 */
    public static ItemStack bottle(ServerPlayer player, BrewCauldronBlockEntity be) {
        if (be.mode != BrewCauldronBlockEntity.Mode.COMPLETED
                || be.getBlockState().getValue(BrewCauldronBlock.LEVEL) <= 0) {
            return ItemStack.EMPTY;
        }
        int beforeWater = be.getBlockState().getValue(BrewCauldronBlock.LEVEL);
        int beforeBonus = GoetyCauldronCompat.takeBrewCount(be);
        var beforeMode = be.mode;
        ItemStack result = useContainer(player, be, new ItemStack(Items.GLASS_BOTTLE));
        boolean changed = beforeWater != be.getBlockState().getValue(BrewCauldronBlock.LEVEL)
                || beforeMode != be.mode
                || beforeBonus >= 0 && (long) GoetyCauldronCompat.takeBrewCount(be) == (long) beforeBonus + 1L;
        if (!changed || result.isEmpty() || result.is(Items.GLASS_BOTTLE)) return ItemStack.EMPTY;
        return result;
    }
    /** 原生 takeBrew 可能因装备或附魔额外产出，每次交互只结算一次。 */
    public static ItemStack collectCraft(ServerPlayer player, BrewCauldronBlockEntity be, ItemStack tool) {
        var level = be.getLevel();
        if (!GoetyCauldronCompat.isCrafted(be) || level == null
                || level.getBlockEntity(be.getBlockPos()) != be) return ItemStack.EMPTY;
        var state = level.getBlockState(be.getBlockPos());
        if (!state.hasProperty(BrewCauldronBlock.LEVEL)) return ItemStack.EMPTY;
        int beforeWater = state.getValue(BrewCauldronBlock.LEVEL);
        int beforeBonus = GoetyCauldronCompat.takeBrewCount(be);
        if (beforeWater <= 0 || beforeBonus < 0) return ItemStack.EMPTY;
        // 容器预留后重新验证；变动或无权领取时由调用方退回容器，未执行原生 takeBrew。
        var craft = GoetyCauldronCompat.claimableCraft(player, be);
        if (craft == null || !craft.acceptsContainer(tool)) return ItemStack.EMPTY;
        var output = craft.output().copy();
        int remaining = be.getTargetLevel(tool, player);
        if (!CauldronAccess.craftTakeAccepted(beforeWater, beforeBonus, remaining,
                GoetyCauldronCompat.takeBrewCount(be))) return ItemStack.EMPTY;
        // 普通非末份领取必须真正更新液位；奖励份由已增长的原生计数证明。
        if (remaining != beforeWater && remaining > 0
                && !level.setBlockAndUpdate(be.getBlockPos(), state.setValue(BrewCauldronBlock.LEVEL, remaining))) {
            return ItemStack.EMPTY;
        }
        if (remaining == 0) {
            be.mode = be.reset();
            level.setBlockAndUpdate(be.getBlockPos(), state.setValue(BrewCauldronBlock.LEVEL, 0));
        }
        if (tool.is(Items.GLASS_BOTTLE)) SEHelper.increaseBottling(player);
        be.markUpdated();
        return output;
    }

    public static boolean water(ItemStack stack) {
        return stack.is(Items.WATER_BUCKET) || stack.is(Items.POTION) && PotionUtils.getPotion(stack) == Potions.WATER;
    }
    /** 执行一次明确的容器交互，不经过空坩埚的异常处理路径。 */
    public static ItemStack useContainer(ServerPlayer player, BrewCauldronBlockEntity be, ItemStack one) {
        var level = be.getLevel();
        var state = be.getBlockState();
        if (level == null || !state.hasProperty(BrewCauldronBlock.LEVEL)) return one;
        int water = state.getValue(BrewCauldronBlock.LEVEL);
        if (one.is(Items.GLASS_BOTTLE) && water <= 0) return one;
        if (water == 4) {
            // 原生颜色动画使用 4 表示坩埚已满，不代表还有第四份药剂。
            be.update = 0;
            state = state.setValue(BrewCauldronBlock.LEVEL, 3);
            level.setBlockAndUpdate(be.getBlockPos(), state);
        }
        if (player.isCreative()) return creativeExchange(player, be, one);
        var original = player.getMainHandItem();
        player.setItemInHand(InteractionHand.MAIN_HAND, one);
        try {
            state.use(level, player, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(be.getBlockPos()), Direction.UP, be.getBlockPos(), false));
            return player.getMainHandItem();
        } finally {
            player.setItemInHand(InteractionHand.MAIN_HAND, original);
            player.getInventory().setChanged();
        }
    }
    private static ItemStack creativeExchange(ServerPlayer player, BrewCauldronBlockEntity be, ItemStack one) {
        // 方块交互的创造模式分支会将产物放入玩家背包；编辑器需按相同规则只结算一次，
        // 并将结果交还给自己的实际物品槽。
        ItemStack output;
        if (one.is(Items.WATER_BUCKET)) output = new ItemStack(Items.BUCKET);
        else if (water(one)) output = new ItemStack(Items.GLASS_BOTTLE);
        else if (one.is(Items.GLASS_BOTTLE)) {
            output = be.mode == BrewCauldronBlockEntity.Mode.COMPLETED ? bottledBrew(be)
                    : PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        } else return one;
        int target = be.getTargetLevel(one, player); // 包含原生装瓶折扣，此处只调用一次。
        if (target < 0) return one;
        if (one.is(Items.GLASS_BOTTLE) && be.mode == BrewCauldronBlockEntity.Mode.COMPLETED)
            SEHelper.increaseBottling(player);
        if (target == 0) be.mode = be.reset();
        be.getLevel().setBlockAndUpdate(be.getBlockPos(), be.getBlockState().setValue(BrewCauldronBlock.LEVEL, target));
        be.markUpdated(); return output;
    }
    private static ItemStack bottledBrew(BrewCauldronBlockEntity be) {
        ItemStack brew = be.getBrew().copy();
        return BrewUtils.setCustomEffects(brew, PotionUtils.getMobEffects(brew), BrewUtils.getBrewEffects(brew));
    }
}
