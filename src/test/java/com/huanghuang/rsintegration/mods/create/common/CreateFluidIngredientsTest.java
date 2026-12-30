package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.PartialNBTIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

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
 * Verifies Create {@link FluidIngredient} (stack subset-NBT + tag + required amount)
 * and {@code PotionFluidHandler} bottle/fluid conversions.
 */
class CreateFluidIngredientsTest extends BootstrapTest {
    private static Item testFluidToken() {
        return InkFluidTestFixtures.tokenItem();
    }

    @Test
    void fluidStackIngredientChecksRequiredAmountSeparately() {
        FluidIngredient water250 = FluidIngredient.fromFluid(Fluids.WATER, 250);

        assertFalse(CreateFluidIngredients.matches(water250, new FluidStack(Fluids.WATER, 249)));
        assertTrue(CreateFluidIngredients.matches(water250, new FluidStack(Fluids.WATER, 250)));
        assertTrue(CreateFluidIngredients.matches(water250, new FluidStack(Fluids.WATER, 1000)));
        assertFalse(CreateFluidIngredients.matches(water250, new FluidStack(Fluids.LAVA, 250)));
        assertFalse(CreateFluidIngredients.matches(water250, FluidStack.EMPTY));
        assertFalse(CreateFluidIngredients.matches(FluidIngredient.EMPTY, new FluidStack(Fluids.WATER, 250)));

        // Type-only ignores amount
        assertTrue(CreateFluidIngredients.matchesTypeOnly(water250, new FluidStack(Fluids.WATER, 1)));
        assertFalse(CreateFluidIngredients.matchesTypeOnly(water250, new FluidStack(Fluids.LAVA, 1000)));

        // Token conversion uses StrictNBTIngredient for tagless fluids
        Item tokenItem = testFluidToken();
        IngredientSpec spec = CreateFluidIngredients.toIngredientSpec(water250, tokenItem);
        assertNotNull(spec);
        assertEquals(250, spec.count());
        assertInstanceOf(StrictNBTIngredient.class, spec.ingredient());

        ItemStack waterToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 250));
        ItemStack lavaToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.LAVA, 250));
        assertTrue(IngredientMatcher.test(spec.ingredient(), waterToken));
        assertFalse(IngredientMatcher.test(spec.ingredient(), lavaToken));
        assertTrue(CreateFluidIngredients.matchesToken(water250, waterToken));
        assertFalse(CreateFluidIngredients.matchesToken(
                water250, FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 100))));
    }

    @Test
    void fluidStackIngredientPreservesSubsetNbtMatching() {
        CompoundTag requiredTag = new CompoundTag();
        requiredTag.putString("Potion", "minecraft:healing");
        requiredTag.putString("Bottle", "REGULAR");
        FluidIngredient required = FluidIngredient.fromFluidStack(
                new FluidStack(Fluids.WATER, 250, requiredTag));

        CompoundTag exactTag = requiredTag.copy();
        CompoundTag supersetTag = requiredTag.copy();
        supersetTag.putInt("ExtraData", 7);
        CompoundTag wrongTag = new CompoundTag();
        wrongTag.putString("Potion", "minecraft:swiftness");
        wrongTag.putString("Bottle", "REGULAR");

        // Direct Create FluidIngredient matching + required amount
        assertTrue(CreateFluidIngredients.matches(required, new FluidStack(Fluids.WATER, 250, exactTag)));
        assertTrue(CreateFluidIngredients.matches(required, new FluidStack(Fluids.WATER, 500, supersetTag)));
        assertFalse(CreateFluidIngredients.matches(required, new FluidStack(Fluids.WATER, 249, supersetTag)));
        assertFalse(CreateFluidIngredients.matches(required, new FluidStack(Fluids.WATER, 250, wrongTag)));
        assertFalse(CreateFluidIngredients.matches(required, new FluidStack(Fluids.WATER, 250)));

        // RSI IngredientSpec uses PartialNBTIngredient to preserve subset NBT semantics
        Item tokenItem = testFluidToken();
        IngredientSpec spec = CreateFluidIngredients.toIngredientSpec(required, tokenItem);
        assertNotNull(spec);
        assertEquals(250, spec.count());
        assertInstanceOf(PartialNBTIngredient.class, spec.ingredient());

        ItemStack exactToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 1, exactTag));
        ItemStack supersetToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 1, supersetTag));
        ItemStack wrongToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 1, wrongTag));
        ItemStack taglessToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 1));

        assertTrue(IngredientMatcher.test(spec.ingredient(), exactToken));
        assertTrue(IngredientMatcher.test(spec.ingredient(), supersetToken));
        assertFalse(IngredientMatcher.test(spec.ingredient(), wrongToken));
        assertFalse(IngredientMatcher.test(spec.ingredient(), taglessToken));
    }

    @Test
    void fluidTagIngredientExpandsToCompoundTokenIngredientAndFailsClosedWhenEmpty() {
        FluidIngredient tagLike = mock(FluidIngredient.class);
        when(tagLike.getRequiredAmount()).thenReturn(500);
        when(tagLike.getMatchingFluidStacks()).thenReturn(List.of(
                new FluidStack(Fluids.WATER, 500),
                new FluidStack(Fluids.LAVA, 500)));

        Item tokenItem = testFluidToken();
        IngredientSpec spec = CreateFluidIngredients.toIngredientSpec(tagLike, tokenItem);
        assertNotNull(spec);
        assertEquals(500, spec.count());
        assertInstanceOf(CompoundIngredient.class, spec.ingredient());
        assertTrue(IngredientMatcher.test(
                spec.ingredient(), FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 1))));
        assertTrue(IngredientMatcher.test(
                spec.ingredient(), FluidTokenItem.token(tokenItem, new FluidStack(Fluids.LAVA, 1))));

        FluidIngredient emptyTag = mock(FluidIngredient.class);
        when(emptyTag.getRequiredAmount()).thenReturn(500);
        when(emptyTag.getMatchingFluidStacks()).thenReturn(List.of());
        assertNull(CreateFluidIngredients.toIngredientSpec(emptyTag, tokenItem));
    }

    @Test
    void plainWaterBottleMapsTo250MbVanillaWaterWhileOtherPotionsPreserveNbt() {
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        assertTrue(CreateFluidIngredients.isPotionBottle(waterBottle));
        assertTrue(CreateFluidIngredients.isPlainWaterBottle(waterBottle));
        assertNull(CreateFluidIngredients.potionFluidNbt(waterBottle));

        FluidStack drainedWater = CreateFluidIngredients.fluidFromPotionBottle(waterBottle);
        assertEquals(Fluids.WATER, drainedWater.getFluid());
        assertEquals(250, drainedWater.getAmount());
        assertFalse(drainedWater.hasTag());

        ItemStack refilledWater = CreateFluidIngredients.fillBottleFromFluid(
                new ItemStack(Items.GLASS_BOTTLE), drainedWater);
        assertEquals(Items.POTION, refilledWater.getItem());
        assertEquals(Potions.WATER, PotionUtils.getPotion(refilledWater));
        assertTrue(PotionUtils.getCustomEffects(refilledWater).isEmpty());

        // Splash water bottle is NOT plain water -> preserves Bottle=SPLASH and Potion=minecraft:water
        ItemStack splashWater = PotionUtils.setPotion(new ItemStack(Items.SPLASH_POTION), Potions.WATER);
        assertTrue(CreateFluidIngredients.isPotionBottle(splashWater));
        assertFalse(CreateFluidIngredients.isPlainWaterBottle(splashWater));
        CompoundTag splashTag = CreateFluidIngredients.potionFluidNbt(splashWater);
        assertNotNull(splashTag);
        assertEquals("minecraft:water", splashTag.getString("Potion"));
        assertEquals("SPLASH", splashTag.getString("Bottle"));

        ItemStack restoredSplash = CreateFluidIngredients.bottleFromPotionFluidNbt(splashTag);
        assertEquals(Items.SPLASH_POTION, restoredSplash.getItem());
        assertEquals(Potions.WATER, PotionUtils.getPotion(restoredSplash));

        // Lingering potion with custom effects preserves Potion + Bottle + CustomPotionEffects
        ItemStack lingeringCustom = PotionUtils.setPotion(
                new ItemStack(Items.LINGERING_POTION), Potions.STRONG_HEALING);
        PotionUtils.setCustomEffects(lingeringCustom,
                List.of(new MobEffectInstance(MobEffects.NIGHT_VISION, 600, 1)));
        CompoundTag lingeringTag = CreateFluidIngredients.potionFluidNbt(lingeringCustom);
        assertNotNull(lingeringTag);
        assertEquals("LINGERING", lingeringTag.getString("Bottle"));
        assertTrue(lingeringTag.contains("CustomPotionEffects"));

        ItemStack restoredLingering = CreateFluidIngredients.bottleFromPotionFluidNbt(lingeringTag);
        assertEquals(Items.LINGERING_POTION, restoredLingering.getItem());
        assertEquals(Potions.STRONG_HEALING, PotionUtils.getPotion(restoredLingering));
        assertEquals(1, PotionUtils.getCustomEffects(restoredLingering).size());
        assertEquals(MobEffects.NIGHT_VISION, PotionUtils.getCustomEffects(restoredLingering).get(0).getEffect());

        // Non-potion items are rejected
        assertFalse(CreateFluidIngredients.isPotionBottle(new ItemStack(Items.GLASS_BOTTLE)));
        assertFalse(CreateFluidIngredients.isPotionBottle(new ItemStack(Items.MILK_BUCKET)));
        assertTrue(CreateFluidIngredients.fluidFromPotionBottle(new ItemStack(Items.GLASS_BOTTLE)).isEmpty());
    }
}
