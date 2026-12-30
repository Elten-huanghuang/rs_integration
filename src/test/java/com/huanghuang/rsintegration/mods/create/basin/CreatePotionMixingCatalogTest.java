package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.content.kinetics.mixer.MixingRecipe;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.minecraft.core.RegistryAccess;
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
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

/**
 * Verifies {@code create:automatic_brewing} ({@link CreatePotionMixingCatalog}):
 * 250 mB bottle / 1000 mB brewing batch fluid accounting, plain water bottle vs
 * {@code create:potion} NBT ({@code Potion}/{@code Bottle}/{@code CustomPotionEffects}),
 * server-authoritative lookup, config gating, and fluid-to-fluid recipe handling.
 */
class CreatePotionMixingCatalogTest extends BootstrapTest {
    private static Item testFluidToken() {
        return InkFluidTestFixtures.tokenItem();
    }

    @AfterEach
    void tearDown() {
        CreatePotionMixingCatalog.setTestRecipes(null);
    }

    @Test
    void waterBottleMapsTo250MbAndBatchMapsTo1000MbVanillaWater() {
        ItemStack waterBottle = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        FluidStack single = CreatePotionMixingCatalog.bottleToFluid(waterBottle);
        assertEquals(Fluids.WATER, single.getFluid());
        assertEquals(250, single.getAmount());
        assertFalse(single.hasTag());

        FluidStack batch = CreatePotionMixingCatalog.bottleToBrewingBatchFluid(waterBottle);
        assertEquals(Fluids.WATER, batch.getFluid());
        assertEquals(1000, batch.getAmount());
        assertEquals(4, CreatePotionMixingCatalog.BOTTLES_PER_BATCH);
        assertFalse(batch.hasTag());
    }

    @Test
    void nonPlainPotionsPreservePotionBottleAndCustomPotionEffectsNbt() {
        ItemStack awkward = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.AWKWARD);
        CompoundTag awkwardTag = CreateFluidIngredients.potionFluidNbt(awkward);
        assertNotNull(awkwardTag);
        assertEquals("minecraft:awkward", awkwardTag.getString("Potion"));
        assertEquals("REGULAR", awkwardTag.getString("Bottle"));

        ItemStack splashWater = PotionUtils.setPotion(new ItemStack(Items.SPLASH_POTION), Potions.WATER);
        CompoundTag splashTag = CreateFluidIngredients.potionFluidNbt(splashWater);
        assertNotNull(splashTag);
        assertEquals("minecraft:water", splashTag.getString("Potion"));
        assertEquals("SPLASH", splashTag.getString("Bottle"));

        ItemStack lingeringCustom = PotionUtils.setPotion(
                new ItemStack(Items.LINGERING_POTION), Potions.STRONG_HEALING);
        PotionUtils.setCustomEffects(lingeringCustom,
                List.of(new MobEffectInstance(MobEffects.REGENERATION, 400, 1)));
        CompoundTag lingeringTag = CreateFluidIngredients.potionFluidNbt(lingeringCustom);
        assertNotNull(lingeringTag);
        assertEquals("LINGERING", lingeringTag.getString("Bottle"));
        assertTrue(lingeringTag.contains("CustomPotionEffects"));

