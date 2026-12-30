package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.simibubi.create.AllItems;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandlerItem;
import net.minecraftforge.fluids.capability.wrappers.FluidBucketWrapper;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.function.Function;

/**
 * 注液与分液校验器共享的底层常量、内部结果载体与注册表辅助（叶子节点，不反向依赖门面类）。
 */
final class CreateFluidVerifierSupport {
    static final int SPOUT_TANK_CAPACITY = 1000;
    static final int DRAIN_TANK_CAPACITY = 1500;
    static final int GENERIC_EMPTYING_MAX_AMOUNT = 1000;
    static final int BOTTLE_AMOUNT = CreateFluidIngredients.POTION_BOTTLE_AMOUNT;

    private static final ResourceLocation FORGE_MILK_ID = new ResourceLocation("forge", "milk");
    private static final ResourceLocation MC_MILK_ID = new ResourceLocation("minecraft", "milk");
    private static final ResourceLocation BUILDERS_TEA_ITEM_ID = CreateModIds.id("builders_tea");

    static final Function<ItemStack, IFluidHandlerItem> DEFAULT_HANDLER_PROVIDER =
            CreateFluidVerifierSupport::defaultFluidItemHandler;

    private CreateFluidVerifierSupport() {}

    /** 内部注液校验结果载体，由门面转换为公开 {@code VerifiedFilling}。 */
    record FillingCheckResult(
            ItemStack inputItem,
            FluidStack requiredFluid,
            ItemStack expectedOutput,
            boolean fromStaticRecipe,
            @Nullable FillingRecipe staticRecipe) {}

    /** 内部排液校验结果载体，由门面转换为公开 {@code VerifiedEmptying}。 */
    record EmptyingCheckResult(
            ItemStack inputItem,
            FluidStack drainedFluid,
            ItemStack returnedContainer,
            boolean fromStaticRecipe,
            @Nullable EmptyingRecipe staticRecipe) {}

    @Nullable
    private static IFluidHandlerItem defaultFluidItemHandler(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        if (ForgeCapabilities.FLUID_HANDLER_ITEM != null) {
            try {
                var lazy = stack.getCapability(ForgeCapabilities.FLUID_HANDLER_ITEM);
                IFluidHandlerItem cap = lazy == null ? null : lazy.orElse(null);
                if (cap != null) return cap;
            } catch (RuntimeException | LinkageError ignored) {
                // 无头单测中 ForgeCapabilities 为空桩时回退至下方桶包装器。
            }
        }
        if (stack.getItem() instanceof BucketItem) {
            return new FluidBucketWrapper(stack);
        }
        return null;
    }

    static Ingredient exactIngredient(ItemStack stack) {
        ItemStack single = stack.copyWithCount(1);
        return single.hasTag() && !single.getTag().isEmpty()
                ? StrictNBTIngredient.of(single)
                : Ingredient.of(single);
    }

    static boolean isCreatePotionFluid(@Nullable Fluid fluid) {
        if (fluid == null || fluid == Fluids.EMPTY) return false;
        return CreateModIds.FLUID_POTION.equals(fluidKey(fluid));
    }

    static boolean isCreateTeaFluid(@Nullable Fluid fluid) {
        if (fluid == null || fluid == Fluids.EMPTY) return false;
        return CreateModIds.FLUID_TEA.equals(fluidKey(fluid));
    }

    static boolean isMilkFluid(@Nullable Fluid fluid) {
        if (fluid == null || fluid == Fluids.EMPTY) return false;
        ResourceLocation key = fluidKey(fluid);
        if (FORGE_MILK_ID.equals(key) || MC_MILK_ID.equals(key)) return true;
        if (key != null && "milk".equals(key.getPath())) return true;
        return fluid.getBucket() == Items.MILK_BUCKET;
    }

    static ItemStack resolveBuildersTeaStack() {
        try {
            if (AllItems.BUILDERS_TEA != null && AllItems.BUILDERS_TEA.isPresent()) {
                return AllItems.BUILDERS_TEA.asStack();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 回退到注册表查找。
        }
        Item item = lookupItem(BUILDERS_TEA_ITEM_ID);
        return item == null || item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item);
    }

    @Nullable
    static ResourceLocation fluidKey(Fluid fluid) {
        try {
            ResourceLocation key = ForgeRegistries.FLUIDS.getKey(fluid);
            if (key != null) return key;
        } catch (RuntimeException | LinkageError ignored) {
            // 回退到 BuiltInRegistries。
        }
        return BuiltInRegistries.FLUID.getKey(fluid);
    }

    @Nullable
    static Fluid lookupFluid(ResourceLocation id) {
        try {
            Fluid f = ForgeRegistries.FLUIDS.getValue(id);
            if (f != null && f != Fluids.EMPTY) return f;
        } catch (RuntimeException | LinkageError ignored) {
            // 回退到 BuiltInRegistries。
        }
        return BuiltInRegistries.FLUID.get(id);
    }

    @Nullable
    static Item lookupItem(ResourceLocation id) {
        try {
            Item item = ForgeRegistries.ITEMS.getValue(id);
            if (item != null && item != Items.AIR) return item;
        } catch (RuntimeException | LinkageError ignored) {
            // 回退到 BuiltInRegistries。
        }
        return BuiltInRegistries.ITEM.get(id);
    }
}
