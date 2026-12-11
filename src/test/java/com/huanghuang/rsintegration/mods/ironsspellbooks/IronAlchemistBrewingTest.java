package com.huanghuang.rsintegration.mods.ironsspellbooks;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
import net.minecraftforge.fluids.capability.templates.FluidTank;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IronAlchemistBrewingTest extends BootstrapTest {
    @BeforeAll static void registerPotionFluid() { InkFluidTestFixtures.ink("potion", 250); }

    @Test void partialCatalogIsNotPublishedAndInvalidationRestartsWithNewRecipes() {
        IronAlchemistRecipeCatalog.invalidate();
        var env = RsiTestKit.mockEnv();
        Recipe<?> stale = mock(Recipe.class), current = mock(Recipe.class);
        doReturn(List.of(stale, stale)).when(env.recipes()).getRecipes();
        try (var tokens = mockStatic(FluidTokenItem.class, CALLS_REAL_METHODS)) {
            tokens.when(() -> FluidTokenItem.token(any(FluidStack.class)))
                    .thenAnswer(call -> token(call.getArgument(0)));
            var build = new IronAlchemistRecipeCatalog.IncrementalCatalog(env.level());
            var checks = new AtomicInteger();
            assertFalse(build.advance(() -> checks.getAndIncrement() >= 3));
            assertTrue(IronAlchemistRecipeCatalog.cachedRecipes().isEmpty());

            IronAlchemistRecipeCatalog.invalidate();
            doReturn(List.of(current)).when(env.recipes()).getRecipes();
            int slices = 0;
            do {
                checks.set(0);
                assertTrue(++slices < 1000);
                assertTrue(IronAlchemistRecipeCatalog.cachedRecipes().isEmpty());
            } while (!build.advance(() -> checks.getAndIncrement() >= 8));

            assertTrue(slices > 1);
            assertTrue(build.result().stream().anyMatch(IronSpellBooksRecipe::isBottling));
            assertSame(build.result(), IronAlchemistRecipeCatalog.allRecipes(env.level()));
            verify(env.recipes(), times(2)).getRecipes();
        } finally {
            IronAlchemistRecipeCatalog.invalidate();
        }
    }

    @Test void indexesNativePotionBrewingForRsAndKeepsBottlingSeparate() {
        var recipes = indexedRecipes(true);
        IronSpellBooksRecipe brew = findAwkwardBrew(recipes);
        var handler = new IronSpellBooksRecipeHandler();
        assertFalse(brew.isBottling());
        assertTrue(brew.isPotionBrewing());
        assertEquals(1000, handler.getIngredients(brew).get(0).count());
        assertEquals(1, handler.getIngredients(brew).get(1).count());
        assertEquals(1000, brew.getResultItem(RegistryAccess.EMPTY).getCount());
        assertTrue(IronAlchemistBatchDelegate.canPrepareBrew(new FluidTank(1000), brew));
        assertFalse(IronAlchemistBatchDelegate.canPrepareBrew(new FluidTank(750), brew));
        assertTrue(handler.hasDeterministicPrimaryOutput(brew));
        assertTrue(recipes.values().stream().anyMatch(r -> r.isBrewing()
                && r.inputIngredients().get(1).test(new ItemStack(Items.GUNPOWDER))
                && AlchemistPotionSupport.bottle(FluidTokenItem.fluid(r.getResultItem(RegistryAccess.EMPTY))).is(Items.SPLASH_POTION)));
        var disabled = indexedRecipes(false);
        assertFalse(disabled.values().stream().anyMatch(IronSpellBooksRecipe::isBrewing));
        assertTrue(disabled.values().stream().anyMatch(IronSpellBooksRecipe::isBottling));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 4, 5, 8})
    void planningBottledPotionsConsumesOneReagentPerFourBottles(int bottles) {
        var recipes = indexedRecipes(true);
        ItemStack awkwardBottle = awkwardBottle();
        IronSpellBooksRecipe brew = findAwkwardBrew(recipes);
        IronSpellBooksRecipe bottle = recipes.values().stream().filter(r -> r.isBottling()
                && ItemStack.isSameItemSameTags(r.getResultItem(RegistryAccess.EMPTY), awkwardBottle))
                .findFirst().orElseThrow();
        var handler = new IronSpellBooksRecipeHandler();
        ResourceLocation type = new ResourceLocation("irons_spellbooks", "alchemist_cauldron");
        var brewNode = ImmutableRecipeGraphProjector.projectRecipe(brew.getId(),
                handler.getResultItem(brew, RegistryAccess.EMPTY), handler.getIngredients(brew), "alchemist", type);
        var bottleNode = ImmutableRecipeGraphProjector.projectRecipe(bottle.getId(),
                handler.getResultItem(bottle, RegistryAccess.EMPTY), handler.getIngredients(bottle), "alchemist", type);
        assertNotNull(brewNode);
        assertNotNull(bottleNode);
        int batches = (bottles + 3) / 4;
        var stock = Map.of(
                ImmutableRecipeGraphProjector.material(brew.inputs().get(0), true), batches * 1000,
                ImmutableRecipeGraphProjector.material(new ItemStack(Items.NETHER_WART), true), batches,
                ImmutableRecipeGraphProjector.material(new ItemStack(Items.GLASS_BOTTLE), true), bottles);

        var plan = PureRecipePlanner.resolve(RsiTestKit.graph(brewNode, bottleNode), stock,
                List.of(new IngredientRef(List.of(bottleNode.output()), bottles)), 10);

        assertTrue(plan.feasible(), plan.toString());
        assertEquals(batches, plan.steps().stream().filter(s -> s.recipeId().equals(brew.getId()))
                .mapToLong(PureRecipePlanner.PlannedStep::batches).sum());
        assertEquals(bottles, plan.steps().stream().filter(s -> s.recipeId().equals(bottle.getId()))
                .mapToLong(PureRecipePlanner.PlannedStep::batches).sum());
        assertEquals((batches * 4L - bottles) * 250L, plan.remaining().getOrDefault(brewNode.output(), 0L));
        assertEquals(250, handler.getIngredients(bottle).get(0).count());
        assertEquals(1, handler.getIngredients(bottle).get(1).count());
    }

    @Test void brewIngredientRetainsFluidNbtAndNative1000To250Ratio() {
        FluidStack input = potionFluid("REGULAR", 1000);
        FluidStack output = InkFluidTestFixtures.ink("greater_healing_elixir", 250);
        Ingredient shard = Ingredient.of(Items.AMETHYST_SHARD);
        ItemStack bottle = new ItemStack(Items.GLASS_BOTTLE);
        IronSpellBooksRecipe recipe = IronSpellBooksRecipe.brewRecipe(new ResourceLocation("test", "brew"),
                token(input), shard, List.of(token(output), bottle));
        var handler = new IronSpellBooksRecipeHandler();
        var specs = handler.getIngredients(recipe);
        assertEquals(1000, specs.get(0).count());
        assertEquals(1, specs.get(1).count());
        assertTrue(specs.get(0).ingredient().test(token(input)));
        assertFalse(specs.get(0).ingredient().test(token(potionFluid("SPLASH", 250))));
        assertEquals(250, recipe.getResultItem(RegistryAccess.EMPTY).getCount());
        assertFalse(recipe.isPotionBrewing());
        assertEquals(1, handler.getSecondaryOutputs(recipe, RegistryAccess.EMPTY).size());
        assertSame(recipe, IronAlchemistRecipeCatalog.find(shard, input, List.of(output), bottle,
                new ItemStack(Items.AMETHYST_SHARD), List.of(recipe)));
        FluidStack singleBottle = input.copy();
        singleBottle.setAmount(250);
        assertNull(IronAlchemistRecipeCatalog.find(shard, singleBottle, List.of(output), bottle,
                new ItemStack(Items.AMETHYST_SHARD), List.of(recipe)));
    }

    @Test void existingWaterMovesToRsBeforePreparingBrewAndRetainsNbt() {
        FluidStack water = water(750);
        water.getOrCreateTag().putString("custom", "old-fluid");
        FluidTank tank = tankOf(water);
        CraftStorageEndpoint endpoint = endpoint();
        ServerPlayer player = mock(ServerPlayer.class);
        assertTrue(IronAlchemistBatchDelegate.emptyTank(tank, endpoint, player, IronAlchemistBrewingTest::token));
        assertTrue(tank.isEmpty());
        verify(endpoint).insert(eq(player), argThat(s -> FluidTokenItem.fluid(s).isFluidStackIdentical(water)), eq(false));
        IronSpellBooksRecipe recipe = IronSpellBooksRecipe.brewRecipe(new ResourceLocation("test", "brew"),
                token(water(250)), Ingredient.of(Items.NETHER_WART), List.of(token(awkwardFluid())));
        assertTrue(IronAlchemistBatchDelegate.canPrepareBrew(tank, recipe));
    }

    @Test void nativeTaggedWaterDisplayMatchesPlainWaterBrewingInput() {
        FluidStack display = InkFluidTestFixtures.ink("potion", 250);
        display.getOrCreateTag().putString("Potion", "minecraft:water");
        display.getOrCreateTag().putString("irons_spellbooks:bottle_type", "REGULAR");
        FluidStack output = awkwardFluid();
        Ingredient wart = Ingredient.of(Items.NETHER_WART);
        IronSpellBooksRecipe recipe = IronSpellBooksRecipe.potionBrewRecipe(
                new ResourceLocation("test", "water_brew"), token(water(250)), wart, token(output));

        assertSame(recipe, IronAlchemistRecipeCatalog.find(wart, display, List.of(output), ItemStack.EMPTY,
                new ItemStack(Items.NETHER_WART), List.of(recipe)));
        assertNull(IronAlchemistRecipeCatalog.find(wart, display, List.of(output), ItemStack.EMPTY,
                new ItemStack(Items.GUNPOWDER), List.of(recipe)));
        FluidStack wrongAmount = output.copy();
        wrongAmount.setAmount(500);
        assertNull(IronAlchemistRecipeCatalog.find(wart, display, List.of(wrongAmount), ItemStack.EMPTY,
                new ItemStack(Items.NETHER_WART), List.of(recipe)));
        FluidStack fullOutput = output.copy();
        fullOutput.setAmount(1000);
        assertSame(recipe, IronAlchemistRecipeCatalog.find(wart, water(1000), List.of(fullOutput), ItemStack.EMPTY,
                new ItemStack(Items.NETHER_WART), List.of(recipe)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"REGULAR", "SPLASH", "LINGERING"})
    void nativeSingleBottlePreviewResolvesFullBatchAndPreservesPotionNbt(String bottleType) {
        ItemStack inputBottle = PotionUtils.setPotion(AlchemistPotionSupportTest.potion(bottleType), Potions.HEALING);
        ItemStack outputBottle = PotionUtils.setPotion(inputBottle.copy(), Potions.STRONG_HEALING);
        FluidStack input = AlchemistPotionSupport.fluid(inputBottle);
        FluidStack output = AlchemistPotionSupport.fluid(outputBottle);
        Ingredient reagent = Ingredient.of(Items.GLOWSTONE_DUST);
        IronSpellBooksRecipe recipe = IronSpellBooksRecipe.potionBrewRecipe(
                new ResourceLocation("test", "potion_brew"), token(input), reagent, token(output));

        assertSame(recipe, IronAlchemistRecipeCatalog.find(reagent, input, List.of(output), ItemStack.EMPTY,
                new ItemStack(Items.GLOWSTONE_DUST), List.of(recipe)));
        assertEquals(1000, recipe.inputs().get(0).getCount());
        assertEquals(1000, recipe.getResultItem(RegistryAccess.EMPTY).getCount());
        assertTrue(ItemStack.isSameItemSameTags(inputBottle, AlchemistPotionSupport.bottle(FluidTokenItem.fluid(recipe.inputs().get(0)))));
        assertTrue(ItemStack.isSameItemSameTags(outputBottle, AlchemistPotionSupport.bottle(FluidTokenItem.fluid(recipe.getResultItem(RegistryAccess.EMPTY)))));
        assertNull(IronAlchemistRecipeCatalog.find(reagent, input, List.of(input), ItemStack.EMPTY,
                new ItemStack(Items.GLOWSTONE_DUST), List.of(recipe)));
    }

    @Test void fullRsDoesNotDrainOldFluidAndPartialRealInsertReturnsRemainder() {
        FluidTank tank = tankOf(water(750));
        CraftStorageEndpoint endpoint = endpoint();
        ServerPlayer player = mock(ServerPlayer.class);
        when(endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), eq(true))).thenAnswer(call ->
                insertResult(true, call.getArgument(1), ((ItemStack) call.getArgument(1)).copy()));
        assertFalse(IronAlchemistBatchDelegate.emptyTank(tank, endpoint, player, IronAlchemistBrewingTest::token));
        assertEquals(750, tank.getFluidAmount());
        verify(endpoint, never()).insert(any(ServerPlayer.class), any(ItemStack.class), eq(false));

        endpoint = endpoint();
        when(endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), eq(false))).thenAnswer(call ->
                insertResult(false, call.getArgument(1), ((ItemStack) call.getArgument(1)).copyWithCount(500)));
        assertFalse(IronAlchemistBatchDelegate.emptyTank(tank, endpoint, player, IronAlchemistBrewingTest::token));
        assertEquals(500, tank.getFluidAmount());
    }

    @Test void actualBrewOutputMustMatchAllFluidAmountsTagsAndByproducts() {
        FluidStack output = potionFluid("REGULAR", 250);
        FluidTank tank = tankOf(output);
        SimpleContainer inventory = new SimpleContainer(new ItemStack(Items.GLASS_BOTTLE));
        List<ItemStack> outputs = List.of(token(output), new ItemStack(Items.GLASS_BOTTLE));
        assertTrue(IronAlchemistBatchDelegate.matchesBrewOutputs(tank, inventory, outputs));
        assertFalse(IronAlchemistBatchDelegate.matchesBrewOutputs(tank, new SimpleContainer(1), outputs));
        tank.fill(output, FluidAction.EXECUTE);
        assertFalse(IronAlchemistBatchDelegate.matchesBrewOutputs(tank, inventory, outputs));
    }

    @Test void allOldFluidsReachRsWhenDrainingCompactsTankSlots() {
        FluidStack water = water(500), potion = potionFluid("LINGERING", 250);
        IFluidHandler tank = compactingTank(water, potion);
        CraftStorageEndpoint endpoint = endpoint();
        ServerPlayer player = mock(ServerPlayer.class);

        assertTrue(IronAlchemistBatchDelegate.emptyTank(tank, endpoint, player, IronAlchemistBrewingTest::token));

        for (int slot = 0; slot < tank.getTanks(); slot++) assertTrue(tank.getFluidInTank(slot).isEmpty());
        verify(endpoint).insert(eq(player), argThat(s -> FluidTokenItem.fluid(s).isFluidStackIdentical(water)), eq(false));
        verify(endpoint).insert(eq(player), argThat(s -> FluidTokenItem.fluid(s).isFluidStackIdentical(potion)), eq(false));
    }

    @Test void sharedRsCapacityReturnsSecondFluidRemainderWithoutLosingResources() {
        FluidStack water = water(500), potion = potionFluid("SPLASH", 500);
        IFluidHandler tank = compactingTank(water, potion);
        CraftStorageEndpoint endpoint = endpoint();
        AtomicInteger remainingCapacity = new AtomicInteger(750);
        when(endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), eq(false))).thenAnswer(call -> {
            ItemStack stack = call.getArgument(1);
            int inserted = Math.min(remainingCapacity.get(), stack.getCount());
            remainingCapacity.addAndGet(-inserted);
            return insertResult(false, stack, stack.copyWithCount(stack.getCount() - inserted));
        });

        assertFalse(IronAlchemistBatchDelegate.emptyTank(tank, endpoint, mock(ServerPlayer.class), IronAlchemistBrewingTest::token));

        assertEquals(0, remainingCapacity.get());
        FluidStack returned = potion.copy();
        returned.setAmount(250);
        assertTrue(tank.getFluidInTank(0).isFluidStackIdentical(returned));
        assertTrue(tank.getFluidInTank(1).isEmpty());
    }

    @Test void rejectedSharedStartStillReportsAllCommittedInputsForRefund() {
        IronAlchemistBatchDelegate delegate = new IronAlchemistBatchDelegate();
        ServerPlayer player = mock(ServerPlayer.class);
        List<ItemStack> materials = List.of(token(water(250)), new ItemStack(Items.NETHER_WART));

        assertFalse(delegate.startPreparedOperation(player, materials, mock(ExtractionLedger.class)));
        delegate.clearMachineState(null, player);

        assertEquals(materials.size(), delegate.failureRecoveredInputs().size());
        for (int i = 0; i < materials.size(); i++) {
            assertTrue(ItemStack.matches(materials.get(i), delegate.failureRecoveredInputs().get(i)));
        }
    }

    @Test void failedInjectionRefundsOnlyFluidActuallyOutsideTheCauldron() {
        FluidStack input = water(1000);
        FluidTank tank = spy(new FluidTank(1000));
        doAnswer(call -> {
            FluidStack limited = ((FluidStack) call.getArgument(0)).copy();
            limited.setAmount(600);
            tank.setFluid(limited);
            return 600;
        }).when(tank).fill(any(FluidStack.class), eq(FluidAction.EXECUTE));
        doAnswer(call -> tank.drain(200, FluidAction.EXECUTE))
                .when(tank).drain(any(FluidStack.class), eq(FluidAction.EXECUTE));

        var prepared = IronAlchemistBatchDelegate.fillBrewInput(tank, input);

        assertFalse(prepared.ready());
        assertEquals(600, prepared.refundable().getAmount());
        assertEquals(400, tank.getFluidAmount());
        assertEquals(input.getAmount(), prepared.refundable().getAmount() + tank.getFluidAmount());
    }

    @Test void collectingMultipleFluidsRestoresEarlierOutputWhenLaterCollectionFails() {
        FluidStack water = water(500), potion = potionFluid("SPLASH", 250);
        IFluidHandler tank = compactingTank(water, potion);
        SimpleContainer container = new SimpleContainer(new ItemStack(Items.GLASS_BOTTLE));
        List<ItemStack> outputs = List.of(token(water), token(potion), new ItemStack(Items.GLASS_BOTTLE));
        CraftStorageEndpoint endpoint = endpoint();
        AtomicInteger potionChecks = new AtomicInteger();
        when(endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), eq(true))).thenAnswer(call -> {
            ItemStack stack = call.getArgument(1);
            boolean reject = FluidTokenItem.fluid(stack).isFluidEqual(potion) && potionChecks.incrementAndGet() > 1;
            return insertResult(true, stack, reject ? stack.copy() : ItemStack.EMPTY);
        });

        assertTrue(IronAlchemistBatchDelegate.collectBrewOutputs(tank, container, endpoint,
                mock(ServerPlayer.class), outputs).isEmpty());
        assertTrue(IronAlchemistBatchDelegate.matchesBrewOutputs(tank, container, outputs));
        assertTrue(container.getItem(0).is(Items.GLASS_BOTTLE));
        verify(endpoint, never()).insert(any(ServerPlayer.class), any(ItemStack.class), eq(false));
    }

    private static ItemStack token(FluidStack fluid) { return FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), fluid); }
    private static FluidStack water(int mb) { return new FluidStack(Fluids.WATER, mb); }
    private static ItemStack awkwardBottle() { return PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.AWKWARD); }
    private static FluidStack awkwardFluid() { return AlchemistPotionSupport.fluid(awkwardBottle()); }

    private static FluidStack potionFluid(String type, int amount) {
        FluidStack fluid = AlchemistPotionSupport.fluid(AlchemistPotionSupportTest.potion(type));
        fluid.setAmount(amount);
        return fluid;
    }

    private static FluidTank tankOf(FluidStack fluid) {
        FluidTank tank = new FluidTank(1000);
        tank.fill(fluid, FluidAction.EXECUTE);
        return tank;
    }

    private static Map<ResourceLocation, IronSpellBooksRecipe> indexedRecipes(boolean brewing) {
        var recipes = new LinkedHashMap<ResourceLocation, IronSpellBooksRecipe>();
        IronAlchemistRecipeCatalog.indexPotionRecipes(recipes, IronAlchemistBrewingTest::token, brewing);
        return recipes;
    }

    private static IronSpellBooksRecipe findAwkwardBrew(Map<ResourceLocation, IronSpellBooksRecipe> recipes) {
        FluidStack awkward = awkwardFluid();
        return recipes.values().stream().filter(r -> r.isBrewing()
                && r.inputIngredients().get(1).test(new ItemStack(Items.NETHER_WART))
                && FluidTokenItem.fluid(r.inputs().get(0)).getFluid() == Fluids.WATER
                && FluidTokenItem.fluid(r.getResultItem(RegistryAccess.EMPTY)).isFluidEqual(awkward))
                .findFirst().orElseThrow();
    }

    private static StorageOperationResult insertResult(boolean simulate, ItemStack stack, ItemStack remainder) {
        return StorageOperationResult.inserted(
                simulate ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM, stack, remainder);
    }

    private static IFluidHandler compactingTank(FluidStack... fluids) {
        List<FluidTank> slots = new ArrayList<>();
        for (FluidStack f : fluids) slots.add(tankOf(f));
        IFluidHandler tank = mock(IFluidHandler.class);
        when(tank.getTanks()).thenReturn(4);
        when(tank.getTankCapacity(anyInt())).thenReturn(1000);
        when(tank.getFluidInTank(anyInt())).thenAnswer(c -> {
            int i = c.getArgument(0);
            return i < slots.size() ? slots.get(i).getFluid().copy() : FluidStack.EMPTY;
        });
        when(tank.drain(any(FluidStack.class), any(FluidAction.class))).thenAnswer(c -> {
            FluidStack req = c.getArgument(0);
            FluidAction act = c.getArgument(1);
            for (FluidTank slot : List.copyOf(slots)) {
                FluidStack drained = slot.drain(req, act);
                if (drained.isEmpty()) continue;
                if (act.execute() && slot.isEmpty()) slots.remove(slot);
                return drained;
            }
            return FluidStack.EMPTY;
        });
        when(tank.fill(any(FluidStack.class), any(FluidAction.class))).thenAnswer(c -> {
            FluidTank slot = new FluidTank(1000);
            int filled = slot.fill(c.getArgument(0), c.getArgument(1));
            if (!slot.isEmpty()) slots.add(slot);
            return filled;
        });
        return tank;
    }

    private static CraftStorageEndpoint endpoint() {
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class, RETURNS_DEEP_STUBS);
        when(endpoint.session().reference()).thenReturn(new StorageReference(new StorageBackendId("refinedstorage"), "test"));
        when(endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), anyBoolean()))
                .thenAnswer(call -> insertResult(call.getArgument(2), call.getArgument(1), ItemStack.EMPTY));
        return endpoint;
    }
}
