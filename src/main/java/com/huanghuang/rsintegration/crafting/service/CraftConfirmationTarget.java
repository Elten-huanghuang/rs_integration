package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenPacketCodec;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import io.netty.buffer.Unpooled;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.ForgeCapabilities;

import javax.annotation.Nullable;
import java.util.Objects;

/** 确认参数使用客户端实际收到的物品身份，执行仍使用服务端保存的原始目标。 */
public final class CraftConfirmationTarget {
    private static final ResourceLocation UNDYING_CHARM = ResourceLocation.parse("ars_additions:undying_charm");

    private CraftConfirmationTarget() {}

    public static ItemStack executionTarget(PlanResponse plan) {
        ItemStack clicked = plan.clickedOutput();
        return clicked == null || clicked.isEmpty() ? plan.targetResult() : clicked;
    }

    public static boolean matches(ItemStack planned, ItemStack confirmed) {
        if (planned == null || planned.isEmpty() || confirmed == null || confirmed.isEmpty()
                || !ItemStack.isSameItem(planned, confirmed)) return false;
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            // 与 PlanResponsePacket 使用相同的同步投影，包括模组 getShareTag/readShareTag。
            // 完整物品比较还会检查未传给客户端的 ForgeCaps，不能用于确认网络包。
            FluidTokenPacketCodec.write(buffer, planned);
            ItemStack displayed = FluidTokenPacketCodec.read(buffer);
            CompoundTag displayedTag = nonEmptyTag(displayed);
            CompoundTag confirmedTag = nonEmptyTag(confirmed);
            if (Objects.equals(displayedTag, confirmedTag)) return true;
            if (displayedTag != null || confirmedTag == null
                    || !UNDYING_CHARM.equals(BuiltInRegistries.ITEM.getKey(displayed.getItem()))) return false;

            // Curios 查询物品能力时会触发护符的延迟初始化；只在预览副本上重现，不跳过标签比较。
            displayed.getCapability(ForgeCapabilities.ITEM_HANDLER);
            return Objects.equals(nonEmptyTag(displayed), confirmedTag);
        } finally {
            buffer.release();
        }
    }

    @Nullable
    private static CompoundTag nonEmptyTag(ItemStack stack) {
        // 宝石等物品的提示会调用 getOrCreateTag，只有空标签时不改变确认目标。
        CompoundTag tag = stack.getTag();
        return tag == null || tag.isEmpty() ? null : tag;
    }
}
