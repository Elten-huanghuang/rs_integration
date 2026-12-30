package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.EmptyFluid;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandlerItem;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies server-side container verification ({@link CreateFluidRecipeVerifier}) and
 * on-demand dynamic recipe resolution ({@link CreateFluidDynamicRecipeResolver}):
 * <ul>
 *     <li>Water bottle (250 mB {@code minecraft:water}) &amp; potion bottles preserving full NBT
 *     ({@code Potion}, {@code Bottle}, {@code CustomPotionEffects})</li>
 *     <li>Builders' Tea (250 mB {@code create:tea}) &amp; empty bucket milk (1000 mB)</li>
 *     <li>Strict rejection of {@link Items#MILK_BUCKET} as a fillable container</li>
 *     <li>Generic {@link IFluidHandlerItem}: partial 500 mB fill preserving NBT &amp;
 *     1000 mB capped partial drain from 2500 mB tank preserving 1500 mB remaining NBT</li>
 *     <li>Server rejection of client-forged dynamic {@link FillingRecipe} / {@link EmptyingRecipe}</li>
 * </ul>
 */
class CreateFluidRecipeVerifierTest extends BootstrapTest {
    private static Fluid ensureFluid(ResourceLocation id) {
        Fluid existing = ForgeRegistries.FLUIDS.getValue(id);
        if (existing != null && existing != Fluids.EMPTY) return existing;
        ForgeRegistry<Fluid> registry = (ForgeRegistry<Fluid>) ForgeRegistries.FLUIDS;
        boolean locked = registry.isLocked();
        registry.unfreeze();
        try {
            Method unfreeze = BuiltInRegistries.FLUID.getClass().getMethod("unfreeze");
            unfreeze.setAccessible(true);
            unfreeze.invoke(BuiltInRegistries.FLUID);
            Fluid custom = new EmptyFluid() {
                @Override
                public boolean isSame(Fluid other) {
                    return other == this;
                }
            };
            registry.register(id, custom);
            return custom;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Failed to register test fluid " + id, failure);
        } finally {
            BuiltInRegistries.FLUID.freeze();
            if (locked) registry.freeze();
        }
    }

    private static Item ensureItem(ResourceLocation id) {
        Item existing = ForgeRegistries.ITEMS.getValue(id);
        if (existing != null && existing != Items.AIR) return existing;
        ForgeRegistry<Item> registry = (ForgeRegistry<Item>) ForgeRegistries.ITEMS;
        boolean locked = registry.isLocked();
        registry.unfreeze();
        try {
            Method unfreeze = BuiltInRegistries.ITEM.getClass().getMethod("unfreeze");
            unfreeze.setAccessible(true);
            unfreeze.invoke(BuiltInRegistries.ITEM);
            Item custom = new Item(new Item.Properties());
            registry.register(id, custom);
            return custom;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Failed to register test item " + id, failure);
        } finally {
            BuiltInRegistries.ITEM.freeze();
            if (locked) registry.freeze();
        }
    }

    /** Stateful NBT-backed {@link IFluidHandlerItem} simulating modded multi-bucket / partial fluid tanks. */
    private static final class NbtTankItemHandler implements IFluidHandlerItem {
        private static final String KEY_FLUID = "FluidAmt";
        private static final String KEY_META = "TankLabel";

        private final ItemStack container;
        private final int capacity;
        private final Fluid allowedFluid;

        NbtTankItemHandler(ItemStack container, int capacity, Fluid allowedFluid) {
            this.container = container;
            this.capacity = capacity;
            this.allowedFluid = allowedFluid;
        }

        private int currentAmount() {
            return container.hasTag() ? container.getTag().getInt(KEY_FLUID) : 0;
        }

        private void setCurrentAmount(int amount) {
            if (amount <= 0) {
                if (container.hasTag()) container.getTag().remove(KEY_FLUID);
            } else {
                container.getOrCreateTag().putInt(KEY_FLUID, amount);
            }
        }

        @Override
        public ItemStack getContainer() {
            return container;
        }

        @Override
        public int getTanks() {
            return 1;
        }

        @Override
        public FluidStack getFluidInTank(int tank) {
            int amt = currentAmount();
            return amt <= 0 ? FluidStack.EMPTY : new FluidStack(allowedFluid, amt);
        }

        @Override
        public int getTankCapacity(int tank) {
            return capacity;
        }

        @Override
        public boolean isFluidValid(int tank, FluidStack stack) {
            return !stack.isEmpty() && stack.getFluid().isSame(allowedFluid);
        }

        @Override
        public int fill(FluidStack resource, FluidAction action) {
            if (!isFluidValid(0, resource)) return 0;
            int current = currentAmount();
            int space = Math.max(0, capacity - current);
            int filled = Math.min(space, resource.getAmount());
            if (filled > 0 && action.execute()) {
                setCurrentAmount(current + filled);
            }
            return filled;
        }

        @Override
        public FluidStack drain(FluidStack resource, FluidAction action) {
            if (!isFluidValid(0, resource)) return FluidStack.EMPTY;
            return drain(resource.getAmount(), action);
        }

        @Override
        public FluidStack drain(int maxDrain, FluidAction action) {
            int current = currentAmount();
            int drained = Math.min(current, maxDrain);
            if (drained <= 0) return FluidStack.EMPTY;
            if (action.execute()) {
                setCurrentAmount(current - drained);
            }
            return new FluidStack(allowedFluid, drained);
        }

        static ItemStack tankStack(Item item, int amount, String label) {
            ItemStack stack = new ItemStack(item);
            stack.getOrCreateTag().putString(KEY_META, label);
            if (amount > 0) stack.getOrCreateTag().putInt(KEY_FLUID, amount);
            return stack;
        }
    }

    @Test
    void waterBottleRoundTripsAtExact250MbVanillaWater() {
        // Fill GLASS_BOTTLE + 250 mB water -> water bottle
        CreateFluidRecipeVerifier.VerifiedFilling filled = CreateFluidRecipeVerifier.verifyFilling(
                null, new ItemStack(Items.GLASS_BOTTLE), new FluidStack(Fluids.WATER, 1000));
        assertNotNull(filled);
        assertEquals(Fluids.WATER, filled.requiredFluid().getFluid());
        assertEquals(250, filled.requiredFluid().getAmount());
        assertFalse(filled.requiredFluid().hasTag());
        assertEquals(Items.POTION, filled.expectedOutput().getItem());
        assertEquals(Potions.WATER, PotionUtils.getPotion(filled.expectedOutput()));

        // Insufficient offered fluid (<250 mB) fails verification
        assertNull(CreateFluidRecipeVerifier.verifyFilling(
                null, new ItemStack(Items.GLASS_BOTTLE), new FluidStack(Fluids.WATER, 249)));

        // Drain water bottle -> 250 mB minecraft:water + GLASS_BOTTLE
        CreateFluidRecipeVerifier.VerifiedEmptying emptied = CreateFluidRecipeVerifier.verifyEmptying(
                null, filled.expectedOutput());
        assertNotNull(emptied);
        assertEquals(Fluids.WATER, emptied.drainedFluid().getFluid());
        assertEquals(250, emptied.drainedFluid().getAmount());
        assertFalse(emptied.drainedFluid().hasTag());
        assertEquals(Items.GLASS_BOTTLE, emptied.returnedContainer().getItem());
    }

    @Test
    void potionBottlesPreserveFullNbtAcrossEmptyingAndFilling() {
        Fluid potionFluid = ensureFluid(CreateModIds.FLUID_POTION);

        // Lingering potion with custom effects
        ItemStack lingering = PotionUtils.setPotion(new ItemStack(Items.LINGERING_POTION), Potions.STRONG_HEALING);
        PotionUtils.setCustomEffects(lingering, List.of(new MobEffectInstance(MobEffects.NIGHT_VISION, 400, 1)));

        CreateFluidRecipeVerifier.VerifiedEmptying emptied = CreateFluidRecipeVerifier.verifyEmptying(null, lingering);
        assertNotNull(emptied);
        assertEquals(potionFluid, emptied.drainedFluid().getFluid());
        assertEquals(250, emptied.drainedFluid().getAmount());
        assertTrue(emptied.drainedFluid().hasTag());
        assertEquals("LINGERING", emptied.drainedFluid().getTag().getString(CreateFluidIngredients.NBT_KEY_BOTTLE));
        assertTrue(emptied.drainedFluid().getTag().contains("CustomPotionEffects"));
        assertEquals(Items.GLASS_BOTTLE, emptied.returnedContainer().getItem());

        // Fill GLASS_BOTTLE back with exact 250 mB create:potion (NBT) -> identical lingering bottle
        CreateFluidRecipeVerifier.VerifiedFilling refilled = CreateFluidRecipeVerifier.verifyFilling(
                null, new ItemStack(Items.GLASS_BOTTLE), emptied.drainedFluid());
        assertNotNull(refilled);
        assertEquals(250, refilled.requiredFluid().getAmount());
        assertEquals(Items.LINGERING_POTION, refilled.expectedOutput().getItem());
        assertEquals(Potions.STRONG_HEALING, PotionUtils.getPotion(refilled.expectedOutput()));
        List<MobEffectInstance> effects = PotionUtils.getCustomEffects(refilled.expectedOutput());
        assertEquals(1, effects.size());
        assertEquals(MobEffects.NIGHT_VISION, effects.get(0).getEffect());
        assertEquals(400, effects.get(0).getDuration());
    }

    @Test
    void buildersTeaAndMilkBucketConversionsWorkWhileMilkBucketIsStrictlyRejectedAsFillInput() {
        Fluid teaFluid = ensureFluid(CreateModIds.FLUID_TEA);
        Item buildersTeaItem = ensureItem(CreateModIds.id("builders_tea"));

        CreateFluidRecipeVerifier.VerifiedFilling teaFill = CreateFluidRecipeVerifier.verifyFilling(
                null, new ItemStack(Items.GLASS_BOTTLE), new FluidStack(teaFluid, 250));
        assertNotNull(teaFill);
        assertEquals(250, teaFill.requiredFluid().getAmount());
        assertEquals(buildersTeaItem, teaFill.expectedOutput().getItem());

        // Empty bucket + 1000 mB forge:milk -> MILK_BUCKET
        Fluid milkFluid = ensureFluid(new ResourceLocation("forge", "milk"));
        CreateFluidRecipeVerifier.VerifiedFilling milkFill = CreateFluidRecipeVerifier.verifyFilling(
                null, new ItemStack(Items.BUCKET), new FluidStack(milkFluid, 1000));
        assertNotNull(milkFill);
        assertEquals(1000, milkFill.requiredFluid().getAmount());
        assertEquals(Items.MILK_BUCKET, milkFill.expectedOutput().getItem());

        // MILK_BUCKET MUST ALWAYS be rejected as a Spout filling input — even if a handler claims space!
        assertNull(CreateFluidRecipeVerifier.verifyFilling(
                null,
                new ItemStack(Items.MILK_BUCKET),
                new FluidStack(Fluids.WATER, 1000),
                stack -> new NbtTankItemHandler(stack, 1000, Fluids.WATER)));
    }

    @Test
    void genericFluidHandlerPreservesNbtOnPartial500MbFillAnd1000MbCappedPartialDrain() {
        Item customTankItem = Items.IRON_INGOT; // arbitrary stand-in item with test IFluidHandlerItem provider

        // 1. Fill a 500 mB capacity container carrying custom NBT; Spout offered 1000 mB -> exact 500 mB!
        ItemStack emptyTank = NbtTankItemHandler.tankStack(customTankItem, 0, "alpha_cell");
        CreateFluidRecipeVerifier.VerifiedFilling filled = CreateFluidRecipeVerifier.verifyFilling(
                null,
                emptyTank,
                new FluidStack(Fluids.LAVA, 1000),
                stack -> new NbtTankItemHandler(stack, 500, Fluids.LAVA));
        assertNotNull(filled);
        assertEquals(500, filled.requiredFluid().getAmount());
        assertEquals(Fluids.LAVA, filled.requiredFluid().getFluid());
        assertEquals(500, filled.expectedOutput().getTag().getInt(NbtTankItemHandler.KEY_FLUID));
        assertEquals("alpha_cell", filled.expectedOutput().getTag().getString(NbtTankItemHandler.KEY_META));
        // Caller's input stack must NOT be mutated
        assertEquals(0, emptyTank.getTag().getInt(NbtTankItemHandler.KEY_FLUID));

        // 2. Drain a 2500 mB tank carrying custom NBT -> capped at 1000 mB, returning 1500 mB tank + NBT!
        ItemStack fullTank = NbtTankItemHandler.tankStack(customTankItem, 2500, "beta_reservoir");
        CreateFluidRecipeVerifier.VerifiedEmptying drained = CreateFluidRecipeVerifier.verifyEmptying(
                null,
                fullTank,
                stack -> new NbtTankItemHandler(stack, 4000, Fluids.LAVA));
        assertNotNull(drained);
        assertEquals(Fluids.LAVA, drained.drainedFluid().getFluid());
        assertEquals(1000, drained.drainedFluid().getAmount());
        assertEquals(1500, drained.returnedContainer().getTag().getInt(NbtTankItemHandler.KEY_FLUID));
        assertEquals("beta_reservoir", drained.returnedContainer().getTag().getString(NbtTankItemHandler.KEY_META));
        // Caller's input stack must remain untouched at 2500 mB
        assertEquals(2500, fullTank.getTag().getInt(NbtTankItemHandler.KEY_FLUID));
    }

    private static FillingRecipe mockFilling(
            ResourceLocation id, Ingredient input, FluidIngredient fluid, ItemStack output) {
        FillingRecipe recipe = mock(FillingRecipe.class);
        when(recipe.getId()).thenReturn(id);
        when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, input));
        when(recipe.getFluidIngredients()).thenReturn(NonNullList.of(FluidIngredient.EMPTY, fluid));
        when(recipe.getRequiredFluid()).thenReturn(fluid);
        when(recipe.getRollableResults()).thenReturn(List.of(new ProcessingOutput(output, 1.0F)));
        when(recipe.getFluidResults()).thenReturn(NonNullList.create());
        return recipe;
    }

    private static EmptyingRecipe mockEmptying(
            ResourceLocation id, Ingredient input, FluidStack fluid, ItemStack returnOut) {
        EmptyingRecipe recipe = mock(EmptyingRecipe.class);
        when(recipe.getId()).thenReturn(id);
        when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, input));
        when(recipe.getFluidIngredients()).thenReturn(NonNullList.create());
        when(recipe.getFluidResults()).thenReturn(NonNullList.of(FluidStack.EMPTY, fluid));
        when(recipe.getResultingFluid()).thenReturn(fluid);
        when(recipe.getRollableResults()).thenReturn(returnOut.isEmpty()
                ? List.of() : List.of(new ProcessingOutput(returnOut, 1.0F)));
        return recipe;
    }

    @Test
    void serverRejectsClientForgedDynamicFillingAndEmptyingRecipes() {
        // Forged FillingRecipe: GLASS_BOTTLE + 250 mB water claiming DIAMOND output -> MUST REJECT!
        FillingRecipe forgedFill = mockFilling(
                CreateModIds.id("fill_forged"),
                Ingredient.of(Items.GLASS_BOTTLE),
                FluidIngredient.fromFluid(Fluids.WATER, 250),
                new ItemStack(Items.DIAMOND));
        assertNull(CreateFluidRecipeVerifier.verifyFillingRecipe(null, forgedFill));

        // Legitimate dynamic FillingRecipe: GLASS_BOTTLE + 250 mB water -> water bottle -> PASSES!
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        FillingRecipe legitFill = mockFilling(
                CreateModIds.id("fill_water_bottle"),
                Ingredient.of(Items.GLASS_BOTTLE),
                FluidIngredient.fromFluid(Fluids.WATER, 250),
                waterBottle);
        CreateFluidRecipeVerifier.VerifiedFilling verifiedFill =
                CreateFluidRecipeVerifier.verifyFillingRecipe(null, legitFill);
        assertNotNull(verifiedFill);
        assertEquals(250, verifiedFill.requiredFluid().getAmount());
        assertTrue(ItemStack.isSameItemSameTags(waterBottle, verifiedFill.expectedOutput()));

        // Forged EmptyingRecipe: WATER_BUCKET claiming 1000 mB LAVA + BUCKET -> MUST REJECT!
        EmptyingRecipe forgedDrainFluid = mockEmptying(
                CreateModIds.id("empty_forged"),
                Ingredient.of(Items.WATER_BUCKET),
                new FluidStack(Fluids.LAVA, 1000),
                new ItemStack(Items.BUCKET));
        assertNull(CreateFluidRecipeVerifier.verifyEmptyingRecipe(null, forgedDrainFluid));

        // Forged EmptyingRecipe: WATER_BUCKET claiming 1000 mB WATER + DIAMOND return -> MUST REJECT!
        EmptyingRecipe forgedDrainReturn = mockEmptying(
                CreateModIds.id("empty_forged2"),
                Ingredient.of(Items.WATER_BUCKET),
                new FluidStack(Fluids.WATER, 1000),
                new ItemStack(Items.DIAMOND));
        assertNull(CreateFluidRecipeVerifier.verifyEmptyingRecipe(null, forgedDrainReturn));

        // Legitimate EmptyingRecipe: WATER_BUCKET -> 1000 mB WATER + BUCKET -> PASSES!
        EmptyingRecipe legitDrain = mockEmptying(
                CreateModIds.id("empty_legit"),
                Ingredient.of(Items.WATER_BUCKET),
                new FluidStack(Fluids.WATER, 1000),
                new ItemStack(Items.BUCKET));
        CreateFluidRecipeVerifier.VerifiedEmptying verifiedDrain =
                CreateFluidRecipeVerifier.verifyEmptyingRecipe(null, legitDrain);
        assertNotNull(verifiedDrain);
        assertEquals(Fluids.WATER, verifiedDrain.drainedFluid().getFluid());
        assertEquals(1000, verifiedDrain.drainedFluid().getAmount());
        assertEquals(Items.BUCKET, verifiedDrain.returnedContainer().getItem());
    }

    @Test
    void dynamicResolverRebuildsVerifiedRecipesForJeiFillAndEmptyIdsAndRejectsMilkBucket() {
        java.util.function.BiFunction<ResourceLocation, CreateFluidRecipeVerifier.VerifiedFilling, FillingRecipe>
                mockFillBuilder = (id, v) -> mockFilling(
                        id, Ingredient.of(v.inputItem()),
                        FluidIngredient.fromFluidStack(v.requiredFluid()), v.expectedOutput());
        java.util.function.BiFunction<ResourceLocation, CreateFluidRecipeVerifier.VerifiedEmptying, EmptyingRecipe>
                mockEmptyBuilder = (id, v) -> mockEmptying(
                        id, Ingredient.of(v.inputItem()), v.drainedFluid(), v.returnedContainer());

        Recipe<?> fillWaterBucket = CreateFluidDynamicRecipeResolver.resolveWithBuilders(
                null, CreateModIds.id("fill_minecraft_bucket_with_minecraft_water"),
                null, mockFillBuilder, mockEmptyBuilder);
        FillingRecipe filling = assertInstanceOf(FillingRecipe.class, fillWaterBucket);
        assertEquals(1000, filling.getRequiredFluid().getRequiredAmount());
        assertEquals(Items.WATER_BUCKET, filling.getRollableResults().get(0).getStack().getItem());

        Recipe<?> emptyWaterBucket = CreateFluidDynamicRecipeResolver.resolveWithBuilders(
                null, CreateModIds.id("empty_minecraft_water_bucket_of_minecraft_water"),
                null, mockFillBuilder, mockEmptyBuilder);
        EmptyingRecipe emptying = assertInstanceOf(EmptyingRecipe.class, emptyWaterBucket);
        assertEquals(Fluids.WATER, emptying.getResultingFluid().getFluid());
        assertEquals(1000, emptying.getResultingFluid().getAmount());
        assertEquals(Items.BUCKET, emptying.getRollableResults().get(0).getStack().getItem());

        // MILK_BUCKET filling MUST be rejected even via dynamic ID
        assertNull(CreateFluidDynamicRecipeResolver.resolveWithBuilders(
                null, CreateModIds.id("fill_minecraft_milk_bucket_with_minecraft_water"),
                null, mockFillBuilder, mockEmptyBuilder));

        // Deterministic potion bottle alias resolution
        ensureFluid(CreateModIds.FLUID_POTION);
        Recipe<?> waterBottleFill = CreateFluidDynamicRecipeResolver.resolveWithBuilders(
                null, CreateModIds.id("rsi_spout_potion/regular/minecraft/water"),
                null, mockFillBuilder, mockEmptyBuilder);
        FillingRecipe potionFilling = assertInstanceOf(FillingRecipe.class, waterBottleFill);
        assertEquals(250, potionFilling.getRequiredFluid().getRequiredAmount());

        Recipe<?> splashHealingDrain = CreateFluidDynamicRecipeResolver.resolveWithBuilders(
                null, CreateModIds.id("rsi_drain_potion/splash/minecraft/healing"),
                null, mockFillBuilder, mockEmptyBuilder);
        EmptyingRecipe potionEmptying = assertInstanceOf(EmptyingRecipe.class, splashHealingDrain);
        assertEquals(250, potionEmptying.getResultingFluid().getAmount());
        assertEquals("SPLASH", potionEmptying.getResultingFluid().getTag().getString("Bottle"));
        assertEquals(Items.GLASS_BOTTLE, potionEmptying.getRollableResults().get(0).getStack().getItem());
    }
}
