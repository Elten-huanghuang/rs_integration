package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.simibubi.create.content.fluids.potion.PotionFluid;
import com.simibubi.create.content.fluids.potion.PotionFluidHandler;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.createmod.catnip.nbt.NBTHelper;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.PotionItem;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.PartialNBTIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Utilities bridging Create 6.0.8 {@link FluidIngredient} (both {@code FluidStackIngredient}
 * subset-NBT matching and {@code FluidTagIngredient}) and {@link PotionFluidHandler}
 * with RSI's {@link FluidTokenItem} and {@link IngredientSpec} ledger.
 */
public final class CreateFluidIngredients {
    /** Standard Create potion bottle fluid volume (250 mB = 1 bottle). */
    public static final int POTION_BOTTLE_AMOUNT = 250;
    public static final String NBT_KEY_BOTTLE = "Bottle";

    private CreateFluidIngredients() {}

    // -------------------------------------------------------------------------
    // FluidIngredient matching (explicitly enforces getRequiredAmount())
    // -------------------------------------------------------------------------

    /**
     * Checks both fluid identity/NBT/tag via {@link FluidIngredient#test(FluidStack)} AND
     * quantity via {@link FluidIngredient#getRequiredAmount()}, because Create's
     * {@code FluidStackIngredient#testInternal} intentionally ignores {@code amount}.
     */
    public static boolean matches(@Nullable FluidIngredient ingredient, @Nullable FluidStack candidate) {
        if (ingredient == null || ingredient == FluidIngredient.EMPTY
                || candidate == null || candidate.isEmpty()) {
            return false;
        }
        int required = ingredient.getRequiredAmount();
        return required > 0 && candidate.getAmount() >= required && ingredient.test(candidate);
    }

    /** Checks fluid identity/tag/subset-NBT only, ignoring {@code amount}. */
    public static boolean matchesTypeOnly(@Nullable FluidIngredient ingredient, @Nullable FluidStack candidate) {
        if (ingredient == null || ingredient == FluidIngredient.EMPTY
                || candidate == null || candidate.isEmpty()) {
            return false;
        }
        return ingredient.test(candidate);
    }

    /** Checks whether a {@link FluidTokenItem} stack satisfies both type/NBT and amount. */
    public static boolean matchesToken(@Nullable FluidIngredient ingredient, @Nullable ItemStack tokenStack) {
        if (tokenStack == null || tokenStack.isEmpty() || !FluidTokenItem.isToken(tokenStack)) {
            return false;
        }
        return matches(ingredient, FluidTokenItem.fluid(tokenStack));
    }

    // -------------------------------------------------------------------------
    // FluidIngredient -> RSI IngredientSpec (FluidTokenItem)
    // -------------------------------------------------------------------------

    @Nullable
    public static IngredientSpec toIngredientSpec(@Nullable FluidIngredient source) {
        if (!RsiItems.ALCHEMIST_INK_FLUID.isPresent()) return null;
        return toIngredientSpec(source, RsiItems.ALCHEMIST_INK_FLUID.get());
    }

