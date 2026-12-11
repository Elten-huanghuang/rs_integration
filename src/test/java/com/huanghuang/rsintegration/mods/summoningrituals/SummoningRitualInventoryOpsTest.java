package com.huanghuang.rsintegration.mods.summoningrituals;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.summoningrituals.SummoningRitualAltarBatchDelegate.PreparedMaterial;
import com.huanghuang.rsintegration.mods.summoningrituals.SummoningRitualInventoryOps.Inserted;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.items.IItemHandlerModifiable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.huanghuang.rsintegration.mods.summoningrituals.SummoningRitualAltarBatchDelegate.*;
import static com.huanghuang.rsintegration.mods.summoningrituals.SummoningRitualInventoryOps.*;
import static org.junit.jupiter.api.Assertions.*;

class SummoningRitualInventoryOpsTest extends BootstrapTest {

    @Test
    void catalystUsesDynamicLastSlotAndPreservesNbt() {
        FakeHandler handler = handler(3);
        ItemStack catalyst = tagged(Items.STICK, 64, "variant", "ritual");
        List<Inserted> inserted = new ArrayList<>();

        ItemStack remainder = insertCatalyst(handler, catalyst, inserted);

        assertEquals(63, remainder.getCount());
        assertEquals(1, handler.getStackInSlot(2).getCount());
        assertTrue(ItemStack.isSameItemSameTags(catalyst, handler.getStackInSlot(2)));
        assertEquals(1, inserted.get(0).amount());
    }

    @Test
    void materialsMergeSameNbtBeforeUsingEmptySlotAndSupportOverstack() {
        FakeHandler handler = handler(4);
        handler.stacks[0] = tagged(Items.DIAMOND, 400, "grade", "ritual");

        ItemStack remainder = insertMaterial(handler, tagged(Items.DIAMOND, 300, "grade", "ritual"), new ArrayList<>());

        assertTrue(remainder.isEmpty());
        assertEquals(700, handler.getStackInSlot(0).getCount());
        assertTrue(handler.getStackInSlot(1).isEmpty());
    }

    @Test
    void differentNbtDoesNotMerge() {
        FakeHandler handler = handler(3);
        handler.stacks[0] = tagged(Items.DIAMOND, 5, "grade", "old");
        ItemStack incoming = tagged(Items.DIAMOND, 2, "grade", "new");

        ItemStack remainder = insertMaterial(handler, incoming, new ArrayList<>());

        assertTrue(remainder.isEmpty());
        assertEquals(5, handler.getStackInSlot(0).getCount());
        assertEquals(2, handler.getStackInSlot(1).getCount());
        assertTrue(ItemStack.isSameItemSameTags(incoming, handler.getStackInSlot(1)));
    }

    @Test
    void existingCatalystIsReusedAndNeverCountedAsMaterial() {
        FakeHandler handler = handler(3);
        ItemStack catalyst = tagged(Items.NETHER_STAR, 1, "ritual", "ferrous");
        handler.stacks[2] = catalyst.copy();

        List<IngredientSpec> missing = calculateMissing(handler, Ingredient.of(catalyst), List.of(spec(Items.DIAMOND, 2)));

        assertEquals(1, missing.size());
        assertEquals(2, missing.get(0).count());
        assertEquals(DemandRole.CONSUMED, missing.get(0).role());
    }

    @Test
    void sixExecutionBatchRequestsTotalInputsMinusAltarInventoryAndReusesCatalyst() {
        FakeHandler handler = handler(3);
        ItemStack catalyst = new ItemStack(Items.NETHER_STAR);
        handler.stacks[2] = catalyst.copy();
        handler.stacks[0] = new ItemStack(Items.DIAMOND, 4);

        List<IngredientSpec> missing = calculateMissing(handler, Ingredient.of(catalyst), List.of(spec(Items.DIAMOND, 3)), 6);

        assertEquals(1, missing.size());
        assertEquals(14, missing.get(0).count());
        assertEquals(DemandRole.CONSUMED, missing.get(0).role());
    }

