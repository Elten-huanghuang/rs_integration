package com.huanghuang.rsintegration.mods.forbidden;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.service.CraftExecutionService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.reflection.probes.FAReflection;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.huanghuang.rsintegration.mods.forbidden.ClibanoInventoryLogic.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClibanoInventoryLogicTest extends BootstrapTest {

    @Test
    void ritualRechecksAltarAfterCompletingMaterials() {
        Class<?> previousForgeClass = FAReflection.hephaestusForgeBEClass;
        FAReflection.hephaestusForgeBEClass = BlockEntity.class;
        RSIntegrationConfig.COMMON_SPEC.setConfig(CommentedConfig.inMemory());
        BlockPos pos = BlockPos.ZERO;
        BlockEntity forge = mock(BlockEntity.class);
        var env = RsiTestKit.mockEnv().withBlockEntity(pos, forge);
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        ResourceLocation ritualId = new ResourceLocation("rsi", "test");
        Object ritual = new Object(), manager = new Object();
        var prefix = mock(CraftPlanGraph.class);
        when(prefix.nodes()).thenReturn(List.of(mock(CraftNode.class)));
        try (var rituals = mockStatic(FaRitualHelper.class);
             var protection = mockStatic(ProtectionChecker.class);
             var endpoints = mockStatic(CraftEndpointSelection.class);
             var inventory = mockStatic(MaterialSources.class);
             var planning = mockStatic(CraftPlanningApplicationService.class);
             var execution = mockStatic(CraftExecutionService.class);
             var chat = mockStatic(CraftChatNotifier.class)) {
            rituals.when(() -> FaRitualHelper.getRitualById(ritualId, env.level())).thenReturn(ritual);
            rituals.when(() -> FaRitualHelper.invoke(forge, "getRitualManager")).thenReturn(manager);
            rituals.when(() -> FaRitualHelper.invoke(ritual, "mainIngredient")).thenReturn(Ingredient.of(Items.STONE));
            rituals.when(() -> FaRitualHelper.checkEssences(env.player(), ritual, forge, manager)).thenReturn(true);
            rituals.when(() -> FaRitualHelper.getForgeSlot(forge, 0)).thenReturn(ItemStack.EMPTY);
            protection.when(() -> ProtectionChecker.canInteract(env.player(), env.level(), pos)).thenReturn(true);
            endpoints.when(() -> CraftEndpointSelection.resolveEndpointForCraft(env.player(), Level.OVERWORLD, pos))
                    .thenReturn(Optional.of(endpoint));
            inventory.when(() -> MaterialSources.listAllAvailable(env.player(), endpoint)).thenReturn(Map.of());
            planning.when(() -> CraftPlanningApplicationService.planImmediateMaterials(anyList(), anyMap(),
                    eq(env.level()), anyList())).thenReturn(prefix);
            execution.when(() -> CraftExecutionService.completeImmediateMaterials(env.player(), prefix, endpoint))
                    .thenAnswer(call -> { when(env.level().getBlockEntity(pos)).thenReturn(null); return true; });

            FaCraftPacket.tryCraft(env.player(), ritualId, null, pos);

            execution.verify(() -> CraftExecutionService.completeImmediateMaterials(env.player(), prefix, endpoint));
            chat.verify(() -> CraftChatNotifier.sendError(env.player(), Component.translatable("rsi.fa.error.forge_not_found")));
            rituals.verify(() -> FaRitualHelper.findPedestals(pos, env.level()), never());
        } finally {
            FAReflection.hephaestusForgeBEClass = previousForgeClass;
            RSIntegrationConfig.COMMON_SPEC.setConfig(null);
        }
    }

    @Test
    void choosesOnlyIdleInputLane() {
        assertEquals(3, chooseInputSlot(ItemStack.EMPTY, ItemStack.EMPTY, 0, 0));
        assertEquals(4, chooseInputSlot(new ItemStack(Items.STONE), ItemStack.EMPTY, 0, 0));
        assertEquals(4, chooseInputSlot(ItemStack.EMPTY, ItemStack.EMPTY, 1, 0));
        assertEquals(3, chooseInputSlot(ItemStack.EMPTY, ItemStack.EMPTY, 0, 1));
        assertEquals(-1, chooseInputSlot(ItemStack.EMPTY, ItemStack.EMPTY, 1, 1));
        assertEquals(-1, chooseInputSlot(new ItemStack(Items.STONE), new ItemStack(Items.DIRT), 0, 0));
    }

    @Test
    void countsExpectedOutputAcrossBothSlots() {
        ItemStack expected = new ItemStack(Items.IRON_INGOT);
        assertEquals(5, countMatching(List.of(expected.copyWithCount(2), expected.copyWithCount(3),
                new ItemStack(Items.GOLD_INGOT)), expected));
    }

    @Test
    void refundsOnlyOperationOwnedFuelDelta() {
        ItemStack baseline = new ItemStack(Items.COAL, 5);
        assertEquals(2, refundableAddedCount(baseline, 3, new ItemStack(Items.COAL, 7)));
        assertEquals(0, refundableAddedCount(baseline, 3, new ItemStack(Items.COAL, 4)));
        assertEquals(0, refundableAddedCount(baseline, 3, new ItemStack(Items.CHARCOAL, 7)));
    }

    @Test
    void higherFireTierSatisfiesLowerRequirement() {
        assertTrue(fireSatisfies(2, 1));
        assertTrue(fireSatisfies(1, 1));
        assertFalse(fireSatisfies(0, 1));
    }

    @Test
    void bufferedOperationCapacityRespectsInputAndOutputLimits() {
        assertEquals(16, bufferedOperationCapacity(64, 1, 64, 4, 64));
    }

    @Test
    void configuredFuelWinsOverStorageIterationOrder() {
        var selection = selectFuel(List.of(new ItemStack(Items.BAMBOO, 64), new ItemStack(Items.COAL, 4)),
                List.of("minecraft:coal", "minecraft:charcoal"), 1600,
                s -> s.is(Items.COAL) ? 1600 : s.is(Items.BAMBOO) ? 50 : 0);
        assertNotNull(selection);
        assertTrue(selection.fuel().is(Items.COAL));
        assertEquals(1, selection.amount());
        assertFalse(selection.partial());
    }

    @Test
    void existingFuelOnlyTopsUpTheMissingAmount() {
        assertEquals(1, fuelToAdd(3200, 1600, 1));
        assertEquals(0, fuelToAdd(1600, 1600, 1));
        assertEquals(Integer.MAX_VALUE, fuelToAdd(1600, 0, 1));
    }

    @Test
    void declaresAndLoadsBothIdleInputSlots() {
        ItemStackHandler inv = inv();
        assertEquals(List.of(3, 4), inputSlots(inv, 0, 0));
        InputBufferPlan plan = plan(inv, 63);
        assertTrue(placeInputs(inv, inv, plan.inputs()));
        assertEquals(32, inv.getStackInSlot(3).getCount());
        assertEquals(31, inv.getStackInSlot(4).getCount());
        assertEquals(63, plan.operations());
    }

    @Test
    void occupiedOrRunningLaneIsExcluded() {
        ItemStackHandler inv = inv();
        inv.setStackInSlot(3, new ItemStack(Items.GOLD_ORE));
        assertEquals(List.of(4), inputSlots(inv, 0, 0));
        assertFalse(contract(inv, 0, 1, 1).enabled());
        inv.setStackInSlot(3, ItemStack.EMPTY);
        assertEquals(List.of(3), inputSlots(inv, 0, 1));
        assertEquals(List.of(4), inputSlots(inv, 1, 0));
    }

    @Test
    void onlySecondLaneIsLoadedWhenFirstLaneIsOccupied() {
        ItemStackHandler inv = inv();
        inv.setStackInSlot(3, new ItemStack(Items.GOLD_ORE, 7));
        InputBufferPlan plan = plan(inv, 10);

        assertTrue(placeInputs(inv, inv, plan.inputs()));
        assertEquals(7, inv.getStackInSlot(3).getCount());
        assertTrue(inv.getStackInSlot(3).is(Items.GOLD_ORE));
        assertEquals(10, inv.getStackInSlot(4).getCount());
        assertEquals(10, recoverInputs(inv, plan.inputs()).stream().mapToInt(ItemStack::getCount).sum());
        assertEquals(7, inv.getStackInSlot(3).getCount());
    }

    @Test
    void singleOperationUsesOneLaneAndOneItem() {
        ItemStackHandler inv = inv();
        InputBufferPlan plan = plan(inv, 1);
        assertEquals(1, plan.inputs().size());
        assertTrue(placeInputs(inv, inv, plan.inputs()));
        assertEquals(1, inv.getStackInSlot(3).getCount());
        assertTrue(inv.getStackInSlot(4).isEmpty());
    }

    @Test
    void sharedOutputCapacityLimitsTheWholeBatch() {
        InputBufferPlan plan = contract(inv(), 0, 0, 4).plan(64);
        assertEquals(32, plan.operations());
        assertEquals(List.of(16, 16), plan.inputs().stream().map(i -> i.stack().getCount()).toList());
        assertEquals(1, plan.outputs().size());
        assertEquals(128, plan.outputs().get(0).expectedCount(plan.operations()));
    }

    @Test
    void inputCapacityCanBeSharedUnevenly() {
        ItemStackHandler inv = new ItemStackHandler(7) {
            @Override public int getSlotLimit(int slot) { return slot == 3 ? 2 : 64; }
        };
        InputBufferPlan plan = plan(inv, 64);
        assertTrue(placeInputs(inv, inv, plan.inputs()));
        assertEquals(2, inv.getStackInSlot(3).getCount());
        assertEquals(62, inv.getStackInSlot(4).getCount());
    }

    @Test
    void finishingOneLaneStillWaitsForTheOtherLane() {
        ItemStackHandler inv = inv();
        InputBufferPlan plan = plan(inv, 3);
        assertTrue(placeInputs(inv, inv, plan.inputs()));
        inv.setStackInSlot(4, ItemStack.EMPTY);
        assertTrue(hasRemainingInputs(inv, plan.inputs()));
        inv.setStackInSlot(3, ItemStack.EMPTY);
        assertFalse(hasRemainingInputs(inv, plan.inputs()));
    }

    @Test
    void cancellationRecoversOnlyRemainingInputsAcrossBothLanes() {
        ItemStackHandler inv = inv();
        InputBufferPlan plan = plan(inv, 10);
        assertTrue(placeInputs(inv, inv, plan.inputs()));
        inv.extractItem(3, 2, false);
        inv.extractItem(4, 1, false);
        inv.setStackInSlot(2, new ItemStack(Items.COAL, 5));
        inv.setStackInSlot(5, new ItemStack(Items.IRON_INGOT, 3));

        List<ItemStack> recovered = recoverInputs(inv, plan.inputs());

        assertEquals(7, recovered.stream().mapToInt(ItemStack::getCount).sum());
        assertTrue(inv.getStackInSlot(3).isEmpty());
        assertTrue(inv.getStackInSlot(4).isEmpty());
        assertEquals(5, inv.getStackInSlot(2).getCount());
        assertEquals(3, inv.getStackInSlot(5).getCount());
        assertTrue(recoverInputs(inv, plan.inputs()).isEmpty());
    }

    @Test
    void secondLaneInsertionFailureRollsBackBothLanes() {
        ItemStackHandler inv = new ItemStackHandler(7) {
            @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                if (slot == 4 && !simulate) {
                    super.insertItem(slot, stack.copyWithCount(1), false);
                    return stack.copyWithCount(stack.getCount() - 1);
                }
                return super.insertItem(slot, stack, simulate);
            }
        };
        InputBufferPlan plan = plan(inv, 10);

        assertFalse(placeInputs(inv, inv, plan.inputs()));
        assertTrue(inv.getStackInSlot(3).isEmpty());
        assertTrue(inv.getStackInSlot(4).isEmpty());
    }

    @Test
    void occupiedSecondLaneRejectsBeforePlacingFirstLane() {
        ItemStackHandler inv = inv();
        InputBufferPlan plan = plan(inv, 10);
        inv.setStackInSlot(4, new ItemStack(Items.GOLD_ORE));

        assertFalse(placeInputs(inv, inv, plan.inputs()));
        assertTrue(inv.getStackInSlot(3).isEmpty());
        assertTrue(inv.getStackInSlot(4).is(Items.GOLD_ORE));
    }

    private static ItemStackHandler inv() { return new ItemStackHandler(7); }

    private static List<Integer> inputSlots(ItemStackHandler inv, int first, int second) {
        return contract(inv, first, second, 1).inputs().stream().map(InputBufferContract.InputSlot::slot).toList();
    }

    private static InputBufferContract contract(ItemStackHandler inv, int first, int second, int outputCount) {
        return inputBufferContract(inv, first, second, 64, new IngredientSpec(Ingredient.of(Items.RAW_IRON), 1),
                new ItemStack(Items.RAW_IRON), new ItemStack(Items.IRON_INGOT, outputCount));
    }

    private static InputBufferPlan plan(ItemStackHandler inv, int ops) {
        InputBufferPlan plan = contract(inv, 0, 0, 1).plan(ops);
        return plan.withResolvedMaterials(List.of(new OperationStartContext.ReservedMaterial(
                "slot:0", new ItemStack(Items.RAW_IRON, plan.operations()))));
    }
}
