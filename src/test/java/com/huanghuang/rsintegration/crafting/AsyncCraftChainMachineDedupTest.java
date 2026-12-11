package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.MachineDispatchPlanner;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.graph.MachineLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OperationId;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsyncCraftChainMachineDedupTest extends BootstrapTest {

    @Test
    void nbtInsensitiveGraphMaterialCombinesDifferentVariants() {
        ItemStack sluggish = modifiedAxe("celestial_forge:sluggish");
        ItemStack other = modifiedAxe("celestial_forge:other");
        List<ItemStack> pool = new ArrayList<>(List.of(sluggish, other));

        ItemStack selected = AsyncCraftChain.takeMatching(
                pool, Ingredient.of(new ItemStack(Items.IRON_AXE)), 2, false);

        assertEquals(2, selected.getCount());
        assertTrue(pool.get(0).isEmpty());
        assertTrue(pool.get(1).isEmpty());
    }

    @Test
    void exactGraphMaterialDoesNotCombineDifferentVariants() {
        ItemStack sluggish = modifiedAxe("celestial_forge:sluggish");
        ItemStack other = modifiedAxe("celestial_forge:other");
        List<ItemStack> pool = new ArrayList<>(List.of(sluggish, other));

        ItemStack selected = AsyncCraftChain.takeMatching(
                pool, Ingredient.of(sluggish.copyWithCount(1)), 2, true);

        assertTrue(selected.isEmpty());
        assertEquals(1, pool.get(0).getCount());
        assertEquals(1, pool.get(1).getCount());
    }

    private static ItemStack modifiedAxe(String modifier) {
        ItemStack stack = new ItemStack(Items.IRON_AXE);
        CompoundTag tag = new CompoundTag();
        tag.putString("itemModifier", modifier);
        stack.setTag(tag);
        return stack;
    }

    @Test
    void graphReservationFollowsIngredientMatchingSemantics() {
        ItemStack plain = new ItemStack(Items.DIAMOND);
        assertFalse(AsyncCraftChain.requiresExactGraphReservation(Ingredient.of(plain)));

        ItemStack modified = plain.copy();
        CompoundTag tag = new CompoundTag();
        tag.putString("itemModifier", "celestial_forge:sluggish");
        modified.setTag(tag);
        assertFalse(AsyncCraftChain.requiresExactGraphReservation(Ingredient.of(modified)),
                "vanilla Ingredient ignores NBT even when its display stack has a tag");
        assertTrue(AsyncCraftChain.requiresExactGraphReservation(StrictNBTIngredient.of(modified)));
    }

    @Test
    void privateLedgerGraphDispatchUsesDelegateCapabilityInsteadOfRecipePath() {
        IBatchDelegate delegate = (IBatchDelegate) Proxy.newProxyInstance(
                IBatchDelegate.class.getClassLoader(),
                new Class<?>[]{IBatchDelegate.class},
                (proxy, method, args) -> method.getName()
                        .equals("requiresPrivateLedgerGraphDispatch"));

        assertTrue(AsyncCraftChain.shouldUsePrivateLedgerGraphDispatch(delegate, MaterialPlan.privateExtraction()));
        assertFalse(AsyncCraftChain.shouldUsePrivateLedgerGraphDispatch(
                delegate, MaterialPlan.graphSlots(List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1)))));
    }

    @Test
    void reusableMaterialEntriesFollowInputConsumption() {
        MaterialPlan plan = new MaterialPlan(List.of(
                new MaterialPlan.Entry("reusable", new IngredientSpec(
                        Ingredient.of(Items.BUCKET), 1, DemandRole.CATALYST),
                        MaterialPlan.Allocation.GRAPH, 0),
                new MaterialPlan.Entry("direct", new IngredientSpec(
                        Ingredient.of(Items.IRON_INGOT), 1),
                        MaterialPlan.Allocation.SUPPLEMENTAL, 1),
                new MaterialPlan.Entry("consumed", new IngredientSpec(
                        Ingredient.of(Items.COAL), 1),
                        MaterialPlan.Allocation.GRAPH, 2)));

        assertEquals(List.of("reusable"), plan.reusableEntries().stream()
                .map(MaterialPlan.Entry::id).toList());
    }

    @Test
    void exclusiveMultiExecutionNodeUsesOneSerialWorker() {
        assertTrue(AsyncCraftChain.shouldUseGraphOperationGroup(2, 4));
        assertEquals(1, AsyncCraftChain.graphOperationWorkerCount(2, 4, 3, false, false));
    }

    @Test
    void singleAndRepeatedExecutionsUseTheSameGroupWhenCapacityIsAvailable() {
        assertTrue(AsyncCraftChain.shouldUseGraphOperationGroup(1, 4));
        assertFalse(AsyncCraftChain.shouldUseGraphOperationGroup(5, 0));
        assertTrue(AsyncCraftChain.shouldUseGraphOperationGroup(7, 4));
    }

    @Test
    void unbufferedRepeatedNodeWaitsForAnOperationSlot() {
        assertTrue(AsyncCraftChain.requiresGraphOperationSlot(6, false, false));
        assertFalse(AsyncCraftChain.requiresGraphOperationSlot(6, true, false));
        assertFalse(AsyncCraftChain.requiresGraphOperationSlot(6, false, true));
        assertFalse(AsyncCraftChain.requiresGraphOperationSlot(1, false, false));
    }

    @Test
    void graphNodeUsesDirectBufferOnlyWhenTheWholeNodeFits() {
        IBatchDelegate delegate = (IBatchDelegate) Proxy.newProxyInstance(
                IBatchDelegate.class.getClassLoader(), new Class<?>[]{IBatchDelegate.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "supportsInputBuffer" -> true;
                    case "inputBufferPlan" -> {
                        int requested = (int) args[0];
                        int operations = Math.min(8, requested);
                        yield new InputBufferPlan(operations,
                                List.of(new InputBufferPlan.InputSlot(
                                        "slot:0", 0,
                                        new ItemStack(Items.IRON_ORE, operations), 1,
                                        InputConsumption.consumed())),
                                List.of());
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        assertTrue(AsyncCraftChain.canBufferEntireGraphNode(delegate, 8));
        assertFalse(AsyncCraftChain.canBufferEntireGraphNode(delegate, 9));
        assertFalse(AsyncCraftChain.canBufferEntireGraphNode(delegate, 1));
    }

    @Test
    void concurrentMultiExecutionNodeMayUseSeveralWorkers() {
        assertEquals(2, AsyncCraftChain.graphOperationWorkerCount(2, 4, 3, true, false));
    }

    @Test
    void reusableGraphMaterialCanUseSeveralWorkers() {
        assertEquals(4, AsyncCraftChain.graphOperationWorkerCount(8, 8, 4, true, true));
    }

    @Test
    void reusableWorkerCapacityIsLimitedByAvailableCatalysts() {
        IngredientSpec catalyst = new IngredientSpec(
                Ingredient.of(Items.BUCKET), 1, InputConsumption.catalyst());
        var twoBuckets = java.util.Map.of(
                StackKey.of(new ItemStack(Items.BUCKET, 2), true), 2);
        var oneBucket = java.util.Map.of(
                StackKey.of(new ItemStack(Items.BUCKET), true), 1);

        assertEquals(2, AsyncCraftChain.reusableWorkerCapacity(
                List.of(catalyst), twoBuckets));
        assertEquals(1, AsyncCraftChain.reusableWorkerCapacity(
                List.of(catalyst), oneBucket));
    }

    @Test
    void deduplicatesOnlyMatchingDimensionPositionAndModType() {
        ResourceLocation overworld = new ResourceLocation("minecraft", "overworld");
        BlockPos pos = new BlockPos(1, 64, 2);
        BoundMachine first = new BoundMachine(overworld, pos, ModType.GENERIC, "furnace");
        BoundMachine duplicate = new BoundMachine(overworld, pos, ModType.GENERIC, "furnace");
        BoundMachine otherType = new BoundMachine(overworld, pos, ModType.CUSTOM_GUI, "furnace");

        List<BoundMachine> result = MachineDispatchPlanner.deduplicate(
                List.of(first, duplicate, otherType));

        assertEquals(2, result.size());
        assertSame(first, result.get(0));
        assertSame(otherType, result.get(1));
    }

    @Test
    void skipsMachineLeasedByAnotherCraft() {
        ResourceLocation overworld = new ResourceLocation("minecraft", "overworld");
        BoundMachine busy = new BoundMachine(overworld, new BlockPos(1, 64, 2),
                ModType.GENERIC, "first");
        BoundMachine idle = new BoundMachine(overworld, new BlockPos(3, 64, 4),
                ModType.GENERIC, "second");
        MachineLeaseRegistry leases = new MachineLeaseRegistry();
        MachineLeaseRegistry.MachineKey busyKey = new MachineLeaseRegistry.MachineKey(
                busy.dim(), busy.pos(), ModType.GENERIC.id());
        leases.tryAcquire(busyKey, new OperationId(
                UUID.randomUUID(), new NodeId(0), 0));

        List<BoundMachine> result = MachineDispatchPlanner.filterUnleased(
                List.of(busy, idle), leases, ModType.GENERIC.id());

        assertEquals(List.of(idle), result);
    }

    @Test
    void classifiesLeaseAvailabilityWithoutTreatingBusyAsMissing() {
        assertEquals(MachineDispatchPlanner.LeaseAvailability.NONE_BOUND,
                MachineDispatchPlanner.classifyLeaseAvailability(0, 0));
        assertEquals(MachineDispatchPlanner.LeaseAvailability.ALL_LEASED,
                MachineDispatchPlanner.classifyLeaseAvailability(2, 0));
        assertEquals(MachineDispatchPlanner.LeaseAvailability.AVAILABLE,
                MachineDispatchPlanner.classifyLeaseAvailability(2, 1));
    }

    @Test
    void rejectedMachineDoesNotBlockLaterUsableMachine() {
        ResourceLocation overworld = new ResourceLocation("minecraft", "overworld");
        BoundMachine denied = new BoundMachine(overworld, new BlockPos(1, 64, 2),
                ModType.GENERIC, "denied");
        BoundMachine usable = new BoundMachine(overworld, new BlockPos(3, 64, 4),
                ModType.GENERIC, "usable");

        MachineDispatchPlanner.CandidateSelection selection =
                MachineDispatchPlanner.filterCandidates(
                        List.of(denied, usable),
                        machine -> true,
                        machine -> machine == usable);

        assertEquals(List.of(usable), selection.usable());
        assertTrue(selection.protectionRejected());
        assertEquals(false, selection.unloadedRejected());
    }

    @Test
    void unloadedMachineDoesNotBlockLaterLoadedMachine() {
        ResourceLocation overworld = new ResourceLocation("minecraft", "overworld");
        BoundMachine unloaded = new BoundMachine(overworld, new BlockPos(1, 64, 2),
                ModType.GENERIC, "unloaded");
        BoundMachine loaded = new BoundMachine(overworld, new BlockPos(3, 64, 4),
                ModType.GENERIC, "loaded");

        MachineDispatchPlanner.CandidateSelection selection =
                MachineDispatchPlanner.filterCandidates(
                        List.of(unloaded, loaded),
                        machine -> machine == loaded,
                        machine -> true);

        assertEquals(List.of(loaded), selection.usable());
        assertTrue(selection.unloadedRejected());
        assertEquals(false, selection.protectionRejected());
    }

    @Test
    void preferredMachineMovesFirstButKeepsAutomaticFallbacks() {
        ResourceLocation overworld = new ResourceLocation("minecraft", "overworld");
        BoundMachine first = new BoundMachine(overworld, new BlockPos(1, 64, 2),
                ModType.GENERIC, "first");
        BoundMachine preferred = new BoundMachine(overworld, new BlockPos(3, 64, 4),
                ModType.GENERIC, "preferred");

        List<BoundMachine> routed = MachineDispatchPlanner.routeCandidates(
                List.of(first, preferred), MachineSelectionMode.PREFERRED,
                preferred.dim(), preferred.pos());

        assertEquals(List.of(preferred, first), routed);
    }

    @Test
    void exclusiveMachineCannotSelectAnUnboundCoordinate() {
        ResourceLocation overworld = new ResourceLocation("minecraft", "overworld");
        BoundMachine bound = new BoundMachine(overworld, new BlockPos(1, 64, 2),
                ModType.GENERIC, "bound");

        List<BoundMachine> routed = MachineDispatchPlanner.routeCandidates(
                List.of(bound), MachineSelectionMode.EXCLUSIVE,
                overworld, new BlockPos(99, 64, 99));

        assertTrue(routed.isEmpty());
    }

    @Test
    void exclusiveMachineWithoutSelectionFailsClosed() {
        ResourceLocation overworld = new ResourceLocation("minecraft", "overworld");
        BoundMachine bound = new BoundMachine(overworld, new BlockPos(1, 64, 2),
                ModType.GENERIC, "bound");

        List<BoundMachine> routed = MachineDispatchPlanner.routeCandidates(
                List.of(bound), MachineSelectionMode.EXCLUSIVE, null, null);

        assertTrue(routed.isEmpty());
    }
}
