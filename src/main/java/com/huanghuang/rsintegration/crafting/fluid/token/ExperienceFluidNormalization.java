package com.huanghuang.rsintegration.crafting.fluid.token;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/** 精妙经验进入 RS 时按等量 mB 统一身份，不依赖精妙核心的类。 */
public final class ExperienceFluidNormalization {
    private static final ResourceLocation RSI_EXPERIENCE_ID = new ResourceLocation("rs_integration", "experience");
    private static final Set<ResourceLocation> SOPHISTICATED_EXPERIENCE = Set.of(
            new ResourceLocation("sophisticatedcore", "xp_still"),
            new ResourceLocation("sophisticatedcore", "xp_flowing"));
    private static volatile Supplier<Fluid> experienceFluidSupplier = () -> {
        Fluid fluid = ForgeRegistries.FLUIDS.getValue(RSI_EXPERIENCE_ID);
        return fluid == null || fluid == Fluids.EMPTY ? null : fluid;
    };

    private ExperienceFluidNormalization() {}

    public static void registerExperienceFluid(Supplier<Fluid> supplier) {
        if (supplier != null) experienceFluidSupplier = supplier;
    }

    private static Fluid resolveExperienceFluid() {
        return experienceFluidSupplier.get();
    }

    /** 等待项、直接抽取和入网收货沿用同一条等量 mB 规则，保留流体 NBT。 */
    public static IntegrationResourceKey normalizeResource(IntegrationResourceKey resource) {
        if (resource.kind() != IntegrationResourceKey.ResourceKind.FLUID) return resource;
        ResourceLocation id = normalizeFluidId(resource.id());
        return id.equals(resource.id()) ? resource
                : new IntegrationResourceKey(resource.kind(), id, resource.identity());
    }

    /** 粗筛和完整资源键共用身份转换，避免经验流体别名在复制 NBT 前被漏掉。 */
    public static ResourceLocation normalizeFluidId(ResourceLocation id) {
        if (!SOPHISTICATED_EXPERIENCE.contains(id)) return id;
        Fluid fluid = resolveExperienceFluid();
        if (fluid == null) return id;
        ResourceLocation key = ForgeRegistries.FLUIDS.getKey(fluid);
        return key != null ? key : id;
    }

    public static boolean canNormalize(FluidStack stack) {
        if (stack.isEmpty() || resolveExperienceFluid() == null) return false;
        ResourceLocation id = ForgeRegistries.FLUIDS.getKey(stack.getFluid());
        // 不按经验标签泛化转换，避免误用其他模组的经验换算比例。
        return id != null && SOPHISTICATED_EXPERIENCE.contains(id);
    }

    /** 调用者先检查 canNormalize；模拟与实际插入复用相同的身份转换。 */
    public static FluidStack insertConverted(FluidStack original, int amount,
                                              Function<FluidStack, FluidStack> insertion) {
        Fluid target = resolveExperienceFluid();
        if (target == null) return original.copy();
        FluidStack converted = new FluidStack(target, amount, original.getTag());
        FluidStack remainder = insertion.apply(converted);
        if (remainder.isEmpty()) return FluidStack.EMPTY;

        // 只转换接收部分；背包或管道中的余量仍是原流体，不能被动换液。
        FluidStack originalRemainder = original.copy();
        originalRemainder.setAmount(remainder.getAmount());
        return originalRemainder;
    }
}
