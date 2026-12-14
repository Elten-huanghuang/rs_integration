package com.huanghuang.rsintegration.feature.deepaether;

import com.huanghuang.rsintegration.client.recipe.screen.AltarCraftButtons;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.HandlerVirtualExchangeBatchDelegate;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.feature.resonance.bridge.ClientDiskData;
import com.huanghuang.rsintegration.mods.lychee.LycheeVirtualCatalysts;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class DeepAetherPoisonRecipeHandlerTest extends BootstrapTest {
    private final DeepAetherPoisonRecipeHandler handler = new DeepAetherPoisonRecipeHandler();

    @BeforeAll
    static void registerTypes() {
        DeepAetherRSModule.INSTANCE.registerModType();
    }

    @AfterEach
    void clearClientState() {
        ClientDiskData.clear();
    }

    @Test
    void nativePoisonCategoryUsesVirtualLedgerExecution() {
        ModType type = handler.modType();

        assertTrue(type.isVirtual());
        assertSame(type, ModType.findByRecipeClass(DeepAetherPoisonRecipeHandler.RECIPE_CLASS));
        assertEquals(type.id(), ModType.filterForJeiUid("deep_aether:poison_recipe"));
        assertInstanceOf(HandlerVirtualExchangeBatchDelegate.class,
                BatchDelegateRegistry.createDelegate(type));
        assertTrue(handler.instantRecipePolicy(mock(Recipe.class)).ledgerTransaction());
        assertFalse(handler.canHandle(mock(Recipe.class)));
    }

    @Test
    void readsPublicResultWhenStandardResultIsEmptyAndReturnsAnIndependentCopy() {
        Recipe<?> recipe = mock(Recipe.class, withSettings().extraInterfaces(PoisonResult.class));
        ItemStack result = new ItemStack(Items.PUMPKIN, 3);
        result.getOrCreateTag().putString("conversion", "poison");
        when(recipe.getResultItem(RegistryAccess.EMPTY)).thenReturn(ItemStack.EMPTY);
        when(((PoisonResult) recipe).getResult()).thenReturn(result);

        ItemStack actual = handler.getResultItem(recipe, RegistryAccess.EMPTY);

        assertTrue(ItemStack.matches(result, actual));
        assertNotSame(result, actual);
        actual.setCount(1);
        actual.getOrCreateTag().putString("conversion", "changed");
        assertEquals(3, result.getCount());
        assertEquals("poison", result.getTag().getString("conversion"));
    }

    @Test
    void costsContainOnlyConvertedItemsWithoutConsumingOrReturningThePoisonBucket() {
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getIngredients()).thenReturn(NonNullList.of(
                Ingredient.EMPTY, Ingredient.EMPTY, Ingredient.of(Items.MELON)));

        List<IngredientSpec> costs = handler.getIngredients(recipe);

        assertTrue(handler.preferHandlerIngredients());
        assertEquals(1, costs.size());
        assertEquals(1, costs.get(0).count());
        assertEquals(DemandRole.CONSUMED, costs.get(0).role());
        assertTrue(costs.get(0).ingredient().test(new ItemStack(Items.MELON)));
        assertFalse(costs.get(0).ingredient().test(new ItemStack(Items.BUCKET)));
        assertTrue(handler.getSecondaryOutputs(recipe, RegistryAccess.EMPTY).isEmpty());
        when(recipe.getIngredients()).thenReturn(NonNullList.create());
        assertNull(handler.getIngredients(recipe));
    }

    @Test
    void planningRechecksTheSharedPoisonCatalystWhenTheBucketIsRemoved() {
        Recipe<?> recipe = mock(Recipe.class);
        ServerPlayer player = mock(ServerPlayer.class);
        assertFalse(handler.isAvailableForPlanning(recipe, null));

        try (var catalysts = mockStatic(LycheeVirtualCatalysts.class)) {
            catalysts.when(() -> LycheeVirtualCatalysts.hasCatalyst(
                    player, LycheeVirtualCatalysts.DEEP_AETHER_POISON_BUCKET))
                    .thenReturn(true, false);
            assertTrue(handler.isAvailableForPlanning(recipe, player));
            assertFalse(handler.isAvailableForPlanning(recipe, player));
        }
    }

    @Test
    void greenAndBlueSquashButtonsFollowPoisonPresenceAndIgnoreStaleSync() {
        List<ResourceLocation> recipes = List.of(
                new ResourceLocation("deep_aether", "purple_squash_from_green_squash"),
                new ResourceLocation("deep_aether", "purple_squash_from_blue_squash"));
        ModType type = handler.modType();
        for (ResourceLocation recipe : recipes) {
            assertFalse(AltarCraftButtons.isVisible(recipe, type));
        }
        ClientDiskData.apply(0, LycheeVirtualCatalysts.HOT_SPRING_BUCKET, 0, 1L);
        assertFalse(AltarCraftButtons.isVisible(recipes.get(0), type));
        ClientDiskData.apply(0, LycheeVirtualCatalysts.DEEP_AETHER_POISON_BUCKET, 0, 2L);
        for (ResourceLocation recipe : recipes) {
            assertTrue(AltarCraftButtons.isVisible(recipe, type));
        }
        ClientDiskData.apply(0, 0, 0, 3L);
        ClientDiskData.apply(0, LycheeVirtualCatalysts.DEEP_AETHER_POISON_BUCKET, 0, 2L);
        for (ResourceLocation recipe : recipes) {
            assertFalse(AltarCraftButtons.isVisible(recipe, type));
        }
    }

    public interface PoisonResult {
        ItemStack getResult();
    }
}
