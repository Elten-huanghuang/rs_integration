package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.mods.create.fluid.CreateFluidVerifierSupport.FillingCheckResult;
import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.content.fluids.spout.FillingBySpout;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.fluids.transfer.GenericItemFilling;
import com.simibubi.create.content.processing.recipe.ProcessingRecipeBuilder;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
import net.minecraftforge.fluids.capability.IFluidHandlerItem;
import net.minecraftforge.fluids.capability.wrappers.FluidBucketWrapper;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.RecipeWrapper;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Create 6.0.8 注液器（{@code SpoutBlockEntity}）服务端权威配方校验器。
 *
 * <p>单向依赖 {@link CreateFluidVerifierSupport}，不反向引用门面类 {@code CreateFluidRecipeVerifier}。</p>
 */
final class CreateSpoutFillingVerifier {
    private CreateSpoutFillingVerifier() {}

    @Nullable
    static FillingCheckResult verifyFilling(
            @Nullable Level level,
            ItemStack input,
            FluidStack offeredFluid,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        if (input == null || input.isEmpty() || offeredFluid == null || offeredFluid.isEmpty()) {
            return null;
        }
        ItemStack single = input.copyWithCount(1);
        FluidStack available = offeredFluid.copy();
        if (available.getAmount() <= 0) return null;

        // 1. 静态 FillingRecipe 优先级高于通用容器注液（与 FillingBySpout 一致）。
        FillingRecipe staticMatch = findStaticFillingRecipe(level, single, available);
        if (staticMatch != null) {
            FluidIngredient reqIng = staticMatch.getRequiredFluid();
            int requiredAmount = reqIng == null ? 0 : reqIng.getRequiredAmount();
            if (requiredAmount <= 0 || requiredAmount > CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY
                    || available.getAmount() < requiredAmount) {
                return null;
            }
            FluidStack exactFluid = available.copy();
            exactFluid.setAmount(requiredAmount);
            ItemStack declaredPrimary = CreateProcessingOutputSemantics.primaryResultStack(
                    CreateProcessingOutputSemantics.declareProcessingOutputs(staticMatch, false));
            return new FillingCheckResult(single, exactFluid, declaredPrimary, true, staticMatch);
        }

        // 2. GenericItemFilling 明确禁止将 MILK_BUCKET 当作可注液容器。
        if (single.is(Items.MILK_BUCKET)) {
            return null;
        }

        // 3. 玻璃瓶内置转换（250 mB 水 / create:potion / create:tea）。
        if (single.is(Items.GLASS_BOTTLE)) {
            return verifyGlassBottleFilling(single, available);
        }

        // 4. 空桶内置转换（1000 mB 牛奶 / 流体桶）。
        if (single.is(Items.BUCKET)) {
            FillingCheckResult bucketFill = verifyEmptyBucketFilling(single, available, handlerProvider);
            if (bucketFill != null) return bucketFill;
        }

        // 5. 通用 IFluidHandlerItem 容器注液（单次上限 1000 mB）。
        return verifyGenericHandlerFilling(level, single, available, handlerProvider);
    }