    /**
     * Converts a Create {@link FluidIngredient} into an RSI {@link IngredientSpec} backed by
     * {@link FluidTokenItem} tokens. Uses {@link PartialNBTIngredient} when a fluid carries
     * required NBT so Create's subset-NBT semantics hold in both planning and execution, and
     * {@link StrictNBTIngredient} for tagless fluids.
     */
    @Nullable
    public static IngredientSpec toIngredientSpec(
            @Nullable FluidIngredient source, @Nullable Item tokenItem) {
        if (source == null || source == FluidIngredient.EMPTY || tokenItem == null) return null;
        int amount = source.getRequiredAmount();
        if (amount <= 0) return null;

        List<FluidStack> matching;
        try {
            matching = source.getMatchingFluidStacks();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        if (matching == null || matching.isEmpty()) return null;

        List<Ingredient> choices = new ArrayList<>(matching.size());
        for (FluidStack fluid : matching) {
            if (fluid == null || fluid.isEmpty()) continue;
            ItemStack token = FluidTokenItem.token(tokenItem, fluid.copy());
            if (token.isEmpty()) continue;
            if (fluid.hasTag() && !fluid.getTag().isEmpty()) {
                choices.add(PartialNBTIngredient.of(token.getItem(), token.getTag().copy()));
            } else {
                choices.add(StrictNBTIngredient.of(token.copyWithCount(1)));
            }
        }
        if (choices.isEmpty()) return null;
        Ingredient ingredient = choices.size() == 1
                ? choices.get(0)
                : CompoundIngredient.of(choices.toArray(Ingredient[]::new));
        return new IngredientSpec(ingredient, amount);
    }

    // -------------------------------------------------------------------------
    // Token / ResourceKey conversions
    // -------------------------------------------------------------------------

    public static boolean isFluidToken(@Nullable ItemStack stack) {
        return stack != null && !stack.isEmpty() && FluidTokenItem.isToken(stack);
    }

    public static FluidStack fluidFromToken(@Nullable ItemStack stack) {
        return stack == null || stack.isEmpty() ? FluidStack.EMPTY : FluidTokenItem.fluid(stack);
    }

    public static ItemStack tokenFromFluid(@Nullable FluidStack fluid) {
        if (fluid == null || fluid.isEmpty() || !RsiItems.ALCHEMIST_INK_FLUID.isPresent()) {
            return ItemStack.EMPTY;
        }
        return FluidTokenItem.token(fluid);
    }

    public static ItemStack tokenFromFluid(@Nullable FluidStack fluid, @Nullable Item tokenItem) {
        if (fluid == null || fluid.isEmpty() || tokenItem == null) return ItemStack.EMPTY;
        return FluidTokenItem.token(tokenItem, fluid);
    }

    public static IntegrationResourceKey fluidResourceKey(FluidStack fluid) {
        return IntegrationResourceKey.fluid(fluid);
    }

    public static FluidStack fluidStackFromResource(@Nullable IntegrationResourceKey resource, int amount) {
        if (resource == null
                || resource.kind() != IntegrationResourceKey.ResourceKind.FLUID
                || amount <= 0) {
            return FluidStack.EMPTY;
        }
        Fluid fluid = null;
        try {
            fluid = ForgeRegistries.FLUIDS.getValue(resource.id());
        } catch (RuntimeException | LinkageError ignored) {
            // Fall back to built-in registry in headless tests.
        }
        if (fluid == null || fluid == Fluids.EMPTY) {
            fluid = BuiltInRegistries.FLUID.get(resource.id());
        }
        if (fluid == null || fluid == Fluids.EMPTY) return FluidStack.EMPTY;
        FluidStack stack = new FluidStack(fluid, amount);
        CompoundTag identity = resource.identity();
        if (!identity.isEmpty()) stack.setTag(identity);
        return stack;
    }

    // -------------------------------------------------------------------------
    // PotionFluidHandler helpers (250 mB regular water bottle <-> minecraft:water;
    // all other potions <-> create:potion preserving Potion/Bottle/CustomPotionEffects)
    // -------------------------------------------------------------------------

    public static boolean isPotionBottle(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        try {
            return PotionFluidHandler.isPotionItem(stack);
        } catch (RuntimeException | LinkageError ignored) {
            // In headless unit tests without bound Create item tags, mirror PotionFluidHandler's core check.
            return stack.getItem() instanceof PotionItem
                    && !(stack.getCraftingRemainingItem().getItem() instanceof BucketItem);
        }
    }

    /**
     * Returns true for a standard water bottle (regular {@link Items#POTION}, {@link Potions#WATER},
     * no custom effects) which Create maps to {@code 250 mB minecraft:water} rather than
     * {@code create:potion}.
     */
    public static boolean isPlainWaterBottle(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.is(Items.POTION)) return false;
        return PotionUtils.getPotion(stack) == Potions.WATER
                && PotionUtils.getCustomEffects(stack).isEmpty();
    }

