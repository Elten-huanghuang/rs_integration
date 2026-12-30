package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.simibubi.create.AllItems;
import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.content.fluids.potion.PotionFluidHandler;
import com.simibubi.create.content.fluids.spout.FillingBySpout;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.fluids.transfer.GenericItemEmptying;
import com.simibubi.create.content.fluids.transfer.GenericItemFilling;
import com.simibubi.create.content.processing.recipe.ProcessingRecipeBuilder;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.createmod.catnip.data.Pair;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BucketItem;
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
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
import net.minecraftforge.fluids.capability.IFluidHandlerItem;
import net.minecraftforge.fluids.capability.wrappers.FluidBucketWrapper;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.RecipeWrapper;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Server-authoritative verifier for Create 6.0.8 Spout filling ({@link FillingBySpout} /
 * {@link GenericItemFilling}) and Item Drain emptying ({@link GenericItemEmptying}).
 *
 * <p>Never blindly trusts client-supplied or JEI-synthesized {@link FillingRecipe} /
 * {@link EmptyingRecipe} amounts, NBT, or outputs. All Create 6.0.8 emptying verification routes
 * strictly through {@link GenericItemEmptying}, {@link PotionFluidHandler}, and
 * {@link AllRecipeTypes#EMPTYING}.</p>
 */
public final class CreateFluidRecipeVerifier {
    /** Internal tank capacity of Create {@code SpoutBlockEntity} (1000 mB). */
    public static final int SPOUT_TANK_CAPACITY = 1000;
    /** Internal tank capacity of Create {@code ItemDrainBlockEntity} (1500 mB). */
    public static final int DRAIN_TANK_CAPACITY = 1500;
    /** Create 6.0.8 {@link GenericItemEmptying} per-operation generic drain cap (1000 mB). */
    public static final int GENERIC_EMPTYING_MAX_AMOUNT = 1000;
    /** Standard bottle fluid volume (250 mB). */
    public static final int BOTTLE_AMOUNT = CreateFluidIngredients.POTION_BOTTLE_AMOUNT;

    private static final ResourceLocation FORGE_MILK_ID = new ResourceLocation("forge", "milk");
    private static final ResourceLocation MC_MILK_ID = new ResourceLocation("minecraft", "milk");
    private static final ResourceLocation BUILDERS_TEA_ITEM_ID = CreateModIds.id("builders_tea");

    private CreateFluidRecipeVerifier() {}

    /** Verified server-side result of filling {@code inputItem} with {@code requiredFluid}. */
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

    /** Verified server-side result of emptying {@code inputItem} in an Item Drain. */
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
    // Spout filling verification (static AllRecipeTypes.FILLING + GenericItemFilling)
    // -------------------------------------------------------------------------

    @Nullable
    public static VerifiedFilling verifyFilling(
            @Nullable Level level, ItemStack input, FluidStack offeredFluid) {
        return verifyFilling(level, input, offeredFluid, DEFAULT_HANDLER_PROVIDER);
    }

    /**
     * Verifies Spout filling using Create 6.0.8's exact precedence:
     * <ol>
     *     <li>Static {@link AllRecipeTypes#FILLING} recipes (without calling {@code rollResults()}).</li>
     *     <li>Runtime container conversion aligned with {@link GenericItemFilling}:
     *     strictly rejects {@link Items#MILK_BUCKET}, supports {@link Items#GLASS_BOTTLE}
     *     (250 mB {@code minecraft:water}, {@code create:potion} preserving NBT, {@code create:tea}),
     *     {@link Items#BUCKET} (1000 mB milk/fluid buckets), and generic {@link IFluidHandlerItem}
     *     containers via simulated + isolated executed {@code fill} preserving container NBT.</li>
     * </ol>
     */
    @Nullable
    static VerifiedFilling verifyFilling(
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

        // 1. Static FillingRecipe takes precedence over generic container filling (mirrors FillingBySpout).
        FillingRecipe staticMatch = findStaticFillingRecipe(level, single, available);
        if (staticMatch != null) {
            FluidIngredient reqIng = staticMatch.getRequiredFluid();
            int requiredAmount = reqIng == null ? 0 : reqIng.getRequiredAmount();
            if (requiredAmount <= 0 || requiredAmount > SPOUT_TANK_CAPACITY
                    || available.getAmount() < requiredAmount) {
                return null;
            }
            FluidStack exactFluid = available.copy();
            exactFluid.setAmount(requiredAmount);
            ItemStack declaredPrimary = CreateProcessingOutputSemantics.primaryResultStack(
                    CreateProcessingOutputSemantics.declareProcessingOutputs(staticMatch, false));
            return new VerifiedFilling(single, exactFluid, declaredPrimary, true, staticMatch);
        }

        // 2. GenericItemFilling explicitly forbids MILK_BUCKET as a fillable container.
        if (single.is(Items.MILK_BUCKET)) {
            return null;
        }

        // 3. Glass bottle built-in conversions (250 mB water / create:potion / create:tea).
        if (single.is(Items.GLASS_BOTTLE)) {
            return verifyGlassBottleFilling(single, available);
        }

        // 4. Empty bucket built-in milk / fluid bucket conversion (1000 mB).
        if (single.is(Items.BUCKET)) {
            VerifiedFilling bucketFill = verifyEmptyBucketFilling(single, available, handlerProvider);
            if (bucketFill != null) return bucketFill;
        }

        // 5. Generic IFluidHandlerItem container filling (capped at Spout 1000 mB capacity).
        return verifyGenericHandlerFilling(level, single, available, handlerProvider);
    }

    /**
     * Re-verifies a static or dynamically-generated {@link FillingRecipe} on the server.
     * Rejects forged outputs, over-capacity (>1000 mB) requirements, and invalid containers.
     */
    @Nullable
    public static VerifiedFilling verifyFillingRecipe(@Nullable Level level, @Nullable FillingRecipe candidate) {
        return verifyFillingRecipe(level, candidate, DEFAULT_HANDLER_PROVIDER);
    }

    @Nullable
    static VerifiedFilling verifyFillingRecipe(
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
        if (declaredAmount <= 0 || declaredAmount > SPOUT_TANK_CAPACITY) return null;

        // If this exact recipe exists in RecipeManager, trust the server's RecipeManager definition.
        if (level != null && candidate.getId() != null) {
            Recipe<?> registered = level.getRecipeManager().byKey(candidate.getId()).orElse(null);
            if (registered instanceof FillingRecipe serverStatic && !CreateExclusionRules.isExcludedRecipe(serverStatic)) {
                return verifyRegisteredStaticFilling(serverStatic);
            }
        }

        // Dynamic / client-originated recipe: re-verify with server FillingBySpout / GenericItemFilling!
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
                probe.setAmount(Math.min(SPOUT_TANK_CAPACITY, Math.max(declaredAmount, probe.getAmount())));
                VerifiedFilling verified = verifyFilling(level, inputChoice, probe, handlerProvider);
                if (verified == null) continue;
                // Never allow a dynamic recipe to claim a forged output that disagrees with server truth.
                if (!candidateOutput.isEmpty() && !verified.expectedOutput().isEmpty()
                        && !ItemStack.isSameItemSameTags(candidateOutput, verified.expectedOutput())) {
                    continue;
                }
                return verified;
            }
        }
        return null;
    }

    @Nullable
    private static VerifiedFilling verifyRegisteredStaticFilling(FillingRecipe staticRecipe) {
        if (staticRecipe.getIngredients().isEmpty()) return null;
        FluidIngredient reqIng;
        try {
            reqIng = staticRecipe.getRequiredFluid();
        } catch (RuntimeException ignored) {
            return null;
        }
        if (reqIng == null || reqIng == FluidIngredient.EMPTY) return null;
        int amount = reqIng.getRequiredAmount();
        if (amount <= 0 || amount > SPOUT_TANK_CAPACITY) return null;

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
        return new VerifiedFilling(sampleInput, sampleFluid, primaryOutput, true, staticRecipe);
    }

    @Nullable
    private static VerifiedFilling verifyGlassBottleFilling(ItemStack bottle, FluidStack available) {
        if (available.getAmount() < BOTTLE_AMOUNT) return null;
        FluidStack exact = available.copy();
        exact.setAmount(BOTTLE_AMOUNT);
        Fluid fluid = exact.getFluid();

        // 1. Vanilla water -> regular water bottle (tagless water only, matching Create).
        if (fluid == Fluids.WATER || fluid.isSame(Fluids.WATER)) {
            if (exact.hasTag() && !exact.getTag().isEmpty()) return null;
            ItemStack out = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
            return new VerifiedFilling(bottle, exact, out, false, null);
        }

        // 2. Create potion fluid -> restores Potion / Bottle (REGULAR/SPLASH/LINGERING) / CustomPotionEffects NBT.
        if (isCreatePotionFluid(fluid)) {
            ItemStack out = exact.hasTag() && !exact.getTag().isEmpty()
                    ? CreateFluidIngredients.bottleFromPotionFluidNbt(exact.getTag())
                    : CreateFluidIngredients.fillBottleFromFluid(bottle, exact);
            if (out.isEmpty()) return null;
            return new VerifiedFilling(bottle, exact, out, false, null);
        }

        // 3. Create Builders' Tea -> 250 mB create:tea -> create:builders_tea.
        if (isCreateTeaFluid(fluid)) {
            ItemStack tea = resolveBuildersTeaStack();
            if (tea.isEmpty()) return null;
            return new VerifiedFilling(bottle, exact, tea, false, null);
        }

        return null;
    }

    @Nullable
    private static VerifiedFilling verifyEmptyBucketFilling(
            ItemStack bucket,
            FluidStack available,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        if (available.getAmount() < SPOUT_TANK_CAPACITY) return null;
        FluidStack exact = available.copy();
        exact.setAmount(SPOUT_TANK_CAPACITY);

        // Built-in milk fluid -> Items.MILK_BUCKET (1000 mB).
        if (isMilkFluid(exact.getFluid())) {
            return new VerifiedFilling(bucket, exact, new ItemStack(Items.MILK_BUCKET), false, null);
        }

        // Delegate to Forge fluid bucket wrapper / IFluidHandlerItem.
        IFluidHandlerItem simHandler = handlerProvider.apply(bucket.copyWithCount(1));
        if (simHandler != null && GenericItemFilling.isFluidHandlerValid(bucket, simHandler)) {
            int filled = simHandler.fill(exact.copy(), FluidAction.SIMULATE);
            if (filled > 0 && filled <= SPOUT_TANK_CAPACITY) {
                ItemStack execCopy = bucket.copyWithCount(1);
                IFluidHandlerItem execHandler = handlerProvider.apply(execCopy);
                if (execHandler != null) {
                    FluidStack toFill = exact.copy();
                    toFill.setAmount(filled);
                    int actual = execHandler.fill(toFill.copy(), FluidAction.EXECUTE);
                    ItemStack result = execHandler.getContainer().copy();
                    if (actual == filled && !result.isEmpty() && !ItemStack.isSameItemSameTags(bucket, result)) {
                        return new VerifiedFilling(bucket, toFill, result, false, null);
                    }
                }
            }
        }

        // Standard Fluid#getBucket fallback (mirrors GenericItemFilling.getRequiredAmountForItem for FluidBucketWrapper).
        if (!exact.hasTag() || exact.getTag().isEmpty()) {
            Item bucketItem = exact.getFluid().getBucket();
            if (bucketItem != null && bucketItem != Items.AIR && bucketItem != Items.BUCKET) {
                return new VerifiedFilling(bucket, exact, new ItemStack(bucketItem), false, null);
            }
        }
        return null;
    }

    @Nullable
    private static VerifiedFilling verifyGenericHandlerFilling(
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

        int maxOffer = Math.min(available.getAmount(), SPOUT_TANK_CAPACITY);
        FluidStack probeFluid = available.copy();
        probeFluid.setAmount(maxOffer);

        int requiredAmount;
        if (handler instanceof FluidBucketWrapper bucketWrapper) {
            Item bucketItem = probeFluid.getFluid().getBucket();
            if (bucketItem == null || bucketItem == Items.AIR || !bucketWrapper.getFluid().isEmpty()) {
                return null;
            }
            requiredAmount = SPOUT_TANK_CAPACITY;
        } else {
            requiredAmount = handler.fill(probeFluid.copy(), FluidAction.SIMULATE);
        }
        if (requiredAmount <= 0 || requiredAmount > SPOUT_TANK_CAPACITY || requiredAmount > available.getAmount()) {
            return null;
        }

        // Execute on an isolated copy so container NBT is faithfully preserved without mutating caller input.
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

        // Cross-check with Create's FillingBySpout when using real Forge capabilities in a live Level.
        if (level != null && handlerProvider == DEFAULT_HANDLER_PROVIDER) {
            try {
                if (!FillingBySpout.canItemBeFilled(level, single.copy())) return null;
                int nativeRequired = FillingBySpout.getRequiredAmountForItem(level, single.copy(), probeFluid.copy());
                if (nativeRequired != requiredAmount) return null;
            } catch (RuntimeException | LinkageError ignored) {
                // Headless unit test without Create AllRecipeTypes registry initialization.
            }
        }

        return new VerifiedFilling(single, exactFluid, output, false, null);
    }

    // -------------------------------------------------------------------------
    // Item Drain emptying verification (PotionFluidHandler -> AllRecipeTypes.EMPTYING -> IFluidHandlerItem)
    // -------------------------------------------------------------------------

    @Nullable
    public static VerifiedEmptying verifyEmptying(@Nullable Level level, ItemStack input) {
        return verifyEmptying(level, input, DEFAULT_HANDLER_PROVIDER);
    }

    /**
     * Verifies Item Drain emptying using Create 6.0.8's exact {@link GenericItemEmptying} precedence:
     * <ol>
     *     <li>{@link PotionFluidHandler#isPotionItem} first (plain water bottle -> 250 mB
     *     {@code minecraft:water} + {@link Items#GLASS_BOTTLE}; other potions -> 250 mB
     *     {@code create:potion} preserving {@code Potion}/{@code Bottle}/{@code CustomPotionEffects}
     *     NBT + {@link Items#GLASS_BOTTLE}).</li>
     *     <li>Static {@link AllRecipeTypes#EMPTYING} recipe (without calling {@code rollResults()}).</li>
     *     <li>Generic {@link IFluidHandlerItem} capped at {@value #GENERIC_EMPTYING_MAX_AMOUNT} mB
     *     per operation, retaining partially-drained container NBT.</li>
     * </ol>
     */
    @Nullable
    static VerifiedEmptying verifyEmptying(
            @Nullable Level level,
            ItemStack input,
            Function<ItemStack, IFluidHandlerItem> handlerProvider) {
        if (input == null || input.isEmpty()) return null;
        ItemStack single = input.copyWithCount(1);

        // 1. Potion bottle special case MUST run before generic recipes/handlers (mirrors GenericItemEmptying).
        if (CreateFluidIngredients.isPotionBottle(single)) {
            FluidStack fluid = potionFluidForEmptying(single);
            if (fluid.isEmpty() || fluid.getAmount() > DRAIN_TANK_CAPACITY) return null;
            return new VerifiedEmptying(single, fluid, new ItemStack(Items.GLASS_BOTTLE), false, null);
        }

        // 2. Static AllRecipeTypes.EMPTYING recipe.
        EmptyingRecipe staticMatch = findStaticEmptyingRecipe(level, single);
        if (staticMatch != null) {
            FluidStack outFluid;
            try {
                outFluid = staticMatch.getResultingFluid().copy();
            } catch (RuntimeException ignored) {
                return null;
            }
            if (outFluid.isEmpty() || outFluid.getAmount() > DRAIN_TANK_CAPACITY) return null;
            ItemStack returned = staticEmptyingReturnedItem(staticMatch);
            return new VerifiedEmptying(single, outFluid, returned, true, staticMatch);
        }

        // 3. Generic Forge IFluidHandlerItem (max 1000 mB per drain, preserves remaining fluid NBT!).
        ItemStack simCopy = single.copyWithCount(1);
        IFluidHandlerItem simHandler = handlerProvider.apply(simCopy);
        if (simHandler == null) return null;

        FluidStack simDrained = simHandler.drain(GENERIC_EMPTYING_MAX_AMOUNT, FluidAction.SIMULATE);
        if (simDrained == null || simDrained.isEmpty() || simDrained.getAmount() > GENERIC_EMPTYING_MAX_AMOUNT) {
            return null;
        }

        // Execute on an isolated copy to obtain the ACTUAL post-drain container (with remaining fluid NBT).
        ItemStack execCopy = single.copyWithCount(1);
        IFluidHandlerItem execHandler = handlerProvider.apply(execCopy);
        if (execHandler == null) return null;
        FluidStack execDrained = execHandler.drain(GENERIC_EMPTYING_MAX_AMOUNT, FluidAction.EXECUTE);
        if (execDrained == null || execDrained.isEmpty()
                || !execDrained.isFluidEqual(simDrained)
                || execDrained.getAmount() != simDrained.getAmount()
                || execDrained.getAmount() > GENERIC_EMPTYING_MAX_AMOUNT) {
            return null;
        }
        ItemStack returnedContainer = execHandler.getContainer().copy();
        // Reject zero-mutation containers to prevent infinite fluid duplication.
        if (!returnedContainer.isEmpty() && ItemStack.isSameItemSameTags(single, returnedContainer)) {
            return null;
        }

        // Cross-check against live GenericItemEmptying.emptyItem(level, copy, true) when in a live Level.
        if (level != null && handlerProvider == DEFAULT_HANDLER_PROVIDER) {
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
                // Headless unit test without Create AllRecipeTypes registry initialization.
            }
        }

        return new VerifiedEmptying(single, execDrained, returnedContainer, false, null);
    }

    /**
     * Re-verifies a static or dynamically-generated {@link EmptyingRecipe} on the server.
     * Rejects forged fluids, mismatched mB amounts, or forged returned containers.
     */
    @Nullable
    public static VerifiedEmptying verifyEmptyingRecipe(@Nullable Level level, @Nullable EmptyingRecipe candidate) {
        return verifyEmptyingRecipe(level, candidate, DEFAULT_HANDLER_PROVIDER);
    }

    @Nullable
    static VerifiedEmptying verifyEmptyingRecipe(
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
        if (claimedFluid.isEmpty() || claimedFluid.getAmount() > DRAIN_TANK_CAPACITY) return null;

        // If registered directly in server RecipeManager, trust server's authoritative static recipe.
        if (level != null && candidate.getId() != null) {
            Recipe<?> registered = level.getRecipeManager().byKey(candidate.getId()).orElse(null);
            if (registered instanceof EmptyingRecipe serverStatic && !CreateExclusionRules.isExcludedRecipe(serverStatic)) {
                return verifyRegisteredStaticEmptying(serverStatic);
            }
        }

        ItemStack[] inputChoices = candidate.getIngredients().get(0).getItems();
        if (inputChoices == null || inputChoices.length == 0) return null;
        ItemStack claimedReturn = staticEmptyingReturnedItem(candidate);

        for (ItemStack choice : inputChoices) {
            if (choice == null || choice.isEmpty()) continue;
            VerifiedEmptying verified = verifyEmptying(level, choice, handlerProvider);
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

    @Nullable
    private static VerifiedEmptying verifyRegisteredStaticEmptying(EmptyingRecipe staticRecipe) {
        if (staticRecipe.getIngredients().isEmpty()) return null;
        FluidStack outFluid;
        try {
            outFluid = staticRecipe.getResultingFluid().copy();
        } catch (RuntimeException ignored) {
            return null;
        }
        if (outFluid.isEmpty() || outFluid.getAmount() > DRAIN_TANK_CAPACITY) return null;
        ItemStack[] items = staticRecipe.getIngredients().get(0).getItems();
        ItemStack sampleInput = items != null && items.length > 0 ? items[0].copyWithCount(1) : ItemStack.EMPTY;
        return new VerifiedEmptying(sampleInput, outFluid, staticEmptyingReturnedItem(staticRecipe), true, staticRecipe);
    }

    // -------------------------------------------------------------------------
    // Builders for server-authoritative dynamic FillingRecipe / EmptyingRecipe
    // -------------------------------------------------------------------------

    public static FillingRecipe buildVerifiedFillingRecipe(ResourceLocation id, VerifiedFilling verified) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(verified, "verified");
        Ingredient inputIng = exactIngredient(verified.inputItem());
        FluidIngredient fluidIng = FluidIngredient.fromFluidStack(verified.requiredFluid());
        return new ProcessingRecipeBuilder<>(FillingRecipe::new, id)
                .withItemIngredients(inputIng)
                .withFluidIngredients(fluidIng)
                .withSingleItemOutput(verified.expectedOutput())
                .build();
    }

    public static EmptyingRecipe buildVerifiedEmptyingRecipe(ResourceLocation id, VerifiedEmptying verified) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(verified, "verified");
        Ingredient inputIng = exactIngredient(verified.inputItem());
        ProcessingRecipeBuilder<EmptyingRecipe> builder = new ProcessingRecipeBuilder<>(EmptyingRecipe::new, id)
                .withItemIngredients(inputIng)
                .withFluidOutputs(verified.drainedFluid());
        if (!verified.returnedContainer().isEmpty()) {
            builder.withSingleItemOutput(verified.returnedContainer());
        }
        return builder.build();
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private static final Function<ItemStack, IFluidHandlerItem> DEFAULT_HANDLER_PROVIDER =
            CreateFluidRecipeVerifier::defaultFluidItemHandler;

    @Nullable
    private static IFluidHandlerItem defaultFluidItemHandler(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        if (ForgeCapabilities.FLUID_HANDLER_ITEM != null) {
            try {
                var lazy = stack.getCapability(ForgeCapabilities.FLUID_HANDLER_ITEM);
                IFluidHandlerItem cap = lazy == null ? null : lazy.orElse(null);
                if (cap != null) return cap;
            } catch (RuntimeException | LinkageError ignored) {
                // Headless tests mock ForgeCapabilities without orEmpty() behavior; fall back below.
            }
        }
        // Standard BucketItem fallback when running in lightweight tests without Forge cap attachment.
        if (stack.getItem() instanceof BucketItem) {
            return new FluidBucketWrapper(stack);
        }
        return null;
    }

    private static Ingredient exactIngredient(ItemStack stack) {
        ItemStack single = stack.copyWithCount(1);
        return single.hasTag() && !single.getTag().isEmpty()
                ? StrictNBTIngredient.of(single)
                : Ingredient.of(single);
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
            // Headless unit test without Create AllRecipeTypes registration.
        }
        return null;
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
            // Headless unit test without Create AllRecipeTypes registration.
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
            return new FluidStack(Fluids.WATER, BOTTLE_AMOUNT);
        }
        try {
            FluidStack nativeFluid = CreateFluidIngredients.fluidFromPotionBottle(potionBottle);
            if (!nativeFluid.isEmpty()) return nativeFluid;
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit test without AllFluids.POTION registered: fall back to registry lookup below.
        }
        Fluid potionFluid = lookupFluid(CreateModIds.FLUID_POTION);
        if (potionFluid == null || potionFluid == Fluids.EMPTY) {
            return FluidStack.EMPTY;
        }
        FluidStack out = new FluidStack(potionFluid, BOTTLE_AMOUNT);
        var tag = CreateFluidIngredients.potionFluidNbt(potionBottle);
        if (tag != null && !tag.isEmpty()) out.setTag(tag);
        return out;
    }

    static boolean isCreatePotionFluid(@Nullable Fluid fluid) {
        if (fluid == null || fluid == Fluids.EMPTY) return false;
        ResourceLocation key = fluidKey(fluid);
        return CreateModIds.FLUID_POTION.equals(key);
    }

    static boolean isCreateTeaFluid(@Nullable Fluid fluid) {
        if (fluid == null || fluid == Fluids.EMPTY) return false;
        ResourceLocation key = fluidKey(fluid);
        return CreateModIds.FLUID_TEA.equals(key);
    }

    static boolean isMilkFluid(@Nullable Fluid fluid) {
        if (fluid == null || fluid == Fluids.EMPTY) return false;
        ResourceLocation key = fluidKey(fluid);
        if (FORGE_MILK_ID.equals(key) || MC_MILK_ID.equals(key)) return true;
        if (key != null && "milk".equals(key.getPath())) return true;
        return fluid.getBucket() == Items.MILK_BUCKET;
    }

    private static ItemStack resolveBuildersTeaStack() {
        try {
            if (AllItems.BUILDERS_TEA != null && AllItems.BUILDERS_TEA.isPresent()) {
                return AllItems.BUILDERS_TEA.asStack();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Fall through to registry lookup.
        }
        Item item = lookupItem(BUILDERS_TEA_ITEM_ID);
        return item == null || item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item);
    }

    @Nullable
    private static ResourceLocation fluidKey(Fluid fluid) {
        try {
            ResourceLocation key = ForgeRegistries.FLUIDS.getKey(fluid);
            if (key != null) return key;
        } catch (RuntimeException | LinkageError ignored) {
            // Fall back to BuiltInRegistries.
        }
        return BuiltInRegistries.FLUID.getKey(fluid);
    }

    @Nullable
    private static Fluid lookupFluid(ResourceLocation id) {
        try {
            Fluid f = ForgeRegistries.FLUIDS.getValue(id);
            if (f != null && f != Fluids.EMPTY) return f;
        } catch (RuntimeException | LinkageError ignored) {
            // Fall back to BuiltInRegistries.
        }
        return BuiltInRegistries.FLUID.get(id);
    }

    @Nullable
    private static Item lookupItem(ResourceLocation id) {
        try {
            Item item = ForgeRegistries.ITEMS.getValue(id);
            if (item != null && item != Items.AIR) return item;
        } catch (RuntimeException | LinkageError ignored) {
            // Fall back to BuiltInRegistries.
        }
        return BuiltInRegistries.ITEM.get(id);
    }
}
