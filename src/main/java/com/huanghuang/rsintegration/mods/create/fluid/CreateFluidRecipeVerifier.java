package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.mods.create.fluid.CreateFluidVerifierSupport.EmptyingCheckResult;
import com.huanghuang.rsintegration.mods.create.fluid.CreateFluidVerifierSupport.FillingCheckResult;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandlerItem;

import javax.annotation.Nullable;
import java.util.Objects;
import java.util.function.Function;

/**
 * Create 6.0.8 注液与分液服务端权威配方校验门面。
 *
 * <p>单向委托同包协作者 {@link CreateSpoutFillingVerifier}、{@link CreateItemDrainEmptyingVerifier}
 * 与底层叶子辅助 {@link CreateFluidVerifierSupport}，严格保持类级无环 DAG。</p>
 */
public final class CreateFluidRecipeVerifier {
    /** Create {@code SpoutBlockEntity} 内部储罐容量（1000 mB）。 */
    public static final int SPOUT_TANK_CAPACITY = CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY;
    /** Create {@code ItemDrainBlockEntity} 内部储罐容量（1500 mB）。 */
    public static final int DRAIN_TANK_CAPACITY = CreateFluidVerifierSupport.DRAIN_TANK_CAPACITY;
    /** Create 6.0.8 {@code GenericItemEmptying} 通用容器单次排液上限（1000 mB）。 */
    public static final int GENERIC_EMPTYING_MAX_AMOUNT = CreateFluidVerifierSupport.GENERIC_EMPTYING_MAX_AMOUNT;
    /** 标准玻璃瓶流体容量（250 mB）。 */
    public static final int BOTTLE_AMOUNT = CreateFluidVerifierSupport.BOTTLE_AMOUNT;

    private CreateFluidRecipeVerifier() {}

    /** 服务端核验后的注液结果。 */
    public record VerifiedFilling(
            ItemStack inputItem,
            FluidStack requiredFluid,
            ItemStack expectedOutput,
            boolean fromStaticRecipe,
            @Nullable FillingRecipe staticRecipe) {
        public VerifiedFilling {
            inputItem = inputItem == null ? ItemStack.EMPTY : inputItem.copyWithCount(1);
            requiredFluid = requiredFluid == null ? FluidStack.EMPTY : requiredFluid.copy();
            expectedOutput = expectedOutput == null ? ItemStack.EMPTY : expectedOutput.copy();
        }
    }

    /** 服务端核验后的排液结果。 */
    public record VerifiedEmptying(
            ItemStack inputItem,
            FluidStack drainedFluid,
            ItemStack returnedContainer,
            boolean fromStaticRecipe,
            @Nullable EmptyingRecipe staticRecipe) {
        public VerifiedEmptying {
            inputItem = inputItem == null ? ItemStack.EMPTY : inputItem.copyWithCount(1);
            drainedFluid = drainedFluid == null ? FluidStack.EMPTY : drainedFluid.copy();
            returnedContainer = returnedContainer == null ? ItemStack.EMPTY : returnedContainer.copy();
        }
    }

    // -------------------------------------------------------------------------
    // 注液校验入口（单向委托 CreateSpoutFillingVerifier）
    // -------------------------------------------------------------------------

    @Nullable
    public static VerifiedFilling verifyFilling(
            @Nullable Level level, ItemStack input, FluidStack offeredFluid) {
        return toVerifiedFilling(CreateSpoutFillingVerifier.verifyFilling(
                level, input, offeredFluid, CreateFluidVerifierSupport.DEFAULT_HANDLER_PROVIDER));
    }

    @Nullable
    static VerifiedFilling verifyFilling(
            @Nullable Level level,
            ItemStack input,
            FluidStack offeredFluid,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        return toVerifiedFilling(CreateSpoutFillingVerifier.verifyFilling(level, input, offeredFluid, handlerProvider));
    }

    @Nullable
    public static VerifiedFilling verifyFillingRecipe(@Nullable Level level, @Nullable FillingRecipe candidate) {
        return toVerifiedFilling(CreateSpoutFillingVerifier.verifyFillingRecipe(
                level, candidate, CreateFluidVerifierSupport.DEFAULT_HANDLER_PROVIDER));
    }

    @Nullable
    static VerifiedFilling verifyFillingRecipe(
            @Nullable Level level,
            @Nullable FillingRecipe candidate,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        return toVerifiedFilling(CreateSpoutFillingVerifier.verifyFillingRecipe(level, candidate, handlerProvider));
    }

    public static FillingRecipe buildVerifiedFillingRecipe(ResourceLocation id, VerifiedFilling verified) {
        Objects.requireNonNull(verified, "verified");
        return CreateSpoutFillingVerifier.buildVerifiedFillingRecipe(
                id, verified.inputItem(), verified.requiredFluid(), verified.expectedOutput());
    }

    // -------------------------------------------------------------------------
    // 分液校验入口（单向委托 CreateItemDrainEmptyingVerifier）
    // -------------------------------------------------------------------------

    @Nullable
    public static VerifiedEmptying verifyEmptying(@Nullable Level level, ItemStack input) {
        return toVerifiedEmptying(CreateItemDrainEmptyingVerifier.verifyEmptying(
                level, input, CreateFluidVerifierSupport.DEFAULT_HANDLER_PROVIDER));
    }

    @Nullable
    static VerifiedEmptying verifyEmptying(
            @Nullable Level level,
            ItemStack input,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        return toVerifiedEmptying(CreateItemDrainEmptyingVerifier.verifyEmptying(level, input, handlerProvider));
    }

    @Nullable
    public static VerifiedEmptying verifyEmptyingRecipe(@Nullable Level level, @Nullable EmptyingRecipe candidate) {
        return toVerifiedEmptying(CreateItemDrainEmptyingVerifier.verifyEmptyingRecipe(
                level, candidate, CreateFluidVerifierSupport.DEFAULT_HANDLER_PROVIDER));
    }

    @Nullable
    static VerifiedEmptying verifyEmptyingRecipe(
            @Nullable Level level,
            @Nullable EmptyingRecipe candidate,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        return toVerifiedEmptying(CreateItemDrainEmptyingVerifier.verifyEmptyingRecipe(
                level, candidate, handlerProvider));
    }

    public static EmptyingRecipe buildVerifiedEmptyingRecipe(ResourceLocation id, VerifiedEmptying verified) {
        Objects.requireNonNull(verified, "verified");
        return CreateItemDrainEmptyingVerifier.buildVerifiedEmptyingRecipe(
                id, verified.inputItem(), verified.drainedFluid(), verified.returnedContainer());
    }

    @Nullable
    private static VerifiedFilling toVerifiedFilling(@Nullable FillingCheckResult raw) {
        return raw == null ? null : new VerifiedFilling(
                raw.inputItem(), raw.requiredFluid(), raw.expectedOutput(),
                raw.fromStaticRecipe(), raw.staticRecipe());
    }

    @Nullable
    private static VerifiedEmptying toVerifiedEmptying(@Nullable EmptyingCheckResult raw) {
        return raw == null ? null : new VerifiedEmptying(
                raw.inputItem(), raw.drainedFluid(), raw.returnedContainer(),
                raw.fromStaticRecipe(), raw.staticRecipe());
    }
}
