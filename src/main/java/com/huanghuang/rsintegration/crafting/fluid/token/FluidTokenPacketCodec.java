package com.huanghuang.rsintegration.crafting.fluid.token;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;

/** 用原版物品栈格式传输流体凭据，凭据数量以 mB 保存。 */
public final class FluidTokenPacketCodec {
    private FluidTokenPacketCodec() {}

    /** 原版物品数量只传一个字节，流体数量通过 NBT 保存，避免 250 mB 被截断。 */
    public static void write(FriendlyByteBuf buffer, ItemStack stack) {
        if (!FluidTokenItem.isToken(stack)) { buffer.writeItem(stack); return; }
        ItemStack encoded = stack.copyWithCount(1);
        encoded.getOrCreateTag().putInt("RSIFluidAmount", stack.getCount());
        buffer.writeItem(encoded);
    }

    public static ItemStack read(FriendlyByteBuf buffer) {
        ItemStack stack = buffer.readItem();
        if (FluidTokenItem.isToken(stack) && stack.getTag() != null) {
            int amount = stack.getTag().contains("RSIFluidAmount")
                    ? stack.getTag().getInt("RSIFluidAmount") : stack.getCount();
            if (amount <= 0) throw new DecoderException("流体数量必须为正数");
            stack.setCount(amount);
            stack.getTag().remove("RSIFluidAmount");
        }
        return stack;
    }
}