    @Test
    void missingCatalystIsPreparedForDynamicCatalystSlot() {
        FakeHandler handler = handler(4);
        ItemStack catalyst = new ItemStack(Items.NETHER_STAR);
        List<IngredientSpec> missing = calculateMissing(handler, Ingredient.of(catalyst), List.of(spec(Items.DIAMOND, 2)), 6);

        assertEquals(DemandRole.CATALYST, missing.get(0).role());
        assertEquals(1, missing.get(0).count());
        assertTrue(insertCatalyst(handler, catalyst.copy(), new ArrayList<>()).isEmpty());
        assertTrue(handler.getStackInSlot(handler.getSlots() - 1).is(Items.NETHER_STAR));
        assertEquals(1, handler.getStackInSlot(handler.getSlots() - 1).getCount());
        assertTrue(handler.getStackInSlot(0).isEmpty());
    }

    @Test
    void materialReservationOrderCannotRouteCatalystAsOrdinaryInput() {
        List<IngredientSpec> required = List.of(spec(Items.DIAMOND, 1, DemandRole.CATALYST), spec(Items.ENDER_PEARL, 8));
        List<ItemStack> ordered = orderMaterials(List.of(new ItemStack(Items.ENDER_PEARL, 8), new ItemStack(Items.DIAMOND)), required);

        assertEquals(Items.DIAMOND, ordered.get(0).getItem());
        assertEquals(Items.ENDER_PEARL, ordered.get(1).getItem());
    }

    @Test
    void recipeCatalystBoneIsOrderedBeforeDiamondMaterial() {
        List<IngredientSpec> required = List.of(spec(Items.BONE, 1, DemandRole.CATALYST), spec(Items.DIAMOND, 1));
        List<PreparedMaterial> ordered = orderPreparedMaterials(
                List.of(new ItemStack(Items.DIAMOND), new ItemStack(Items.BONE)), required, Ingredient.of(Items.BONE));

        assertNotNull(ordered);
        assertEquals(DemandRole.CATALYST, ordered.get(0).spec().role());
        assertEquals(Items.BONE, ordered.get(0).stack().getItem());
        assertEquals(DemandRole.CONSUMED, ordered.get(1).spec().role());
        assertEquals(Items.DIAMOND, ordered.get(1).stack().getItem());
    }

    @Test
    void sixExecutionBatchSupportsOverstackMaterialRequirement() {
        FakeHandler handler = handler(3);
        handler.stacks[0] = new ItemStack(Items.DIAMOND, 50);

        List<IngredientSpec> missing = calculateMissing(handler, Ingredient.EMPTY, List.of(spec(Items.DIAMOND, 100)), 6);

        assertEquals(550, missing.get(0).count());
        assertTrue(insertMaterial(handler, new ItemStack(Items.DIAMOND, missing.get(0).count()), new ArrayList<>()).isEmpty());
        assertEquals(600, handler.getStackInSlot(0).getCount());
    }

    @Test
    void strictCatalystNbtMismatchRequiresReplacement() {
        FakeHandler handler = handler(2);
        handler.stacks[1] = tagged(Items.NETHER_STAR, 1, "ritual", "other");
        ItemStack required = tagged(Items.NETHER_STAR, 1, "ritual", "ferrous");

        List<IngredientSpec> missing = calculateMissing(handler, StrictNBTIngredient.of(required), List.of());

        assertEquals(1, missing.size());
        assertEquals(DemandRole.CATALYST, missing.get(0).role());
    }

    @Test
    void catalystBypassesHandlersThatMisrouteInteractiveInsertion() {
        FakeHandler handler = new FakeHandler(5, 4096, true);
        List<Inserted> inserted = new ArrayList<>();

        assertTrue(insertCatalyst(handler, new ItemStack(Items.GOLD_INGOT), inserted).isEmpty());
        assertTrue(handler.getStackInSlot(4).is(Items.GOLD_INGOT));
        assertTrue(handler.getStackInSlot(0).isEmpty());
        assertEquals(1, inserted.get(0).amount());
    }