        ItemStack restored = CreateFluidIngredients.bottleFromPotionFluidNbt(lingeringTag);
        assertEquals(Items.LINGERING_POTION, restored.getItem());
        assertEquals(Potions.STRONG_HEALING, PotionUtils.getPotion(restored));
        assertEquals(1, PotionUtils.getCustomEffects(restored).size());
        assertEquals(MobEffects.REGENERATION, PotionUtils.getCustomEffects(restored).get(0).getEffect());
    }

    @Test
    void serverCatalogResolvesPotionMixingByIdAndObeysConfigToggle() {
        // 1000 mB water + 1 nether_wart + HEATED -> 1000 mB awkward potion fluid
        CompoundTag awkwardNbt = new CompoundTag();
        awkwardNbt.putString("Potion", "minecraft:awkward");
        awkwardNbt.putString("Bottle", "REGULAR");
        FluidStack awkwardFluid1000 = new FluidStack(Fluids.WATER, 1000, awkwardNbt);

        ResourceLocation awkwardId = new ResourceLocation("create", "potion_mixing_vanilla_0");
        MixingRecipe awkwardRecipe = CreateBasinRecipesTest.mockMixing(
                awkwardId,
                List.of(Ingredient.of(Items.NETHER_WART)),
                List.of(FluidIngredient.fromFluid(Fluids.WATER, 1000)),
                List.of(),
                List.of(awkwardFluid1000),
                HeatCondition.HEATED);

        // 1000 mB awkward + 1 glistering_melon_slice + HEATED -> 1000 mB healing potion fluid
        CompoundTag healingNbt = new CompoundTag();
        healingNbt.putString("Potion", "minecraft:healing");
        healingNbt.putString("Bottle", "REGULAR");
        FluidStack healingFluid1000 = new FluidStack(Fluids.WATER, 1000, healingNbt);

        ResourceLocation healingId = new ResourceLocation("create", "potion_mixing_vanilla_1");
        MixingRecipe healingRecipe = CreateBasinRecipesTest.mockMixing(
                healingId,
                List.of(Ingredient.of(Items.GLISTERING_MELON_SLICE)),
                List.of(FluidIngredient.fromFluidStack(awkwardFluid1000)),
                List.of(),
                List.of(healingFluid1000),
                HeatCondition.HEATED);

        CreatePotionMixingCatalog.setTestRecipes(List.of(awkwardRecipe, healingRecipe));

        assertTrue(CreatePotionMixingCatalog.isPotionMixingId(awkwardId));
        assertTrue(CreatePotionMixingCatalog.isPotionMixingId(healingId));
        assertFalse(CreatePotionMixingCatalog.isPotionMixingId(new ResourceLocation("create", "mixing/brass_ingot")));

        // Server lookup returns exact authoritative recipes when enabled
        assertSame(awkwardRecipe, CreatePotionMixingCatalog.resolve(awkwardId, true));
        assertSame(healingRecipe, CreatePotionMixingCatalog.resolve(healingId, true));
        assertNull(CreatePotionMixingCatalog.resolve(new ResourceLocation("create", "potion_mixing_vanilla_999"), true));

        // Disabled by CRecipes.allowBrewingInMixer = false -> refuses lookup, listing, AND isPotionMixingId
        assertTrue(CreatePotionMixingCatalog.isPotionMixingId(awkwardId, true));
        assertFalse(CreatePotionMixingCatalog.isPotionMixingId(awkwardId, false));
        assertFalse(CreatePotionMixingCatalog.isPotionMixingId(healingId, false));
        assertNull(CreatePotionMixingCatalog.resolve(awkwardId, false));
        assertTrue(CreatePotionMixingCatalog.allRecipes(false).isEmpty());
        assertEquals(2, CreatePotionMixingCatalog.allRecipes(true).size());

        // 通过生产单参入口验证 CreateKineticSupport.allowBrewingInMixer() == false 的实时门控
        try (MockedStatic<CreateKineticSupport> kinetic = mockStatic(CreateKineticSupport.class)) {
            kinetic.when(CreateKineticSupport::allowBrewingInMixer).thenReturn(false);
            assertFalse(CreatePotionMixingCatalog.isPotionMixingId(awkwardId));
            assertFalse(CreatePotionMixingCatalog.isPotionMixingId(healingId));
            assertNull(CreatePotionMixingCatalog.resolve(null, awkwardId));
            assertTrue(CreatePotionMixingCatalog.allRecipes().isEmpty());
        }

        // Mixing handler extracts 1 item + 1000 mB tagged fluid input and 1000 mB tagged fluid output
        Item tokenItem = testFluidToken();
        CreateBasinRegistration.registerModTypes();
        ModType mixerType = ModType.byId(CreateModIds.ID_MIXER);
        CreateMixingRecipeHandler handler = new CreateMixingRecipeHandler(mixerType, tokenItem);

        assertTrue(handler.canHandle(healingRecipe));
        assertTrue(handler.hasFluidOutputs(healingRecipe));
        assertTrue(handler.supportsDeterministicProjection(healingRecipe));
        assertEquals(HeatCondition.HEATED, CreateBasinRecipes.requiredHeat(healingRecipe));

        List<IngredientSpec> specs = handler.getIngredients(healingRecipe);
        assertNotNull(specs);
        assertEquals(2, specs.size());
        assertEquals(1, specs.get(0).count());
        assertTrue(specs.get(0).ingredient().test(new ItemStack(Items.GLISTERING_MELON_SLICE)));
        assertEquals(1000, specs.get(1).count());

        // Input fluid spec enforces Potion=minecraft:awkward + Bottle=REGULAR NBT
        ItemStack matchingAwkwardToken = FluidTokenItem.token(tokenItem, awkwardFluid1000);
        ItemStack plainWaterToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 1000));
        assertTrue(IngredientMatcher.test(specs.get(1).ingredient(), matchingAwkwardToken));
        assertFalse(IngredientMatcher.test(specs.get(1).ingredient(), plainWaterToken));

        // Primary output is 1000 mB healing potion token preserving Potion + Bottle NBT
        ItemStack outputToken = handler.getResultItem(healingRecipe, RegistryAccess.EMPTY);
        assertTrue(FluidTokenItem.isToken(outputToken));
        FluidStack outFluid = FluidTokenItem.fluid(outputToken);
        assertEquals(1000, outFluid.getAmount());
        assertNotNull(outFluid.getTag());
        assertEquals("minecraft:healing", outFluid.getTag().getString("Potion"));
        assertEquals("REGULAR", outFluid.getTag().getString("Bottle"));
    }
}
