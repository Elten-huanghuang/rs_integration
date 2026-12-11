package com.huanghuang.rsintegration.mods.malum;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.service.NativeItemOutput;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.reflection.probes.MalumReflection;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.Reflect;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class ModsMalumConsolidatedTest {
    @Nested
    class MalumRecipeHandlerFocusingInputTest extends BootstrapTest {

        @Test
        void selectedFocusingRecipeReservesToolsForAcceleratedWear() {
            var handler = new MalumRecipeHandler();
            var recipe = new SpiritFocusingRecipe();
            var tool = new ScaledIngredientSpec(Ingredient.of(Items.IRON_PICKAXE), 1, InputConsumption.durability(1));
            var spirit = new ScaledIngredientSpec(Ingredient.of(Items.GLOWSTONE_DUST), 2, InputConsumption.consumed());
            assertTrue(handler.usesFrozenTerminalPrefix(recipe));
            var inputs = handler.getScaledTerminalIngredients(recipe, List.of(tool, spirit));
            assertEquals(InputConsumption.durability(2), inputs.get(0).consumption());
            assertEquals(spirit, inputs.get(1));
        }

        @Test
        void durabilityBearingInputIsAPerOperationReplacement() {
            Ingredient input = Ingredient.of(Items.IRON_PICKAXE);
            InputConsumption consumption = MalumRecipeHandler.focusingInputConsumption(
                    new FakeFocusingRecipe(60_000), input);

            assertEquals(DemandRole.DURABILITY, consumption.demandRole());
            assertEquals(2,
                    RecipeConsumption.requiredCount(new IngredientSpec(input, 1, consumption), 2));
        }

        @Test
        void zeroCostToolRemainsReusable() {
            assertEquals(DemandRole.CATALYST,
                    MalumRecipeHandler.focusingInputRole(
                            new FakeFocusingRecipe(0), Ingredient.of(Items.IRON_PICKAXE)));
        }

        @Test
        void threeUseToolNeedsOnlyOneDurabilityItemForThreeOperations() {
            Ingredient input = Ingredient.of(Items.IRON_PICKAXE);
            int maxDamage = input.getItems()[0].getMaxDamage();
            InputConsumption consumption = MalumRecipeHandler.focusingInputConsumption(
                    new FakeFocusingRecipe(Math.max(1, maxDamage / 3)), input);

            assertEquals(DemandRole.DURABILITY, consumption.demandRole());
            assertEquals(1,
                    RecipeConsumption.requiredCount(new IngredientSpec(input, 1, consumption), 3));
        }

        @Test
        void positiveCostDoesNotConsumeAnUndamageableInput() {
            assertEquals(DemandRole.CATALYST,
                    MalumRecipeHandler.focusingInputRole(
                            new FakeFocusingRecipe(60_000), Ingredient.of(Items.IRON_INGOT)));
        }

        private static final class FakeFocusingRecipe {
            private final int durabilityCost;

            private FakeFocusingRecipe(int durabilityCost) {
                this.durabilityCost = durabilityCost;
            }
        }

        private static final class SpiritFocusingRecipe extends ShapelessRecipe {
            private SpiritFocusingRecipe() {
                super(new ResourceLocation("test", "crucible"), "", CraftingBookCategory.MISC,
                        new ItemStack(Items.AMETHYST_SHARD), NonNullList.create());
            }
        }
    }

    @Nested
    class MalumRunicWorkbenchOutputTest extends BootstrapTest {
        private final MalumRunicWorkbenchBatchDelegate delegate = new MalumRunicWorkbenchBatchDelegate();
        private final ServerLevel level = mock(ServerLevel.class);

        @Test
        void missingSlotOutputDoesNotFallBackToGroundOrArmWorldCapture() {
            when(level.isLoaded(BlockPos.ZERO)).thenReturn(true);
            Reflect.setField(delegate, "myLevel", level);
            Reflect.setField(delegate, "myPos", BlockPos.ZERO);
            Reflect.setField(delegate, "expectedOutput", new ItemStack(Items.INK_SAC));

            assertNull(delegate.getExpectedOutput());
            assertTrue(delegate.outputSource().collectFinal(null).stacks().isEmpty());
            verify(level, never()).getEntitiesOfClass(eq(ItemEntity.class), any(AABB.class), any());
        }

        @Test
        void collectsSlotOutputWithItsActualNbt() {
            BlockEntity workbench = mock(BlockEntity.class);
            ItemStackHandler slots = new ItemStackHandler(1);
            ItemStack actual = new ItemStack(Items.INK_SAC, 2);
            actual.getOrCreateTag().putString("variant", "native");
            slots.setStackInSlot(0, actual);
            when(workbench.getCapability(ForgeCapabilities.ITEM_HANDLER, null))
                    .thenReturn(LazyOptional.of(() -> slots));
            when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(workbench);
            Reflect.setField(delegate, "myLevel", level);
            Reflect.setField(delegate, "myPos", BlockPos.ZERO);
            Reflect.setField(delegate, "itemHandler", slots);

            Class<?> previous = MalumReflection.runicWorkbenchBEClass;
            MalumReflection.runicWorkbenchBEClass = BlockEntity.class;
            try {
                var stacks = delegate.outputSource().collectFinal(null).stacks();

                assertEquals(1, stacks.size());
                assertEquals(2, stacks.get(0).getCount());
                assertTrue(ItemStack.isSameItemSameTags(actual, stacks.get(0)));
                assertTrue(slots.getStackInSlot(0).isEmpty());
            } finally {
                MalumReflection.runicWorkbenchBEClass = previous;
            }
        }
    }

    @Nested
    class MalumSpiritCrucibleCatalystSemanticsTest {

        @Test
        void durabilityCatalystStaysInstalledWhileItStillMatches() {
            Ingredient input = Ingredient.of(Items.IRON_PICKAXE);
            List<IngredientSpec> specs = List.of(new IngredientSpec(
                    input, 1, InputConsumption.durability(1)));
            ItemStack worn = new ItemStack(Items.IRON_PICKAXE);
            worn.setDamageValue(1);

            assertTrue(MalumSpiritCrucibleBatchDelegate.hasReusableCatalystInput(specs));
            assertTrue(MalumSpiritCrucibleBatchDelegate.matchesCatalystInput(specs, worn));
            assertTrue(MalumSpiritCrucibleBatchDelegate.keepsCatalystInSlot(specs, worn));
        }

        @Test
        void brokenOrConsumedCatalystIsNotKeptInTheSlot() {
            List<IngredientSpec> consumed = List.of(new IngredientSpec(
                    Ingredient.of(Items.IRON_INGOT), 1,
                    InputConsumption.consumed()));

            assertFalse(MalumSpiritCrucibleBatchDelegate.hasReusableCatalystInput(consumed));
            assertFalse(MalumSpiritCrucibleBatchDelegate.matchesCatalystInput(
                    consumed, new ItemStack(Items.IRON_PICKAXE)));
            assertFalse(MalumSpiritCrucibleBatchDelegate.keepsCatalystInSlot(
                    consumed, new ItemStack(Items.IRON_INGOT)));
        }
    }

    @Nested
    class MalumSpiritCrucibleNativeOutputTest extends BootstrapTest {
        @Test
        void bonusOutputDoesNotCompleteBatchAndCancellationKeepsReceivedStacks() throws Exception {
            var delegate = new MalumSpiritCrucibleBatchDelegate();
            Recipe<?> recipe = mock(Recipe.class);
            Recipe<?> other = mock(Recipe.class);
            when(recipe.getId()).thenReturn(new ResourceLocation("test", "expected"));
            when(other.getId()).thenReturn(new ResourceLocation("test", "other"));
            set(delegate, "recipe", recipe);
            set(delegate, "expectedOutput", new ItemStack(Items.DIAMOND));
            set(delegate, "bufferedOperations", 2);
            var machine = mock(BlockEntity.class);
            set(delegate, "crucibleBE", machine);
            set(delegate, "craftStarted", true);
            ItemStack actual = new ItemStack(Items.DIAMOND);
            actual.getOrCreateTag().putString("runtime", "preserve");

            try (var session = TaskOutputReception.open()) {
                var lifecycle = new OperationLifecycle(delegate, session);
                delegate.bindProduction(session.writer());
                var outlet = new Outlet();
                delegate.armOutput(outlet);
                assertFalse(outlet.rsi$receiveNativeOutput(other, actual, true));
                assertFalse(outlet.rsi$receiveNativeOutput(recipe, actual, false));
                assertTrue(outlet.rsi$receiveNativeOutput(recipe, actual, true));
                assertTrue(outlet.rsi$receiveNativeOutput(recipe, actual, false));
                assertFalse(delegate.isMachineCraftFinished(null, machine));

                assertTrue(outlet.rsi$receiveNativeOutput(recipe, actual, true));
                assertTrue(outlet.rsi$receiveNativeOutput(recipe, actual, false));
                assertTrue(delegate.isMachineCraftFinished(null, machine));
                assertFalse(outlet.rsi$receiveNativeOutput(recipe, actual, true));
                assertFalse(outlet.rsi$receiveNativeOutput(recipe, actual, false));

                List<ItemStack> recovered = lifecycle.retireHolding();
                assertEquals(1, recovered.size());
                assertEquals(4, recovered.get(0).getCount());
                assertEquals(actual.getTag(), recovered.get(0).getTag());
                assertTrue(lifecycle.retireHolding().isEmpty());
                assertFalse(outlet.rsi$receiveNativeOutput(recipe, actual, true));
                delegate.releasePreparationResources();
                assertNull(outlet.rsi$getOutputReceiver());
            }
        }

        @Test
        void cancellationRecoversOnlyRemainingTaskSpirits() throws Exception {
            var delegate = new MalumSpiritCrucibleBatchDelegate();
            var machine = mock(BlockEntity.class);
            var spirits = new ItemStackHandler(4);
            var catalyst = new ItemStackHandler(1);
            set(delegate, "crucibleBE", machine);
            set(delegate, "invSpirits", spirits);
            set(delegate, "invCatalyst", catalyst);
            Field shared = delegate.getClass().getSuperclass().getDeclaredField("usingSharedLedger");
            shared.setAccessible(true);
            shared.setBoolean(delegate, true);

            delegate.installInputs(List.of(new ItemStack(Items.QUARTZ, 4),
                    new ItemStack(Items.AMETHYST_SHARD)), ItemStack.EMPTY);
            spirits.getStackInSlot(0).shrink(2);
            var replacement = new ItemStack(Items.AMETHYST_SHARD);
            spirits.setStackInSlot(1, replacement);
            delegate.clearMachineState(machine, null);

            var recovered = delegate.failureRecoveredInputs();
            assertEquals(1, recovered.size());
            assertTrue(recovered.get(0).is(Items.QUARTZ));
            assertEquals(2, recovered.get(0).getCount());
            assertSame(replacement, spirits.getStackInSlot(1));
        }

        private static void set(Object target, String name, Object value) throws Exception {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        }

        private static class Outlet implements NativeItemOutput {
            private Receiver receiver;
            @Override public Receiver rsi$getOutputReceiver() { return receiver; }
            @Override public void rsi$setOutputReceiver(Receiver receiver) { this.receiver = receiver; }
        }
    }

    @Nested
    class MalumSpiritCrucibleSpiritReturnTest extends BootstrapTest {

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void bonusOutputReturnsOnlyTheRemainingSpiritsOnce(boolean sharedLedger) throws Exception {
            MalumSpiritCrucibleBatchDelegate delegate = delegate();
            ItemStackHandler spirits = new ItemStackHandler(4);
            ItemStack first = new ItemStack(Items.AMETHYST_SHARD, 3);
            first.getOrCreateTag().putString("spirit", "earthen");
            ItemStack second = new ItemStack(Items.QUARTZ, 6);
            second.getOrCreateTag().putString("spirit", "arcane");
            spirits.setStackInSlot(0, first.copy());
            spirits.setStackInSlot(2, second.copy());
            set(delegate, "invSpirits", spirits);
            setSharedLedger(delegate, sharedLedger);
            set(delegate, "bufferedOperations", 8);
            ServerPlayer player = mock(ServerPlayer.class);
            List<ItemStack> returned = new ArrayList<>();
            CraftStorageEndpoint endpoint = acceptingEndpoint(player, returned);
            delegate.setStorageEndpoint(endpoint);

            delegate.machineOperation().cleanup(player);
            delegate.machineOperation().cleanup(player);
            delegate.releaseReusableMaterials(player);

            assertEquals(2, returned.size());
            assertEquals(3, returned.get(0).getCount());
            assertEquals(6, returned.get(1).getCount());
            assertTrue(ItemStack.isSameItemSameTags(first, returned.get(0)));
            assertTrue(ItemStack.isSameItemSameTags(second, returned.get(1)));
            for (int slot = 0; slot < spirits.getSlots(); slot++) {
                assertTrue(spirits.getStackInSlot(slot).isEmpty());
            }
        }

        @Test
        void offlineCleanupKeepsSpiritsAndCanRetryWithTheOriginalEndpoint() throws Exception {
            MalumSpiritCrucibleBatchDelegate delegate = delegate();
            ItemStackHandler spirits = new ItemStackHandler(4);
            ItemStack remaining = new ItemStack(Items.AMETHYST_SHARD, 2);
            spirits.setStackInSlot(1, remaining.copy());
            set(delegate, "invSpirits", spirits);
            setSharedLedger(delegate, true);
            ServerPlayer player = mock(ServerPlayer.class);
            List<ItemStack> returned = new ArrayList<>();
            CraftStorageEndpoint endpoint = acceptingEndpoint(player, returned);
            delegate.setStorageEndpoint(endpoint);
            set(delegate, "catalystReturnEndpoint", endpoint);

            delegate.machineOperation().cleanup(null);

            assertEquals(2, spirits.getStackInSlot(1).getCount());
            assertTrue(ItemStack.isSameItemSameTags(remaining, spirits.getStackInSlot(1)));
            verifyNoInteractions(endpoint);

            delegate.machineOperation().cleanup(player);
            delegate.machineOperation().cleanup(player);

            assertEquals(1, returned.size());
            assertEquals(2, returned.get(0).getCount());
            assertTrue(spirits.getStackInSlot(1).isEmpty());
        }

        private static MalumSpiritCrucibleBatchDelegate delegate() {
            MalumSpiritCrucibleBatchDelegate delegate = spy(new MalumSpiritCrucibleBatchDelegate());
            doReturn(List.of(new IngredientSpec(
                    Ingredient.of(Items.STICK), 1, InputConsumption.catalyst())))
                    .when(delegate).recipeSlots();
            return delegate;
        }

        private static CraftStorageEndpoint acceptingEndpoint(
                ServerPlayer player, List<ItemStack> returned) {
            CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
            when(endpoint.insert(eq(player), any(ItemStack.class), eq(false)))
                    .thenAnswer(call -> {
                        ItemStack stack = call.getArgument(1);
                        returned.add(stack.copy());
                        return StorageOperationResult.inserted(
                                StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
                    });
            return endpoint;
        }

        private static void setSharedLedger(
                MalumSpiritCrucibleBatchDelegate delegate, boolean sharedLedger) throws Exception {
            Field field = MalumSpiritCrucibleBatchDelegate.class.getSuperclass()
                    .getDeclaredField("usingSharedLedger");
            field.setAccessible(true);
            field.set(delegate, sharedLedger);
        }

        private static void set(Object target, String name, Object value) throws Exception {
            Field field = MalumSpiritCrucibleBatchDelegate.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        }
    }

    @Nested
    class MalumVoidFavorVirtualRecipeHandlerTest extends BootstrapTest {

        @Test
        void removesOutputItemFromTagCandidatesToPreventIdentityCycles() {
            ItemStack output = new ItemStack(Items.COAL);
            ItemStack[] filtered = MalumVoidFavorVirtualRecipeHandler.withoutIdentityOutput(
                    new ItemStack[]{new ItemStack(Items.COAL), new ItemStack(Items.CHARCOAL)},
                    output);

            assertEquals(1, filtered.length);
            assertEquals(Items.CHARCOAL, filtered[0].getItem());
            assertEquals(1, filtered[0].getCount());
        }

        @Test
        void rejectsAnIdentityOnlyIngredient() {
            ItemStack output = new ItemStack(Items.COAL);

            assertEquals(0, MalumVoidFavorVirtualRecipeHandler.withoutIdentityOutput(
                    new ItemStack[]{new ItemStack(Items.COAL)}, output).length);
        }

        @Test
        void retainsSameItemWhenNbtActuallyChanges() {
            ItemStack input = new ItemStack(Items.WRITTEN_BOOK);
            input.getOrCreateTag().putString("state", "before");
            ItemStack output = new ItemStack(Items.WRITTEN_BOOK);
            output.getOrCreateTag().putString("state", "after");

            ItemStack[] filtered = MalumVoidFavorVirtualRecipeHandler.withoutIdentityOutput(
                    new ItemStack[]{input}, output);

            assertEquals(1, filtered.length);
            assertEquals("before", filtered[0].getTag().getString("state"));
        }
    }

}