    @Nullable
    static FillingCheckResult verifyFillingRecipe(
            @Nullable Level level,
            @Nullable FillingRecipe candidate,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        if (candidate == null || CreateExclusionRules.isExcludedRecipe(candidate)) return null;
        if (candidate.getIngredients().isEmpty()) return null;
        FluidIngredient requiredFluidIng;
        try {
            requiredFluidIng = candidate.getRequiredFluid();
        } catch (RuntimeException ignored) {
            return null;
        }
        if (requiredFluidIng == null || requiredFluidIng == FluidIngredient.EMPTY) return null;
        int declaredAmount = requiredFluidIng.getRequiredAmount();
        if (declaredAmount <= 0 || declaredAmount > CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY) return null;

        // 若该配方已在服务端 RecipeManager 注册，直接以服务端静态配方为准。
        if (level != null && candidate.getId() != null) {
            Recipe<?> registered = level.getRecipeManager().byKey(candidate.getId()).orElse(null);
            if (registered instanceof FillingRecipe serverStatic
                    && !CreateExclusionRules.isExcludedRecipe(serverStatic)) {
                return verifyRegisteredStaticFilling(serverStatic);
            }
        }

        // 动态/客户端来源配方：必须在服务端经 FillingBySpout / GenericItemFilling 重新校验。
        ItemStack[] itemChoices = candidate.getIngredients().get(0).getItems();
        List<FluidStack> fluidChoices;
        try {
            fluidChoices = requiredFluidIng.getMatchingFluidStacks();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        if (itemChoices == null || itemChoices.length == 0 || fluidChoices == null || fluidChoices.isEmpty()) {
            return null;
        }

        ItemStack candidateOutput = CreateProcessingOutputSemantics.primaryResultStack(
                CreateProcessingOutputSemantics.declareProcessingOutputs(candidate, false));

        for (ItemStack inputChoice : itemChoices) {
            if (inputChoice == null || inputChoice.isEmpty()) continue;
            for (FluidStack fluidChoice : fluidChoices) {
                if (fluidChoice == null || fluidChoice.isEmpty()) continue;
                FluidStack probe = fluidChoice.copy();
                probe.setAmount(Math.min(
                        CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY,
                        Math.max(declaredAmount, probe.getAmount())));
                FillingCheckResult verified = verifyFilling(level, inputChoice, probe, handlerProvider);
                if (verified == null) continue;
                if (!candidateOutput.isEmpty() && !verified.expectedOutput().isEmpty()
                        && !ItemStack.isSameItemSameTags(candidateOutput, verified.expectedOutput())) {
                    continue;
                }
                return verified;
            }
        }
        return null;
    }

    static FillingRecipe buildVerifiedFillingRecipe(
            ResourceLocation id, ItemStack inputItem, FluidStack requiredFluid, ItemStack expectedOutput) {
        Objects.requireNonNull(id, "id");
        Ingredient inputIng = CreateFluidVerifierSupport.exactIngredient(inputItem);
        FluidIngredient fluidIng = FluidIngredient.fromFluidStack(requiredFluid);
        return new ProcessingRecipeBuilder<>(FillingRecipe::new, id)
                .withItemIngredients(inputIng)
                .withFluidIngredients(fluidIng)
                .withSingleItemOutput(expectedOutput)
                .build();
    }

    @Nullable
    private static FillingCheckResult verifyRegisteredStaticFilling(FillingRecipe staticRecipe) {
        if (staticRecipe.getIngredients().isEmpty()) return null;
        FluidIngredient reqIng;
        try {
            reqIng = staticRecipe.getRequiredFluid();
        } catch (RuntimeException ignored) {
            return null;
        }
        if (reqIng == null || reqIng == FluidIngredient.EMPTY) return null;
        int amount = reqIng.getRequiredAmount();
        if (amount <= 0 || amount > CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY) return null;

        ItemStack[] items = staticRecipe.getIngredients().get(0).getItems();
        List<FluidStack> fluids;
        try {
            fluids = reqIng.getMatchingFluidStacks();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        ItemStack sampleInput = items != null && items.length > 0 ? items[0].copyWithCount(1) : ItemStack.EMPTY;
        FluidStack sampleFluid = fluids != null && !fluids.isEmpty() ? fluids.get(0).copy() : FluidStack.EMPTY;
        if (sampleFluid.isEmpty()) return null;
        sampleFluid.setAmount(amount);

        ItemStack primaryOutput = CreateProcessingOutputSemantics.primaryResultStack(
                CreateProcessingOutputSemantics.declareProcessingOutputs(staticRecipe, false));
        return new FillingCheckResult(sampleInput, sampleFluid, primaryOutput, true, staticRecipe);
    }

    @Nullable
    private static FillingCheckResult verifyGlassBottleFilling(ItemStack bottle, FluidStack available) {
        if (available.getAmount() < CreateFluidVerifierSupport.BOTTLE_AMOUNT) return null;
        FluidStack exact = available.copy();
        exact.setAmount(CreateFluidVerifierSupport.BOTTLE_AMOUNT);
        Fluid fluid = exact.getFluid();

        if (fluid == Fluids.WATER || fluid.isSame(Fluids.WATER)) {
            if (exact.hasTag() && !exact.getTag().isEmpty()) return null;
            ItemStack out = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
            return new FillingCheckResult(bottle, exact, out, false, null);
        }

        if (CreateFluidVerifierSupport.isCreatePotionFluid(fluid)) {
            ItemStack out = exact.hasTag() && !exact.getTag().isEmpty()
                    ? CreateFluidIngredients.bottleFromPotionFluidNbt(exact.getTag())
                    : CreateFluidIngredients.fillBottleFromFluid(bottle, exact);
            if (out.isEmpty()) return null;
            return new FillingCheckResult(bottle, exact, out, false, null);
        }

        if (CreateFluidVerifierSupport.isCreateTeaFluid(fluid)) {
            ItemStack tea = CreateFluidVerifierSupport.resolveBuildersTeaStack();
            if (tea.isEmpty()) return null;
            return new FillingCheckResult(bottle, exact, tea, false, null);
        }

        return null;
    }

    @Nullable
    private static FillingCheckResult verifyEmptyBucketFilling(
            ItemStack bucket,
            FluidStack available,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        if (available.getAmount() < CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY) return null;
        FluidStack exact = available.copy();
        exact.setAmount(CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY);

        if (CreateFluidVerifierSupport.isMilkFluid(exact.getFluid())) {
            return new FillingCheckResult(bucket, exact, new ItemStack(Items.MILK_BUCKET), false, null);
        }

        IFluidHandlerItem simHandler = handlerProvider.apply(bucket.copyWithCount(1));
        if (simHandler != null && GenericItemFilling.isFluidHandlerValid(bucket, simHandler)) {
            int filled = simHandler.fill(exact.copy(), FluidAction.SIMULATE);
            if (filled > 0 && filled <= CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY) {
                ItemStack execCopy = bucket.copyWithCount(1);
                IFluidHandlerItem execHandler = handlerProvider.apply(execCopy);
                if (execHandler != null) {
                    FluidStack toFill = exact.copy();
                    toFill.setAmount(filled);
                    int actual = execHandler.fill(toFill.copy(), FluidAction.EXECUTE);
                    ItemStack result = execHandler.getContainer().copy();
                    if (actual == filled && !result.isEmpty() && !ItemStack.isSameItemSameTags(bucket, result)) {
                        return new FillingCheckResult(bucket, toFill, result, false, null);
                    }
                }
            }
        }

        if (!exact.hasTag() || exact.getTag().isEmpty()) {
            Item bucketItem = exact.getFluid().getBucket();
            if (bucketItem != null && bucketItem != Items.AIR && bucketItem != Items.BUCKET) {
                return new FillingCheckResult(bucket, exact, new ItemStack(bucketItem), false, null);
            }
        }
        return null;
    }

    @Nullable
    private static FillingCheckResult verifyGenericHandlerFilling(
            @Nullable Level level,
            ItemStack single,
            FluidStack available,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        ItemStack probeCopy = single.copyWithCount(1);
        IFluidHandlerItem handler = handlerProvider.apply(probeCopy);
        if (handler == null || !GenericItemFilling.isFluidHandlerValid(probeCopy, handler)) {
            return null;
        }
        boolean hasSpace = false;
        for (int i = 0; i < handler.getTanks(); i++) {
            if (handler.getFluidInTank(i).getAmount() < handler.getTankCapacity(i)) {
                hasSpace = true;
                break;
            }
        }
        if (!hasSpace) return null;

        int maxOffer = Math.min(available.getAmount(), CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY);
        FluidStack probeFluid = available.copy();
        probeFluid.setAmount(maxOffer);

        int requiredAmount;
        if (handler instanceof FluidBucketWrapper bucketWrapper) {
            Item bucketItem = probeFluid.getFluid().getBucket();
            if (bucketItem == null || bucketItem == Items.AIR || !bucketWrapper.getFluid().isEmpty()) {
                return null;
            }
            requiredAmount = CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY;
        } else {
            requiredAmount = handler.fill(probeFluid.copy(), FluidAction.SIMULATE);
        }
        if (requiredAmount <= 0
                || requiredAmount > CreateFluidVerifierSupport.SPOUT_TANK_CAPACITY
                || requiredAmount > available.getAmount()) {
            return null;
        }

        ItemStack execCopy = single.copyWithCount(1);
        IFluidHandlerItem execHandler = handlerProvider.apply(execCopy);
        if (execHandler == null || !GenericItemFilling.isFluidHandlerValid(execCopy, execHandler)) {
            return null;
        }
        FluidStack exactFluid = available.copy();
        exactFluid.setAmount(requiredAmount);
        int filled = execHandler.fill(exactFluid.copy(), FluidAction.EXECUTE);
        if (filled != requiredAmount) return null;

        ItemStack output = execHandler.getContainer().copy();
        if (output.isEmpty() || ItemStack.isSameItemSameTags(single, output)) {
            return null;
        }

        if (level != null && handlerProvider == CreateFluidVerifierSupport.DEFAULT_HANDLER_PROVIDER) {
            try {
                if (!FillingBySpout.canItemBeFilled(level, single.copy())) return null;
                int nativeRequired = FillingBySpout.getRequiredAmountForItem(level, single.copy(), probeFluid.copy());
                if (nativeRequired != requiredAmount) return null;
            } catch (RuntimeException | LinkageError ignored) {
                // 无头单测未初始化 Create AllRecipeTypes 注册表时容错跳过。
            }
        }

        return new FillingCheckResult(single, exactFluid, output, false, null);
    }

    @Nullable
    private static FillingRecipe findStaticFillingRecipe(
            @Nullable Level level, ItemStack input, FluidStack offeredFluid) {
        if (level == null || level.getRecipeManager() == null) return null;
        try {
            RecipeWrapper wrapper = new RecipeWrapper(new ItemStackHandler(1));
            wrapper.setItem(0, input.copyWithCount(1));
            List<FillingRecipe> matches = level.getRecipeManager()
                    .getRecipesFor(AllRecipeTypes.FILLING.getType(), wrapper, level);
            for (FillingRecipe recipe : matches) {
                if (CreateExclusionRules.isExcludedRecipe(recipe)) continue;
                if (CreateFluidIngredients.matchesTypeOnly(recipe.getRequiredFluid(), offeredFluid)) {
                    return recipe;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 无头单测未初始化 Create AllRecipeTypes 注册表时容错跳过。
        }
        return null;
    }
}
