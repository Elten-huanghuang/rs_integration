package com.huanghuang.rsintegration.storage.bd;
import com.huanghuang.rsintegration.reflection.probes.BeyondDimensionsReflection;

import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import com.wintercogs.beyonddimensions.api.dimensionnet.DimensionsNet;
import com.wintercogs.beyonddimensions.api.dimensionnet.UnifiedStorage;
import com.wintercogs.beyonddimensions.api.storage.handler.impl.AbstractUnorderedStackHandler.UiTimestampPolicy;
import com.wintercogs.beyonddimensions.api.storage.key.IStackKey;
import com.wintercogs.beyonddimensions.api.storage.key.KeyAmount;
import com.wintercogs.beyonddimensions.api.storage.key.impl.FluidStackKey;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BeyondDimensionsSnapshotTest extends BootstrapTest {
    private static final StorageBackendId BACKEND = new StorageBackendId("beyonddimensions");

    @Test
    void nanDishDoesNotHideMaterialsBeforeOrAfterItAndKeepsOriginalNbt() throws Exception {
        // The optional mod is absent in headless tests; reproduce its dish NBT on vanilla bread.
        ItemStack bread = dish(FloatTag.valueOf(Float.NaN));
        bread.getOrCreateTag().putInt("Damage", 0);
        String originalNbt = bread.save(new CompoundTag()).toString();
        ItemStack copper = new ItemStack(Items.COPPER_INGOT);
        ItemStack quartz = new ItemStack(Items.QUARTZ);
        List<ItemStack> skipped = new ArrayList<>();

        for (int attempt = 0; attempt < 2; attempt++) {
            var snapshot = BeyondDimensionsSession.readItemSnapshot(BACKEND, List.of(
                    entry(copper, 18), entry(bread, 1), entry(quartz, 8), entry(copper, 2)),
                    (stack, failure) -> {
                        assertTrue(failure.getMessage().contains("NaN"));
                        skipped.add(stack);
                    });

            assertEquals(2, snapshot.items().size());
            assertEquals(20, snapshot.countExact(BeyondDimensionsItemKeys.fromStack(BACKEND, copper)));
            assertEquals(8, snapshot.countExact(BeyondDimensionsItemKeys.fromStack(BACKEND, quartz)));
            assertEquals(originalNbt, bread.save(new CompoundTag()).toString());
            assertEquals(1, bread.getCount());
            assertTrue(Float.isNaN(bread.getTag().getCompound("dish_attribute").getFloat("nutrition")));
        }
        assertEquals(2, skipped.size());
        assertTrue(skipped.stream().allMatch(stack -> stack.is(Items.BREAD)));
    }

    @Test
    void skipsOnlyInvalidVariantAndRetainsFiniteDishNbtAndLongAmounts() throws Exception {
        ItemStack invalid = dish(DoubleTag.valueOf(Double.NaN));
        ItemStack valid = dish(FloatTag.valueOf(4.5f));
        long amount = (long) Integer.MAX_VALUE + 10;
        List<ItemStack> skipped = new ArrayList<>();

        var snapshot = BeyondDimensionsSession.readItemSnapshot(BACKEND,
                List.of(entry(invalid, 2), entry(valid, amount)), (stack, failure) -> skipped.add(stack));

        assertEquals(1, skipped.size());
        assertEquals(1, snapshot.items().size());
        assertEquals(amount, snapshot.countExact(BeyondDimensionsItemKeys.fromStack(BACKEND, valid)));
        assertEquals(valid.getTag(), snapshot.items().get(0).stack().getTag());
        assertThrows(IllegalArgumentException.class, () -> StorageItemKey.fromItemStack(BACKEND, invalid));
    }

    @Test
    void allUnsupportedItemsYieldNoUsableMaterialsWithoutChangingNativeEntries() throws Exception {
        ItemStack bread = dish(FloatTag.valueOf(Float.NaN));
        List<ItemStack> skipped = new ArrayList<>();
        var snapshot = BeyondDimensionsSession.readItemSnapshot(BACKEND,
                List.of(entry(bread, 64)), (stack, failure) -> skipped.add(stack));

        assertTrue(snapshot.items().isEmpty());
        assertEquals(1, skipped.size());
        assertTrue(Float.isNaN(bread.getTag().getCompound("dish_attribute").getFloat("nutrition")));
    }

    @Test
    void nonItemEmptyAndNonPositiveEntriesAreNotIdentityFailures() throws Exception {
        var snapshot = BeyondDimensionsSession.readItemSnapshot(BACKEND, List.of(
                new NativeEntry(new NonItemKey(), 1000), entry(ItemStack.EMPTY, 1),
                entry(dish(FloatTag.valueOf(Float.NaN)), 0), entry(new ItemStack(Items.IRON_INGOT), -1)),
                (stack, failure) -> fail("entries without usable items must not be converted"));

        assertTrue(snapshot.items().isEmpty());
    }

    @Test
    void backendReadFailuresAreNotSilentlyTurnedIntoPartialSuccess() {
        assertThrows(IllegalArgumentException.class, () -> BeyondDimensionsSession.readItemSnapshot(
                BACKEND, new Object(), (stack, failure) -> fail("not an item conversion error")));
        assertThrows(ReflectiveOperationException.class, () -> BeyondDimensionsSession.readItemSnapshot(
                BACKEND, List.of(entry(new ItemStack(Items.COPPER_INGOT), 18), new Object()),
                (stack, failure) -> fail("not an item conversion error")));
    }

    @Test
    void sameSourceReadsOnceAcrossWindowChurnAndClosesTheLastSubscription() throws Exception {
        var network = mock(DimensionsNet.class);
        var storage = new CountedStorage();
        var key = new FluidStackKey(new FluidStack(Fluids.LAVA, 1));
        when(network.getUnifiedStorage()).thenReturn(storage);
        long[] last = new long[128];
        int[] calls = new int[128];
        List<StorageItemSubscription> handles = new ArrayList<>();
        try (var lookup = mockStatic(DimensionsNet.class)) {
            lookup.when(() -> DimensionsNet.getNetFromId(3)).thenReturn(network);
            for (int i = 0; i < calls.length; i++) {
                final int slot = i;
                handles.add(BeyondDimensionsReflection.subscribeItemChanges(network, storage, "3",
                        new StorageItemChangeListener.ReadOnlyView() {
                            @Override public void onChanged(ItemStack stack, long count) { fail("意外的物品变化"); }
                            @Override public void onFluidChanged(FluidStack stack, long count) {
                                assertSame(Fluids.LAVA, stack.getFluid());
                                last[slot] = count;
                                calls[slot]++;
                            }
                        }));
                if (i == 0) storage.setAmountByKey(key, 5);
            }
            int before = storage.queries;
            long amount = (long) Integer.MAX_VALUE + 19;
            storage.setAmountByKey(key, amount);
            assertEquals(1, storage.queries - before);
            for (int i = 0; i < last.length; i++) {
                assertEquals(amount, last[i]);
                assertEquals(i == 0 ? 2 : 1, calls[i]);
            }
            for (int i = 1; i < handles.size(); i++) handles.get(i).close();
            storage.setAmountByKey(key, 0);
            assertEquals(3, calls[0]);
            assertEquals(0, last[0]);
            assertEquals(amount, last[1]);
            handles.get(0).close();
            before = storage.queries;
            storage.setAmountByKey(key, 17);
            assertEquals(before, storage.queries);
        } finally {
            handles.forEach(StorageItemSubscription::close);
        }
    }

    @Test
    void nestedWriteInsideReadInvalidatesEveryWindowWithoutPublishingTheOlderQuantity() throws Exception {
        var network = mock(DimensionsNet.class);
        var storage = new CountedStorage();
        when(network.getUnifiedStorage()).thenReturn(storage);
        var key = new FluidStackKey(new FluidStack(Fluids.LAVA, 1));
        int[] delivered = {0};
        int[] expired = {0};
        var view = new StorageItemChangeListener.ReadOnlyView() {
            @Override public void onChanged(ItemStack stack, long amount) { fail("意外的物品变化"); }
            @Override public void onFluidChanged(FluidStack stack, long amount) { delivered[0]++; }
            @Override public void onInvalidated() { expired[0]++; }
        };
        try (var lookup = mockStatic(DimensionsNet.class)) {
            lookup.when(() -> DimensionsNet.getNetFromId(3)).thenReturn(network);
            try (var first = BeyondDimensionsReflection.subscribeItemChanges(network, storage, "3", view);
                 var second = BeyondDimensionsReflection.subscribeItemChanges(network, storage, "3", view)) {
                storage.afterRead = () -> storage.setAmountByKey(key, 7);
                storage.setAmountByKey(key, 10);
                assertEquals(7, storage.getStackByKey(key).amount());
                assertEquals(0, delivered[0]);
                assertEquals(2, expired[0]);
                assertFalse(first.isValid());
                assertFalse(second.isValid());
            }
        }
    }

    @Test
    void replacementUnderTheSameNetworkIdNeverJoinsTheOldPhysicalSubscription() throws Exception {
        var network = mock(DimensionsNet.class);
        var before = new CountedStorage();
        var after = new CountedStorage();
        var key = new FluidStackKey(new FluidStack(Fluids.WATER, 1));
        List<Long> published = new ArrayList<>();
        var window = new StorageItemChangeListener.ReadOnlyView() {
            @Override public void onChanged(ItemStack stack, long count) { fail("意外的物品变化"); }
            @Override public void onFluidChanged(FluidStack fluid, long count) { published.add(count); }
        };
        try (var lookup = mockStatic(DimensionsNet.class)) {
            lookup.when(() -> DimensionsNet.getNetFromId(3)).thenReturn(network);
            when(network.getUnifiedStorage()).thenReturn(before);
            try (var old = BeyondDimensionsReflection.subscribeItemChanges(network, before, "3", window)) {
                before.setAmountByKey(key, 51);
                assertEquals(List.of(51L), published);
                when(network.getUnifiedStorage()).thenReturn(after);
                assertFalse(old.isValid());
                try (var current = BeyondDimensionsReflection.subscribeItemChanges(network, after, "3", window)) {
                    old.close();
                    before.setAmountByKey(key, 52);
                    after.setAmountByKey(key, 4);
                    assertTrue(current.isValid());
                    assertEquals(List.of(51L, 4L), published);
                }
            }
        }
    }

    public static class CountedStorage extends UnifiedStorage {
        int queries;
        Runnable afterRead;

        CountedStorage() { super(null, UiTimestampPolicy.NONE); }
        @Override public KeyAmount getStackByKey(IStackKey<?> key) {
            queries++;
            KeyAmount before = super.getStackByKey(key);
            if (afterRead != null) {
                var call = afterRead;
                afterRead = null;
                call.run();
            }
            return before;
        }
    }

    private static ItemStack dish(Tag nutrition) {
        ItemStack stack = new ItemStack(Items.BREAD);
        CompoundTag attributes = new CompoundTag();
        attributes.put("nutrition", nutrition);
        stack.getOrCreateTag().put("dish_attribute", attributes);
        return stack;
    }

    @Test
    void extractionFilterSkipsUnrelatedIdentitiesButRetainsRelevantInvalidItemDiagnostics() throws Exception {
        ItemStack invalid = dish(FloatTag.valueOf(Float.NaN));
        var entries = List.of(entry(invalid, 1), entry(new ItemStack(Items.IRON_INGOT), 20));
        List<ItemStack> skipped = new ArrayList<>();
        var filtered = BeyondDimensionsSession.readItemSnapshot(BACKEND, entries,
                Set.of(Items.IRON_INGOT), (stack, failure) -> skipped.add(stack));
        assertEquals(1, filtered.items().size());
        assertTrue(skipped.isEmpty(), "unrelated NBT must not be serialized");

        var relevant = BeyondDimensionsSession.readItemSnapshot(BACKEND, entries,
                Set.of(Items.BREAD), (stack, failure) -> skipped.add(stack));
        assertTrue(relevant.items().isEmpty());
        assertEquals(1, skipped.size());
        assertTrue(Float.isNaN(invalid.getTag().getCompound("dish_attribute").getFloat("nutrition")));
    }

    @Test
    void nativePayloadLookupUsesFirstValidAliasInEachFreshSnapshot() throws Exception {
        ItemStack bare = new ItemStack(Items.REDSTONE_BLOCK);
        ItemStack tagged = bare.copy();
        tagged.setTag(new CompoundTag());
        ItemStack invalid = bare.copy();
        invalid.getOrCreateTag().putDouble("invalid", Double.NaN);
        var request = BeyondDimensionsItemKeys.fromStack(BACKEND, bare);
        List<ItemStack> skipped = new ArrayList<>();

        var first = BeyondDimensionsSession.readItemSnapshot(BACKEND,
                List.of(entry(invalid, 5), entry(bare, 0), entry(tagged, 17), entry(bare, 2)),
                Set.of(Items.REDSTONE_BLOCK), (stack, failure) -> skipped.add(stack));
        assertEquals(19, first.countExact(request));
        assertTrue(first.storedKeyOrRequested(request).backendPayload().contains("tag"));
        assertEquals(1, skipped.size());

        var changed = BeyondDimensionsSession.readItemSnapshot(BACKEND,
                List.of(entry(bare, 2), entry(tagged, 17)), Set.of(Items.REDSTONE_BLOCK),
                (stack, failure) -> fail(failure));
        assertEquals(19, changed.countExact(request));
        assertFalse(changed.storedKeyOrRequested(request).backendPayload().contains("tag"));
        assertTrue(first.storedKeyOrRequested(request).backendPayload().contains("tag"));
    }

    @Test
    void filteredMatchingEqualsFullSnapshotForOrdinaryStrictAndPartialIngredients() throws Exception {
        ItemStack first = new ItemStack(Items.IRON_INGOT);
        first.getOrCreateTag().putString("variant", "first");
        ItemStack second = first.copy();
        second.getOrCreateTag().putString("variant", "second");
        ItemStack gold = new ItemStack(Items.GOLD_INGOT);
        var entries = List.of(entry(first, (long) Integer.MAX_VALUE + 10),
                entry(new ItemStack(Items.STICK), 64), entry(gold, 3), entry(second, 5));
        var full = BeyondDimensionsSession.readItemSnapshot(BACKEND, entries,
                (stack, failure) -> fail(failure));
        var ingredients = List.of(Ingredient.of(Items.GOLD_INGOT, Items.IRON_INGOT),
                net.minecraftforge.common.crafting.StrictNBTIngredient.of(first),
                net.minecraftforge.common.crafting.PartialNBTIngredient.of(Items.IRON_INGOT, first.getTag()));
        for (Ingredient ingredient : ingredients) {
            var filtered = BeyondDimensionsSession.readItemSnapshot(BACKEND, entries,
                    BeyondDimensionsSession.extractionItemTypes(ingredient), (stack, failure) -> fail(failure));
            var expected = full.match(ingredient).items();
            var actual = filtered.match(ingredient).items();
            assertEquals(expected.stream().map(item -> item.key()).toList(),
                    actual.stream().map(item -> item.key()).toList());
            assertEquals(expected.stream().map(item -> item.amount()).toList(),
                    actual.stream().map(item -> item.amount()).toList());
        }
        assertEquals("first", first.getTag().getString("variant"));
    }

    @Test
    void customIngredientDoesNotRestrictExtractionToDisplayItems() throws Exception {
        Ingredient custom = new Ingredient(Stream.of(new Ingredient.ItemValue(new ItemStack(Items.IRON_INGOT)))) {
            @Override public boolean test(ItemStack stack) { return stack.is(Items.GOLD_INGOT); }
        };
        assertNull(BeyondDimensionsSession.extractionItemTypes(custom));
        var snapshot = BeyondDimensionsSession.readItemSnapshot(BACKEND,
                List.of(entry(new ItemStack(Items.IRON_INGOT), 1), entry(new ItemStack(Items.GOLD_INGOT), 2)),
                BeyondDimensionsSession.extractionItemTypes(custom), (stack, failure) -> fail(failure));
        assertEquals(List.of(Items.GOLD_INGOT), snapshot.match(custom).items().stream()
                .map(item -> item.stack().getItem()).toList());
        assertEquals(Set.of(), BeyondDimensionsSession.extractionItemTypes(Ingredient.EMPTY));
    }

    @Test
    void filteredNativeStackIsCopiedOnlyWhenSelected() throws Exception {
        ItemStack source = dish(FloatTag.valueOf(4.5f));
        var key = new NativeItemKey(source);
        assertSame(ItemStack.EMPTY, BeyondDimensionsReflection.keyStack(key, Set.of(Items.IRON_INGOT)));
        ItemStack selected = BeyondDimensionsReflection.keyStack(key, Set.of(Items.BREAD));
        assertNotSame(source, selected);
        selected.getOrCreateTag().putString("changed", "yes");
        assertFalse(source.getTag().contains("changed"));
    }

    private static NativeEntry entry(ItemStack stack, long amount) {
        return new NativeEntry(new NativeItemKey(stack), amount);
    }

    public record NativeEntry(Object key, long amount) {}

    public record NativeItemKey(ItemStack stack) {
        public Class<?> getStackClass() { return ItemStack.class; }
        public ItemStack getReadOnlyStack() { return stack; }
    }

    public static final class NonItemKey {
        public Class<?> getStackClass() { return String.class; }
    }
}