    /**
     * Converts a potion bottle to its exact Create 250 mB fluid representation:
     * plain regular water bottle -> {@code minecraft:water}, all other potions ->
     * {@code create:potion} with {@code Potion}, {@code Bottle}, and {@code CustomPotionEffects}.
     */
    public static FluidStack fluidFromPotionBottle(@Nullable ItemStack stack) {
        if (!isPotionBottle(stack)) return FluidStack.EMPTY;
        if (isPlainWaterBottle(stack)) {
            return new FluidStack(Fluids.WATER, POTION_BOTTLE_AMOUNT);
        }
        return PotionFluidHandler.getFluidFromPotionItem(stack);
    }

    /**
     * Computes the exact Create {@code create:potion} NBT tag ({@code Potion}, {@code Bottle},
     * and optional {@code CustomPotionEffects}) for a non-water potion bottle, or {@code null}
     * if the bottle is a plain regular water bottle (which maps to tagless {@code minecraft:water})
     * or not a potion bottle.
     */
    @Nullable
    public static CompoundTag potionFluidNbt(@Nullable ItemStack stack) {
        if (!isPotionBottle(stack) || isPlainWaterBottle(stack)) return null;
        Potion potion = PotionUtils.getPotion(stack);
        List<MobEffectInstance> customEffects = PotionUtils.getCustomEffects(stack);
        PotionFluid.BottleType bottleType = PotionFluidHandler.bottleTypeFromItem(stack.getItem());
        CompoundTag tag = new CompoundTag();
        if (potion != Potions.EMPTY) {
            var key = BuiltInRegistries.POTION.getKey(potion);
            if (key != null) tag.putString("Potion", key.toString());
        }
        if (!customEffects.isEmpty()) {
            ItemStack tmp = new ItemStack(Items.POTION);
            PotionUtils.setCustomEffects(tmp, customEffects);
            if (tmp.hasTag() && tmp.getTag().contains("CustomPotionEffects")) {
                tag.put("CustomPotionEffects", tmp.getTag().get("CustomPotionEffects").copy());
            }
        }
        NBTHelper.writeEnum(tag, NBT_KEY_BOTTLE, bottleType);
        return tag;
    }

    /**
     * Fills a glass bottle from {@code 250 mB} of {@code minecraft:water} or {@code create:potion},
     * faithfully restoring regular/splash/lingering item type plus {@code Potion} and
     * {@code CustomPotionEffects} NBT.
     */
    public static ItemStack fillBottleFromFluid(ItemStack bottle, @Nullable FluidStack fluid) {
        if (fluid == null || fluid.isEmpty() || fluid.getAmount() < POTION_BOTTLE_AMOUNT) {
            return ItemStack.EMPTY;
        }
        if (fluid.getFluid() == Fluids.WATER && (!fluid.hasTag() || fluid.getTag().isEmpty())) {
            return PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        }
        return PotionFluidHandler.fillBottle(bottle, fluid);
    }

    /** Reconstructs the potion bottle {@link ItemStack} directly from a Create potion fluid NBT tag. */
    public static ItemStack bottleFromPotionFluidNbt(@Nullable CompoundTag tag) {
        if (tag == null || tag.isEmpty()) {
            return PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        }
        PotionFluid.BottleType bottleType = NBTHelper.readEnum(tag, NBT_KEY_BOTTLE, PotionFluid.BottleType.class);
        ItemStack out = new ItemStack(PotionFluidHandler.itemFromBottleType(bottleType));
        PotionUtils.setPotion(out, PotionUtils.getPotion(tag));
        List<MobEffectInstance> customEffects = PotionUtils.getCustomEffects(tag);
        if (!customEffects.isEmpty()) {
            PotionUtils.setCustomEffects(out, customEffects);
        }
        return out;
    }
}
