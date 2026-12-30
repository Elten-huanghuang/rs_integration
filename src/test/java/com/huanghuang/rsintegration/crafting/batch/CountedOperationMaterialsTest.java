package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Pool;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class CountedOperationMaterialsTest extends BootstrapTest {
    private static final IngredientSpec INPUT = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 3);

    @Test void monitoringAnExtremeQuantityVisitsOneRangeWithoutMaterializingStacks() {
        int operations = Integer.MAX_VALUE;
        long quantity = (long) operations * Integer.MAX_VALUE;
        var input = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), Integer.MAX_VALUE);
        var plan = new CountedOperationMaterials.Builder(operations, 1).add(MaterialPlan.graphSlot(0, input),
                new Pool().add(Origin.INITIAL, new ItemStack(Items.IRON_INGOT), quantity)).build();
        var calls = new AtomicInteger();
        var sum = new AtomicLong();
        plan.visitQuantities(Origin.INITIAL, 0, operations, false, (key, amount) -> {
            calls.incrementAndGet();
            sum.addAndGet(amount);
        });
        assertEquals(1, calls.get());
        assertEquals(quantity, sum.get());
    }

    @Test
    void fiftyMillionMixedOperationsKeepOnlyVariantSegments() {
        int count = 50_000_000;
        ItemStack variant = new ItemStack(Items.IRON_INGOT);
        variant.getOrCreateTag().putString("variant", "b");
        Pool stock = new Pool().add(Origin.PRODUCER, new ItemStack(Items.IRON_INGOT), 30_000_001L)
                .add(Origin.INITIAL, new ItemStack(Items.IRON_INGOT), 44_999_999L)
                .add(Origin.INITIAL, variant, 75_000_000L);
        var plan = new CountedOperationMaterials.Builder(count, 2).add(MaterialPlan.graphSlot(0, INPUT), stock).build();
        assertEquals(2, plan.segmentCount());
        assertEquals(25_000_000, plan.compatibleBatchSize(0, count));
        assertEquals(3, plan.batchMaterials(1, count - 1, 1).get(0).stack().getCount());
        assertEquals("b", plan.batchMaterials(1, count - 1, 1).get(0).stack().getTag().getString("variant"));
        assertEquals(30_000_001L, quantity(plan.materials(Origin.PRODUCER, 0, count)));
        assertEquals(119_999_999L, quantity(plan.materials(Origin.INITIAL, 0, count)));
        assertTrue(stock.remaining(Origin.INITIAL).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> plan.batchMaterials(0, 24_999_999, 2));
    }

    @Test
    void aBoundSlotUsesOnlyThePlannedNbtAndPreservesRefundOrigins() {
        var oak = new ItemStack(Items.OAK_PLANKS);
        oak.getOrCreateTag().putInt("variant", 1);
        var other = oak.copy();
        other.getOrCreateTag().putInt("variant", 2);
        var broad = new IngredientSpec(Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS), 4);
        var entry = new MaterialPlan.Entry("slot:0", broad, MaterialPlan.Allocation.GRAPH, 0, StackKey.of(oak, true));
        var stock = new Pool().add(Origin.INITIAL, other, 8)
                .add(Origin.INITIAL, oak, 2).add(Origin.PRODUCER, oak, 2);
        var materials = new CountedOperationMaterials.Builder(1, 1).add(entry, stock).build();
        assertEquals(1, materials.batchMaterials(0, 0, 1).size());
        assertTrue(ItemStack.matches(oak.copyWithCount(4), materials.batchMaterials(0, 0, 1).get(0).stack()));
        assertTrue(ItemStack.matches(oak.copyWithCount(2), materials.materials(Origin.PRODUCER, 0, 1).get(0)));
        assertTrue(ItemStack.matches(oak.copyWithCount(2), materials.materials(Origin.INITIAL, 0, 1).get(0)));
        assertTrue(ItemStack.matches(other.copyWithCount(8), stock.remaining(Origin.INITIAL).get(0)));
    }

    @Test
    void sourceBoundaryInsideAnOperationPreservesExactRefundCounts() {
        var plan = new CountedOperationMaterials.Builder(3, 1).add(MaterialPlan.graphSlot(0, INPUT),
                new Pool().add(Origin.PRODUCER, new ItemStack(Items.IRON_INGOT), 4)
                        .add(Origin.INITIAL, new ItemStack(Items.IRON_INGOT), 5)).build();
        assertEquals(1, quantity(plan.materials(Origin.PRODUCER, 1, 1)));
        assertEquals(2, quantity(plan.materials(Origin.INITIAL, 1, 1)));
        assertEquals(3, quantity(plan.materials(Origin.INITIAL, 2, 1)));
        assertEquals(9, plan.batchMaterials(0, 0, 3).get(0).stack().getCount());
    }

    @Test
    void reusableMaterialsFollowWorkerIdentityAndDoNotEnterConsumedRefunds() {
        IngredientSpec catalyst = new IngredientSpec(Ingredient.of(Items.DIAMOND), 1, InputConsumption.catalyst());
        ItemStack second = new ItemStack(Items.DIAMOND);
        second.getOrCreateTag().putString("owner", "second");
        var plan = new CountedOperationMaterials.Builder(1_000_000, 2)
                .addGraphReusable(MaterialPlan.graphSlot(0, catalyst), new Pool().add(Origin.PRODUCER, List.of(new ItemStack(Items.DIAMOND))),
                        new Pool().add(Origin.INITIAL, List.of(second)))
                .add(MaterialPlan.graphSlot(1, INPUT), new Pool().add(Origin.INITIAL, new ItemStack(Items.IRON_INGOT), 3_000_000))
                .build();
        assertEquals("second", plan.batchMaterials(1, 0, 8).get(0).stack().getTag().getString("owner"));
        assertNull(plan.batchMaterials(0, 31, 8).get(0).stack().getTag());
        assertEquals(24, quantity(plan.materials(Origin.INITIAL, 0, 8)));
        assertEquals(1, quantity(plan.reusableMaterials(Origin.PRODUCER, 0)));
        assertEquals(1, quantity(plan.reusableMaterials(Origin.INITIAL, 1)));
    }

    @Test
    void toolQuantityUsesRemainingDurabilityAndWorkerShares() {
        ItemStack knife = new ItemStack(Items.IRON_SWORD);
        knife.setDamageValue(knife.getMaxDamage() - 10);
        IngredientSpec tool = new IngredientSpec(Ingredient.of(Items.IRON_SWORD), 1, InputConsumption.durability(1));
        var plan = new CountedOperationMaterials.Builder(50, 2).add(MaterialPlan.graphSlot(0, tool),
                new Pool().add(Origin.INITIAL, knife, 6)).build();
        assertEquals(3, plan.batchMaterials(0, 0, 8).get(0).stack().getCount());
        assertEquals(3, plan.batchMaterials(1, 8, 8).get(0).stack().getCount());
        assertTrue(plan.matches(MaterialPlan.graphSlots(List.of(tool))));
        assertTrue(plan.materials(Origin.INITIAL, 0, 50).isEmpty());
        assertEquals(6, quantity(plan.reusableMaterials(Origin.INITIAL, 0))
                + quantity(plan.reusableMaterials(Origin.INITIAL, 1)));
    }

    @Test
    void prioritySharesReserveDurabilityForTheActualWorkload() {
        ItemStack knife = new ItemStack(Items.IRON_SWORD);
        knife.setDamageValue(knife.getMaxDamage() - 10);
        var tool = new IngredientSpec(Ingredient.of(Items.IRON_SWORD), 1, InputConsumption.durability(1));
        var plan = new CountedOperationMaterials.Builder(new int[]{40, 10}).add(MaterialPlan.graphSlot(0, tool),
                new Pool().add(Origin.INITIAL, knife, 5)).build();
        assertEquals(4, quantity(plan.reusableMaterials(Origin.INITIAL, 0)));
        assertEquals(1, quantity(plan.reusableMaterials(Origin.INITIAL, 1)));
        assertEquals(50, plan.operations());
    }

    @Test
    void graphToolsAreSharedBetweenWorkersBeforeBuyingAdditionalTools() {
        ItemStack knife = new ItemStack(Items.IRON_SWORD);
        knife.setDamageValue(knife.getMaxDamage() - 10);
        IngredientSpec tool = new IngredientSpec(Ingredient.of(Items.IRON_SWORD), 1, InputConsumption.durability(1));
        var plan = new CountedOperationMaterials.Builder(40, 2).addGraphReusable(MaterialPlan.graphSlot(0, tool),
                new Pool().add(Origin.PRODUCER, knife, 4), new Pool()).build();
        assertEquals(2, quantity(plan.reusableMaterials(Origin.PRODUCER, 1)));
    }

    @Test
    void differentDamageToolsRetainTheirExactStockAndRefunds() {
        ItemStack damaged = new ItemStack(Items.IRON_SWORD);
        damaged.setDamageValue(damaged.getMaxDamage() - 3);
        ItemStack other = new ItemStack(Items.IRON_SWORD);
        other.setDamageValue(other.getMaxDamage() - 7);
        IngredientSpec tool = new IngredientSpec(Ingredient.of(Items.IRON_SWORD), 1, InputConsumption.durability(1));
        var plan = new CountedOperationMaterials.Builder(10, 1).add(MaterialPlan.graphSlot(7, tool),
                new Pool().add(Origin.PRODUCER, List.of(damaged)).add(Origin.INITIAL, List.of(other))).build();
        assertEquals(2, plan.mixedReusableStock(0).get(7).size());
        assertEquals(damaged.getDamageValue(), plan.reusableMaterials(Origin.PRODUCER, 0).get(0).getDamageValue());
        assertEquals(other.getDamageValue(), plan.reusableMaterials(Origin.INITIAL, 0).get(0).getDamageValue());
    }

    @Test
    void randomWindowsPartitionTheOriginalSourcesWithoutDuplication() {
        Random random = new Random(817L);
        for (int trial = 0; trial < 200; trial++) {
            int operations = 1 + random.nextInt(300);
            long producer = random.nextInt(operations * 3 + 1);
            var plan = new CountedOperationMaterials.Builder(operations, 1).add(MaterialPlan.graphSlot(0, INPUT),
                    new Pool().add(Origin.PRODUCER, new ItemStack(Items.IRON_INGOT), producer)
                            .add(Origin.INITIAL, new ItemStack(Items.IRON_INGOT), operations * 3L - producer)).build();
            long foundProducer = 0, foundInitial = 0;
            for (int first = 0; first < operations;) {
                int count = Math.min(operations - first, 1 + random.nextInt(17));
                foundProducer += quantity(plan.materials(Origin.PRODUCER, first, count));
                foundInitial += quantity(plan.materials(Origin.INITIAL, first, count));
                first += count;
            }
            assertEquals(producer, foundProducer);
            assertEquals(operations * 3L - producer, foundInitial);
        }
    }

    @Test
    void variantsCannotBeFusedToFabricateOnePhysicalInput() {
        ItemStack tagged = new ItemStack(Items.IRON_INGOT, 2);
        tagged.getOrCreateTag().putInt("variant", 2);
        Pool stock = new Pool().add(Origin.VIRTUAL, List.of(new ItemStack(Items.IRON_INGOT, 1), tagged));
        assertThrows(IllegalArgumentException.class,
                () -> new CountedOperationMaterials.Builder(1, 1).add(MaterialPlan.graphSlot(0, INPUT), stock));
    }

    @Test
    void sparseSlotsAndReturnedContainersRemainInTheirPhysicalPositions() {
        var container = new IngredientSpec(Ingredient.of(Items.WATER_BUCKET), 1, InputConsumption.containerReturned());
        var plan = new CountedOperationMaterials.Builder(8, 1)
                .add(MaterialPlan.graphSlot(1, container), new Pool().add(Origin.VIRTUAL, new ItemStack(Items.WATER_BUCKET), 8)).build();
        assertEquals("slot:1", plan.batchMaterials(0, 0, 3).get(0).entryId());
        assertEquals(3, plan.batchMaterials(0, 0, 3).get(0).stack().getCount());
        assertEquals(5, quantity(plan.materials(Origin.VIRTUAL, 3, 5)));
    }

    private static long quantity(List<ItemStack> stacks) { return stacks.stream().mapToLong(ItemStack::getCount).sum(); }
}
