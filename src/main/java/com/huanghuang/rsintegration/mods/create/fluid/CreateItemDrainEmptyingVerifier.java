package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.mods.create.fluid.CreateFluidVerifierSupport.EmptyingCheckResult;
import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.content.fluids.transfer.GenericItemEmptying;
import com.simibubi.create.content.processing.recipe.ProcessingRecipeBuilder;
import net.createmod.catnip.data.Pair;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
import net.minecraftforge.fluids.capability.IFluidHandlerItem;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.RecipeWrapper;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Create 6.0.8 分液池（{@code ItemDrainBlockEntity}）服务端权威排液校验器。
 *
 * <p>单向依赖 {@link CreateFluidVerifierSupport}，不反向引用门面类 {@code CreateFluidRecipeVerifier}。</p>
 */
final class CreateItemDrainEmptyingVerifier {
    private CreateItemDrainEmptyingVerifier() {}

    @Nullable
    static EmptyingCheckResult verifyEmptying(
            @Nullable Level level,
            ItemStack input,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        if (input == null || input.isEmpty()) return null;
        ItemStack single = input.copyWithCount(1);

        // 1. 药水瓶特例必须最优先（与 GenericItemEmptying 一致）。
        if (CreateFluidIngredients.isPotionBottle(single)) {
            FluidStack fluid = potionFluidForEmptying(single);
            if (fluid.isEmpty() || fluid.getAmount() > CreateFluidVerifierSupport.DRAIN_TANK_CAPACITY) return null;
            return new EmptyingCheckResult(single, fluid, new ItemStack(Items.GLASS_BOTTLE), false, null);
        }

        // 2. 静态 AllRecipeTypes.EMPTYING 配方。
        EmptyingRecipe staticMatch = findStaticEmptyingRecipe(level, single);
        if (staticMatch != null) {
            FluidStack outFluid;
            try {
                outFluid = staticMatch.getResultingFluid().copy();
            } catch (RuntimeException ignored) {
                return null;
            }
            if (outFluid.isEmpty() || outFluid.getAmount() > CreateFluidVerifierSupport.DRAIN_TANK_CAPACITY) {
                return null;
            }
            ItemStack returned = staticEmptyingReturnedItem(staticMatch);
            return new EmptyingCheckResult(single, outFluid, returned, true, staticMatch);
        }

        // 3. 通用 Forge IFluidHandlerItem（单次上限 1000 mB，保留部分排液后的余液容器 NBT）。
        ItemStack simCopy = single.copyWithCount(1);
        IFluidHandlerItem simHandler = handlerProvider.apply(simCopy);
        if (simHandler == null) return null;

        FluidStack simDrained = simHandler.drain(
                CreateFluidVerifierSupport.GENERIC_EMPTYING_MAX_AMOUNT, FluidAction.SIMULATE);
        if (simDrained == null || simDrained.isEmpty()
                || simDrained.getAmount() > CreateFluidVerifierSupport.GENERIC_EMPTYING_MAX_AMOUNT) {
            return null;
        }

        ItemStack execCopy = single.copyWithCount(1);
        IFluidHandlerItem execHandler = handlerProvider.apply(execCopy);
        if (execHandler == null) return null;
        FluidStack execDrained = execHandler.drain(
                CreateFluidVerifierSupport.GENERIC_EMPTYING_MAX_AMOUNT, FluidAction.EXECUTE);
        if (execDrained == null || execDrained.isEmpty()
                || !execDrained.isFluidEqual(simDrained)
                || execDrained.getAmount() != simDrained.getAmount()
                || execDrained.getAmount() > CreateFluidVerifierSupport.GENERIC_EMPTYING_MAX_AMOUNT) {
            return null;
        }
        ItemStack returnedContainer = execHandler.getContainer().copy();
        if (!returnedContainer.isEmpty() && ItemStack.isSameItemSameTags(single, returnedContainer)) {
            return null;
        }

        if (level != null && handlerProvider == CreateFluidVerifierSupport.DEFAULT_HANDLER_PROVIDER) {
            try {
                if (!GenericItemEmptying.canItemBeEmptied(level, single.copy())) return null;
                Pair<FluidStack, ItemStack> nativeSim = GenericItemEmptying.emptyItem(level, single.copy(), true);
                FluidStack nativeFluid = nativeSim == null ? FluidStack.EMPTY : nativeSim.getFirst();
                if (nativeFluid.isEmpty()
                        || !nativeFluid.isFluidEqual(execDrained)
                        || nativeFluid.getAmount() != execDrained.getAmount()) {
                    return null;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // 无头单测未初始化 Create AllRecipeTypes 注册表时容错跳过。
            }
        }

        return new EmptyingCheckResult(single, execDrained, returnedContainer, false, null);
    }

    @Nullable
    static EmptyingCheckResult verifyEmptyingRecipe(
            @Nullable Level level,
            @Nullable EmptyingRecipe candidate,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        if (candidate == null || CreateExclusionRules.isExcludedRecipe(candidate)) return null;
        if (candidate.getIngredients().isEmpty()) return null;

        FluidStack claimedFluid;
        try {
            claimedFluid = candidate.getResultingFluid().copy();
        } catch (RuntimeException ignored) {
            return null;
        }
        if (claimedFluid.isEmpty() || claimedFluid.getAmount() > CreateFluidVerifierSupport.DRAIN_TANK_CAPACITY) {
            return null;
        }

        if (level != null && candidate.getId() != null) {
            Recipe<?> registered = level.getRecipeManager().byKey(candidate.getId()).orElse(null);
            if (registered instanceof EmptyingRecipe serverStatic
                    && !CreateExclusionRules.isExcludedRecipe(serverStatic)) {
                return verifyRegisteredStaticEmptying(serverStatic);
            }
        }

        ItemStack[] inputChoices = candidate.getIngredients().get(0).getItems();
        if (inputChoices == null || inputChoices.length == 0) return null;
        ItemStack claimedReturn = staticEmptyingReturnedItem(candidate);

        for (ItemStack choice : inputChoices) {
            if (choice == null || choice.isEmpty()) continue;
            EmptyingCheckResult verified = verifyEmptying(level, choice, handlerProvider);
            if (verified == null) continue;
            if (!verified.drainedFluid().isFluidEqual(claimedFluid)
                    || verified.drainedFluid().getAmount() != claimedFluid.getAmount()) {
                continue;
            }
            if (!claimedReturn.isEmpty() && !ItemStack.isSameItemSameTags(claimedReturn, verified.returnedContainer())) {
                continue;
            }
            if (claimedReturn.isEmpty() && !verified.returnedContainer().isEmpty()) {
                continue;
            }
            return verified;
        }
        return null;
    }

    static EmptyingRecipe buildVerifiedEmptyingRecipe(
            ResourceLocation id, ItemStack inputItem, FluidStack drainedFluid, ItemStack returnedContainer) {
        Objects.requireNonNull(id, "id");
        Ingredient inputIng = CreateFluidVerifierSupport.exactIngredient(inputItem);
        ProcessingRecipeBuilder<EmptyingRecipe> builder = new ProcessingRecipeBuilder<>(EmptyingRecipe::new, id)
                .withItemIngredients(inputIng)
                .withFluidOutputs(drainedFluid);
        if (!returnedContainer.isEmpty()) {
            builder.withSingleItemOutput(returnedContainer);
        }
        return builder.build();
    }

    @Nullable
    private static EmptyingCheckResult verifyRegisteredStaticEmptying(EmptyingRecipe staticRecipe) {
        if (staticRecipe.getIngredients().isEmpty()) return null;
        FluidStack outFluid;
        try {
            outFluid = staticRecipe.getResultingFluid().copy();
        } catch (RuntimeException ignored) {
            return null;
        }
        if (outFluid.isEmpty() || outFluid.getAmount() > CreateFluidVerifierSupport.DRAIN_TANK_CAPACITY) return null;
        ItemStack[] items = staticRecipe.getIngredients().get(0).getItems();
        ItemStack sampleInput = items != null && items.length > 0 ? items[0].copyWithCount(1) : ItemStack.EMPTY;
        return new EmptyingCheckResult(
                sampleInput, outFluid, staticEmptyingReturnedItem(staticRecipe), true, staticRecipe);
    }

    @Nullable
    private static EmptyingRecipe findStaticEmptyingRecipe(@Nullable Level level, ItemStack input) {
        if (level == null || level.getRecipeManager() == null) return null;
        try {
            RecipeWrapper wrapper = new RecipeWrapper(new ItemStackHandler(1));
            wrapper.setItem(0, input.copyWithCount(1));
            List<EmptyingRecipe> matches = level.getRecipeManager()
                    .getRecipesFor(AllRecipeTypes.EMPTYING.getType(), wrapper, level);
            for (EmptyingRecipe recipe : matches) {
                if (!CreateExclusionRules.isExcludedRecipe(recipe)) {
                    return recipe;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 无头单测未初始化 Create AllRecipeTypes 注册表时容错跳过。
        }
        return null;
    }

    private static ItemStack staticEmptyingReturnedItem(EmptyingRecipe recipe) {
        List<ItemStack> guaranteed = CreateProcessingOutputSemantics.guaranteedSecondaryOutputs(
                CreateProcessingOutputSemantics.declareProcessingOutputs(recipe, true));
        if (!guaranteed.isEmpty()) {
            return guaranteed.get(0).copy();
        }
        if (recipe.getRollableResults() != null && !recipe.getRollableResults().isEmpty()) {
            ItemStack candidate = recipe.getRollableResults().get(0).getStack();
            return candidate == null ? ItemStack.EMPTY : candidate.copy();
        }
        return ItemStack.EMPTY;
    }

    private static FluidStack potionFluidForEmptying(ItemStack potionBottle) {
        if (CreateFluidIngredients.isPlainWaterBottle(potionBottle)) {
            return new FluidStack(Fluids.WATER, CreateFluidVerifierSupport.BOTTLE_AMOUNT);
        }
        try {
            FluidStack nativeFluid = CreateFluidIngredients.fluidFromPotionBottle(potionBottle);
            if (!nativeFluid.isEmpty()) return nativeFluid;
        } catch (RuntimeException | LinkageError ignored) {
            // 无头单测未注册 AllFluids.POTION 时走下方注册表兜底。
        }
        Fluid potionFluid = CreateFluidVerifierSupport.lookupFluid(CreateModIds.FLUID_POTION);
        if (potionFluid == null || potionFluid == Fluids.EMPTY) {
            return FluidStack.EMPTY;
        }
        FluidStack out = new FluidStack(potionFluid, CreateFluidVerifierSupport.BOTTLE_AMOUNT);
        var tag = CreateFluidIngredients.potionFluidNbt(potionBottle);
        if (tag != null && !tag.isEmpty()) out.setTag(tag);
        return out;
    }
}
