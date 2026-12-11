package com.huanghuang.rsintegration.crafting.fluid.token;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Function;

/** 递归账本中的流体凭据；数量按 mB 计算，写回 RS 时还原为流体。 */
public final class FluidTokenItem extends Item {
    private final Function<CompoundTag, ItemStack> legacyRefund;

    public FluidTokenItem(Function<CompoundTag, ItemStack> legacyRefund) {
        super(new Properties());
        this.legacyRefund = legacyRefund;
    }

    public static boolean isToken(ItemStack stack) { return stack.getItem() instanceof FluidTokenItem; }

    public static FluidStack fluid(ItemStack stack) {
        if (!isToken(stack) || stack.getTag() == null) return FluidStack.EMPTY;
        FluidStack result = FluidStack.loadFluidStackFromNBT(stack.getTag());
        if (!result.isEmpty()) result.setAmount(stack.getCount());
        return result;
    }

    public static ItemStack token(FluidStack fluid) {
        return token(RsiItems.ALCHEMIST_INK_FLUID.get(), fluid);
    }

    public static ItemStack token(Item item, FluidStack fluid) {
        if (fluid.isEmpty()) return ItemStack.EMPTY;
        ItemStack result = new ItemStack(item, fluid.getAmount());
        FluidStack identity = fluid.copy();
        identity.setAmount(1);
        result.setTag(identity.writeToNBT(new CompoundTag()));
        return result;
    }

    /** 将公共流体身份映射为内部账本使用的显示/传输凭证。 */
    public static ItemStack tokenFor(
            IntegrationResourceKey resource,
            int amount
    ) {
        if (resource == null
                || resource.kind()
                != IntegrationResourceKey.ResourceKind.FLUID
                || amount <= 0
                || !RsiItems.ALCHEMIST_INK_FLUID.isPresent()) {
            return ItemStack.EMPTY;
        }
        var fluid = ForgeRegistries.FLUIDS.getValue(resource.id());
        if (fluid == null || fluid == Fluids.EMPTY) {
            return ItemStack.EMPTY;
        }
        FluidStack stack = new FluidStack(fluid, amount);
        CompoundTag identity = resource.identity();
        if (!identity.isEmpty()) stack.setTag(identity);
        return token(stack);
    }

    /** 凭证只在内部存储边界出现，公共资源身份必须恢复成流体。 */
    @Nullable
    public static IntegrationResourceKey resource(ItemStack stack) {
        FluidStack fluid = fluid(stack);
        return fluid.isEmpty()
                ? null
                : IntegrationResourceKey.fluid(fluid);
    }

    /**
     * 比较流体凭据所代表的流体身份。数量由 ItemStack 数量承载，外层 NBT 的
     * Amount 仅用于序列化，不能参与图产物身份比较。
     */
    public static boolean sameIdentity(ItemStack first, ItemStack second) {
        if (!isToken(first) || !isToken(second) || first.getItem() != second.getItem()) return false;
        FluidStack firstFluid = fluid(first);
        FluidStack secondFluid = fluid(second);
        return !firstFluid.isEmpty() && !secondFluid.isEmpty()
                && firstFluid.isFluidEqual(secondFluid);
    }

    @Override
    public Component getName(ItemStack stack) {
        FluidStack fluid = fluid(stack);
        return fluid.isEmpty() ? super.getName(stack) : fluid.getDisplayName();
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level,
                                List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("rsi.fluid_recovery.legacy_hint"));
    }

    /** 兼容旧版本已掉落的内部凭据；右键封装成正常的退款物品。 */
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack held = player.getItemInHand(hand);
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResultHolder.sidedSuccess(held, level.isClientSide);
        }
        if (held.getTag() == null || held.getCount() <= 0) return InteractionResultHolder.fail(held);
        CompoundTag fluid = held.getTag().copy();
        fluid.putInt("Amount", held.getCount());
        try {
            ItemStack voucher = legacyRefund.apply(fluid);
            serverPlayer.setItemInHand(hand, voucher);
            serverPlayer.displayClientMessage(
                    Component.translatable("rsi.fluid_recovery.legacy_transferred"), true);
            return InteractionResultHolder.consume(voucher);
        } catch (IllegalArgumentException invalid) {
            return InteractionResultHolder.fail(held);
        }
    }
}
