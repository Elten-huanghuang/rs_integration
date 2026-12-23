package com.huanghuang.rsintegration.mods.malum;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.service.NativeItemOutput;
import com.huanghuang.rsintegration.reflection.probes.MalumReflection;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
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

import java.util.ArrayList;
import java.util.List;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.setField;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class ModsMalumConsolidatedTest {
    private static ItemStack tagged(Item item, int count, String key, String value) {
        ItemStack stack = new ItemStack(item, count);
        stack.getOrCreateTag().putString(key, value);
        return stack;
    }

    private static IngredientSpec spec(Item item, InputConsumption consumption) {
        return new IngredientSpec(Ingredient.of(item), 1, consumption);
    }

    @Nested
    class MalumRecipeHandlerFocusingInputTest extends BootstrapTest {
        @Test
        void altarFuelMustFitOneStackPerLoad() {
            var handler = new MalumRecipeHandler();
            assertEquals(MachineSlotBinding.SHARED_BUFFER, handler.machineSlotBindings(new SpiritInfusionRecipe()).get(0));
            assertTrue(handler.machineSlotBindings(new SpiritFocusingRecipe()).isEmpty());
            var fuel = List.of(new IngredientSpec(Ingredient.of(Items.COAL, Items.CHARCOAL), 4));
            assertNull(MalumBatchDelegate.normalizePlacementMaterials(fuel, 0, 0, 1,
                    List.of(new ItemStack(Items.COAL, 2), new ItemStack(Items.CHARCOAL, 2))));
            assertNotNull(MalumBatchDelegate.normalizePlacementMaterials(fuel, 0, 0, 1,
                    List.of(new ItemStack(Items.CHARCOAL, 4))));
        }

        private static final class SpiritInfusionRecipe extends ShapelessRecipe {
            private SpiritInfusionRecipe() {
                super(ResourceLocation.parse("test:altar"), "", CraftingBookCategory.MISC,
                        new ItemStack(Items.CHARCOAL), NonNullList.create());
            }
        }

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
        void spiritInfusionUsesTheFrozenTerminalPath() {
            assertTrue(new MalumRecipeHandler().usesFrozenTerminalPrefix(new SpiritInfusionRecipe()));
        }

        @Test
        void durabilityBearingInputIsAPerOperationReplacement() {
            Ingredient input = Ingredient.of(Items.IRON_PICKAXE);
            InputConsumption consumption = MalumRecipeHandler.focusingInputConsumption(new FakeFocusingRecipe(60_000), input);
            assertEquals(DemandRole.DURABILITY, consumption.demandRole());
            assertEquals(2, RecipeConsumption.requiredCount(new IngredientSpec(input, 1, consumption), 2));
        }

        @Test
        void zeroCostToolRemainsReusable() {
            assertEquals(DemandRole.CATALYST,
                    MalumRecipeHandler.focusingInputRole(new FakeFocusingRecipe(0), Ingredient.of(Items.IRON_PICKAXE)));
        }

        @Test
        void threeUseToolNeedsOnlyOneDurabilityItemForThreeOperations() {
            Ingredient input = Ingredient.of(Items.IRON_PICKAXE);
            int maxDamage = input.getItems()[0].getMaxDamage();
            InputConsumption consumption = MalumRecipeHandler.focusingInputConsumption(
                    new FakeFocusingRecipe(Math.max(1, maxDamage / 3)), input);
            assertEquals(DemandRole.DURABILITY, consumption.demandRole());
            assertEquals(1, RecipeConsumption.requiredCount(new IngredientSpec(input, 1, consumption), 3));
        }

        @Test
        void positiveCostDoesNotConsumeAnUndamageableInput() {
            assertEquals(DemandRole.CATALYST,
                    MalumRecipeHandler.focusingInputRole(new FakeFocusingRecipe(60_000), Ingredient.of(Items.IRON_INGOT)));
        }

        private static final class FakeFocusingRecipe {
            private final int durabilityCost;
            private FakeFocusingRecipe(int durabilityCost) { this.durabilityCost = durabilityCost; }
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
            setField(delegate, "myLevel", level);
            setField(delegate, "myPos", BlockPos.ZERO);
            setField(delegate, "expectedOutput", new ItemStack(Items.INK_SAC));

            assertNull(delegate.getExpectedOutput());
            assertTrue(delegate.outputSource().collectFinal(null).stacks().isEmpty());
            verify(level, never()).getEntitiesOfClass(eq(ItemEntity.class), any(AABB.class), any());
        }

        @Test
        void collectsSlotOutputWithItsActualNbt() {
            BlockEntity workbench = mock(BlockEntity.class);
            ItemStackHandler slots = new ItemStackHandler(1);
            ItemStack actual = tagged(Items.INK_SAC, 2, "variant", "native");
            slots.setStackInSlot(0, actual);
            when(workbench.getCapability(ForgeCapabilities.ITEM_HANDLER, null)).thenReturn(LazyOptional.of(() -> slots));
            when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(workbench);
            setField(delegate, "myLevel", level);
            setField(delegate, "myPos", BlockPos.ZERO);
            setField(delegate, "itemHandler", slots);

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
            List<IngredientSpec> specs = List.of(spec(Items.IRON_PICKAXE, InputConsumption.durability(1)));
            ItemStack worn = new ItemStack(Items.IRON_PICKAXE);
            worn.setDamageValue(1);
            assertTrue(MalumSpiritCrucibleBatchDelegate.hasReusableCatalystInput(specs));
            assertTrue(MalumSpiritCrucibleBatchDelegate.matchesCatalystInput(specs, worn));
            assertTrue(MalumSpiritCrucibleBatchDelegate.keepsCatalystInSlot(specs, worn));
        }

        @Test
        void brokenOrConsumedCatalystIsNotKeptInTheSlot() {
            List<IngredientSpec> consumed = List.of(spec(Items.IRON_INGOT, InputConsumption.consumed()));
            assertFalse(MalumSpiritCrucibleBatchDelegate.hasReusableCatalystInput(consumed));
            assertFalse(MalumSpiritCrucibleBatchDelegate.matchesCatalystInput(consumed, new ItemStack(Items.IRON_PICKAXE)));
            assertFalse(MalumSpiritCrucibleBatchDelegate.keepsCatalystInSlot(consumed, new ItemStack(Items.IRON_INGOT)));
        }
    }

    @Nested
    class MalumSpiritCrucibleNativeOutputTest extends BootstrapTest {
        @Test
        void bonusOutputDoesNotCompleteBatchAndCancellationKeepsReceivedStacks() {
            var delegate = new MalumSpiritCrucibleBatchDelegate();
            Recipe<?> recipe = mock(Recipe.class), other = mock(Recipe.class);
            when(recipe.getId()).thenReturn(new ResourceLocation("test", "expected"));
            when(other.getId()).thenReturn(new ResourceLocation("test", "other"));
            var machine = mock(BlockEntity.class);
            setField(delegate, "recipe", recipe);
            setField(delegate, "expectedOutput", new ItemStack(Items.DIAMOND));
            setField(delegate, "bufferedOperations", 2);
            setField(delegate, "crucibleBE", machine);
            setField(delegate, "craftStarted", true);
            ItemStack actual = tagged(Items.DIAMOND, 1, "runtime", "preserve");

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
        void cancellationRecoversOnlyRemainingTaskSpirits() {
            var delegate = new MalumSpiritCrucibleBatchDelegate();
            var machine = mock(BlockEntity.class);
            var spirits = new ItemStackHandler(4);
            setField(delegate, "crucibleBE", machine);
            setField(delegate, "invSpirits", spirits);
            setField(delegate, "invCatalyst", new ItemStackHandler(1));
            setField(delegate, "usingSharedLedger", true);

            delegate.installInputs(List.of(new ItemStack(Items.QUARTZ, 4), new ItemStack(Items.AMETHYST_SHARD)), ItemStack.EMPTY);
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
        void bonusOutputReturnsOnlyTheRemainingSpiritsOnce(boolean sharedLedger) {
            MalumSpiritCrucibleBatchDelegate delegate = delegate();
            ItemStackHandler spirits = new ItemStackHandler(4);
            ItemStack first = tagged(Items.AMETHYST_SHARD, 3, "spirit", "earthen");
            ItemStack second = tagged(Items.QUARTZ, 6, "spirit", "arcane");
            spirits.setStackInSlot(0, first.copy());
            spirits.setStackInSlot(2, second.copy());
            setField(delegate, "invSpirits", spirits);
            setField(delegate, "usingSharedLedger", sharedLedger);
            setField(delegate, "bufferedOperations", 8);
            ServerPlayer player = mock(ServerPlayer.class);
            List<ItemStack> returned = new ArrayList<>();
            delegate.setStorageEndpoint(acceptingEndpoint(player, returned));

            delegate.machineOperation().cleanup(player);
            delegate.machineOperation().cleanup(player);
            delegate.releaseReusableMaterials(player);

            assertEquals(2, returned.size());
            assertEquals(3, returned.get(0).getCount());
            assertEquals(6, returned.get(1).getCount());
            assertTrue(ItemStack.isSameItemSameTags(first, returned.get(0)));
            assertTrue(ItemStack.isSameItemSameTags(second, returned.get(1)));
            for (int slot = 0; slot < spirits.getSlots(); slot++) assertTrue(spirits.getStackInSlot(slot).isEmpty());
        }

        @Test
        void offlineCleanupKeepsSpiritsAndCanRetryWithTheOriginalEndpoint() {
            MalumSpiritCrucibleBatchDelegate delegate = delegate();
            ItemStackHandler spirits = new ItemStackHandler(4);
            ItemStack remaining = new ItemStack(Items.AMETHYST_SHARD, 2);
            spirits.setStackInSlot(1, remaining.copy());
            setField(delegate, "invSpirits", spirits);
            setField(delegate, "usingSharedLedger", true);
            ServerPlayer player = mock(ServerPlayer.class);
            List<ItemStack> returned = new ArrayList<>();
            CraftStorageEndpoint endpoint = acceptingEndpoint(player, returned);
            delegate.setStorageEndpoint(endpoint);
            setField(delegate, "catalystReturnEndpoint", endpoint);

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
            doReturn(List.of(spec(Items.STICK, InputConsumption.catalyst()))).when(delegate).recipeSlots();
            return delegate;
        }

        private static CraftStorageEndpoint acceptingEndpoint(ServerPlayer player, List<ItemStack> returned) {
            CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
            when(endpoint.insert(eq(player), any(ItemStack.class), eq(false))).thenAnswer(call -> {
                ItemStack stack = call.getArgument(1);
                returned.add(stack.copy());
                return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
            });
            return endpoint;
        }
    }

    @Nested
    class MalumVoidFavorVirtualRecipeHandlerTest extends BootstrapTest {
        @Test
        void removesOutputItemFromTagCandidatesToPreventIdentityCycles() {
            ItemStack[] filtered = MalumVoidFavorVirtualRecipeHandler.withoutIdentityOutput(
                    new ItemStack[]{new ItemStack(Items.COAL), new ItemStack(Items.CHARCOAL)}, new ItemStack(Items.COAL));
            assertEquals(1, filtered.length);
            assertEquals(Items.CHARCOAL, filtered[0].getItem());
            assertEquals(1, filtered[0].getCount());
        }

        @Test
        void rejectsAnIdentityOnlyIngredient() {
            assertEquals(0, MalumVoidFavorVirtualRecipeHandler.withoutIdentityOutput(
                    new ItemStack[]{new ItemStack(Items.COAL)}, new ItemStack(Items.COAL)).length);
        }

        @Test
        void retainsSameItemWhenNbtActuallyChanges() {
            ItemStack[] filtered = MalumVoidFavorVirtualRecipeHandler.withoutIdentityOutput(
                    new ItemStack[]{tagged(Items.WRITTEN_BOOK, 1, "state", "before")},
                    tagged(Items.WRITTEN_BOOK, 1, "state", "after"));
            assertEquals(1, filtered.length);
            assertEquals("before", filtered[0].getTag().getString("state"));
        }
    }
}