    @Test
    void occupiedCatalystCannotBeOverwrittenByAnotherOrder() {
        FakeHandler handler = handler(3);
        handler.stacks[2] = new ItemStack(Items.STICK);
        List<Inserted> inserted = new ArrayList<>();

        ItemStack remainder = insertCatalyst(handler, new ItemStack(Items.BONE), inserted);

        assertTrue(remainder.is(Items.BONE));
        assertTrue(handler.getStackInSlot(2).is(Items.STICK));
        assertTrue(inserted.isEmpty());
    }

    @Test
    void preparationNeverCallsInteractiveInsertOrMutatingSimulation() {
        FakeHandler handler = new FakeHandler(3, 4096) {
            @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                throw new AssertionError("召唤祭坛的 insertItem 会在模拟时写库存，或转入右键启动仪式");
            }
        };
        List<Inserted> inserted = new ArrayList<>();

        assertTrue(insertCatalyst(handler, new ItemStack(Items.BONE), inserted).isEmpty());
        assertTrue(insertMaterial(handler, new ItemStack(Items.DIAMOND, 8), inserted).isEmpty());
        assertEquals(8, handler.getStackInSlot(0).getCount());
        assertTrue(handler.getStackInSlot(2).is(Items.BONE));
    }

    @Test
    void catalystCanBeRecycledWhenNativeExtractionAlwaysReturnsEmpty() {
        FakeHandler handler = new FakeHandler(3, 4096) {
            @Override public ItemStack extractItem(int slot, int amount, boolean simulate) { return ItemStack.EMPTY; }
        };
        ItemStack catalyst = tagged(Items.STICK, 1, "ritual", "A");
        handler.stacks[2] = catalyst.copy();

        List<ItemStack> preview = extractSlot(handler, 2, true);
        assertEquals(1, preview.size());
        assertTrue(ItemStack.matches(catalyst, preview.get(0)));
        assertTrue(ItemStack.matches(catalyst, handler.getStackInSlot(2)));

        List<ItemStack> extracted = extractSlot(handler, 2, false);
        assertEquals(1, extracted.size());
        assertTrue(ItemStack.matches(catalyst, extracted.get(0)));
        assertTrue(handler.getStackInSlot(2).isEmpty());
    }

    @Test
    void compressedMaterialsAreCountedMergedAndRolledBackWithoutDisplayNbt() {
        FakeHandler handler = handler(3);
        ItemStack material = tagged(Items.DIAMOND, 1, "grade", "ritual");
        handler.stacks[0] = compressed(material, 400, null);

        List<IngredientSpec> missing = calculateMissing(handler, Ingredient.EMPTY,
                List.of(new IngredientSpec(StrictNBTIngredient.of(material), 500)));
        assertEquals(100, missing.get(0).count());
        List<Inserted> inserted = new ArrayList<>();
        assertTrue(insertMaterial(handler, material.copyWithCount(100), inserted).isEmpty());
        assertEquals(500, stackInSlot(handler, 0).getCount());
        ItemStack reloaded = ItemStack.of(handler.getStackInSlot(0).save(new CompoundTag()));
        assertEquals(1, reloaded.getCount());
        assertEquals(500, reloaded.getTag().getInt("YuushaAmount"));
        assertTrue(handler.getStackInSlot(1).isEmpty());

        List<ItemStack> recovered = rollbackInsertions(handler, inserted);
        assertEquals(100, recovered.stream().mapToInt(ItemStack::getCount).sum());
        ItemStack restored = stackInSlot(handler, 0);
        assertEquals(400, restored.getCount());
        assertTrue(ItemStack.isSameItemSameTags(material, restored));
        assertFalse(restored.getTag().contains("YuushaAmount"));
    }

    @Test
    void compressedNamedMaterialPreservesOriginalNbtAcrossPlanningAndRecycling() {
        FakeHandler handler = handler(3);
        ItemStack material = tagged(Items.DIAMOND, 1, "grade", "ritual");
        material.setHoverName(Component.literal("祝福钻石"));
        String originalName = Component.Serializer.toJson(material.getHoverName());
        handler.stacks[0] = compressed(material, 400, originalName);

        List<IngredientSpec> missing = calculateMissing(handler,
                List.of(new IngredientSpec(StrictNBTIngredient.of(material), 500)), Ingredient.EMPTY);
        assertEquals(100, missing.get(0).count());
        assertTrue(insertMaterial(handler, material.copyWithCount(100), new ArrayList<>()).isEmpty());
        assertEquals(originalName, handler.getStackInSlot(0).getTag().getString("srfix_original_name"));

        List<ItemStack> preview = extractSlot(handler, 0, true);
        assertEquals(500, preview.stream().mapToInt(ItemStack::getCount).sum());
        assertTrue(preview.stream().allMatch(s -> ItemStack.isSameItemSameTags(material, s)));
        assertEquals(500, handler.getStackInSlot(0).getTag().getInt("YuushaAmount"));
        List<ItemStack> recycled = extractSlot(handler, 0, false);
        assertEquals(500, recycled.stream().mapToInt(ItemStack::getCount).sum());
        assertTrue(recycled.stream().allMatch(s -> ItemStack.isSameItemSameTags(material, s)));
        assertTrue(handler.getStackInSlot(0).isEmpty());
    }

    private static FakeHandler handler(int slots) { return new FakeHandler(slots, 4096); }
    private static IngredientSpec spec(Item item, int count) { return new IngredientSpec(Ingredient.of(item), count); }
    private static IngredientSpec spec(Item item, int count, DemandRole role) {
        return new IngredientSpec(Ingredient.of(item), count, role);
    }

    private static ItemStack tagged(Item item, int count, String key, String value) {
        ItemStack stack = new ItemStack(item, count);
        stack.getOrCreateTag().putString(key, value);
        return stack;
    }

    private static ItemStack compressed(ItemStack base, int amount, String originalName) {
        ItemStack stack = base.copy();
        stack.getOrCreateTag().putInt("YuushaAmount", amount);
        if (originalName != null) stack.getOrCreateTag().putString("srfix_original_name", originalName);
        stack.setHoverName(Component.literal("压缩数量"));
        return stack;
    }

    private static class FakeHandler implements IItemHandlerModifiable {
        private final ItemStack[] stacks;
        private final int limit;
        private final boolean misrouteLastSlot;

        private FakeHandler(int slots, int limit) { this(slots, limit, false); }

        private FakeHandler(int slots, int limit, boolean misrouteLastSlot) {
            this.stacks = new ItemStack[slots];
            this.limit = limit;
            this.misrouteLastSlot = misrouteLastSlot;
            Arrays.fill(stacks, ItemStack.EMPTY);
        }

        @Override public int getSlots() { return stacks.length; }
        @Override public ItemStack getStackInSlot(int slot) { return stacks[slot]; }
        @Override public int getSlotLimit(int slot) { return limit; }
        @Override public boolean isItemValid(int slot, ItemStack stack) { return true; }
        @Override public void setStackInSlot(int slot, ItemStack stack) { stacks[slot] = stack.copy(); }

        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (stack.isEmpty()) return ItemStack.EMPTY;
            int target = misrouteLastSlot && slot == stacks.length - 1 && !simulate ? 0 : slot;
            ItemStack current = stacks[target];
            if (!current.isEmpty() && !ItemStack.isSameItemSameTags(current, stack)) return stack.copy();
            int room = current.isEmpty() ? limit : Math.max(0, limit - current.getCount());
            int accepted = Math.min(room, stack.getCount());
            if (!simulate && accepted > 0) {
                if (current.isEmpty()) stacks[target] = stack.copyWithCount(accepted);
                else current.grow(accepted);
            }
            return accepted == stack.getCount() ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - accepted);
        }

        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
            ItemStack current = stacks[slot];
            if (current.isEmpty() || amount <= 0) return ItemStack.EMPTY;
            int count = Math.min(amount, current.getCount());
            ItemStack result = current.copyWithCount(count);
            if (!simulate) {
                current.shrink(count);
                if (current.isEmpty()) stacks[slot] = ItemStack.EMPTY;
            }
            return result;
        }
    }
}
