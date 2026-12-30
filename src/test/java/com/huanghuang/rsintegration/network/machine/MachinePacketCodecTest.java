package com.huanghuang.rsintegration.network.machine;

import com.huanghuang.rsintegration.machine.bd.BeyondDimensionsMachineOperations;
import com.huanghuang.rsintegration.machine.MachineState;
import com.huanghuang.rsintegration.machine.MachineStatus;
import com.huanghuang.rsintegration.machine.MachineStatusKey;
import com.huanghuang.rsintegration.machine.client.data.MachineStatusCache;
import com.huanghuang.rsintegration.network.machine.client.MachineStatusDeltaClientPacketHandler;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.apiimpl.util.ItemStackList;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.huanghuang.rsintegration.network.binding.MachineRenamePacket;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ModIds;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.SmithingMenu;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;

class MachinePacketCodecTest extends BootstrapTest {
    @Test
    void dimensionChangeRestoresUnchangedStatusesAndRemovesStaleBindingsOnlyForThatPlayer() {
        var overworld = ResourceLocation.parse("minecraft:overworld");
        var nether = ResourceLocation.parse("minecraft:the_nether");
        var home = new MachineStatusKey(overworld, BlockPos.ZERO);
        var away = new MachineStatusKey(nether, BlockPos.ZERO);
        var stale = new MachineStatusKey(overworld, BlockPos.ZERO.above());
        var other = new MachineStatusKey(ResourceLocation.parse("minecraft:the_end"), BlockPos.ZERO);
        var ready = new MachineStatus(MachineState.HAS_OUTPUT, 40, 40,
                ItemStack.EMPTY, new ItemStack(Items.IRON_INGOT), ItemStack.EMPTY);
        var working = new MachineStatus(MachineState.WORKING, 10, 40,
                ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY);
        var before = Map.of(home, ready, away, working, stale, working, other, ready);
        var after = Map.of(home, ready, away, working, other, ready);
        var player = new MachineStatusDeltaPublisher();
        var spectator = new MachineStatusDeltaPublisher();
        var sequence = new AtomicLong();
        var cache = MachineStatusCache.getInstance();
        MachineStatusDeltaClientPacketHandler.register();
        cache.clear();
        try {
            player.publish(before, sequence::incrementAndGet, ClientPacketBridge::dispatch);
            spectator.publish(before, sequence::incrementAndGet, ignored -> {});
            cache.remove(overworld, home.pos());
            player.invalidateDimension(overworld);
            player.invalidateDimension(nether);
            List<MachineStatusDeltaPacket> sent = new ArrayList<>();
            spectator.publish(before, sequence::incrementAndGet, sent::add);
            assertTrue(sent.isEmpty());
            assertThrows(IllegalStateException.class, () -> player.publish(after, sequence::incrementAndGet,
                    packet -> { throw new IllegalStateException("模拟切换维度后发送失败"); }));
            player.publish(after, sequence::incrementAndGet, sent::add);
            player.publish(after, sequence::incrementAndGet, sent::add);
            assertEquals(1, sent.size());
            assertEquals(3, sent.get(0).entries().size());
            assertTrue(sent.get(0).entries().stream().noneMatch(entry -> entry.dim().equals(other.dimension())));
            ClientPacketBridge.dispatch(sent.get(0));
            after.forEach((key, status) -> assertEquals(status, cache.get(key.dimension(), key.pos())));
            assertEquals(MachineStatus.UNKNOWN, cache.get(overworld, stale.pos()));
        } finally {
            cache.clear();
        }
    }

    @Test
    void statusBatchesRetryOnlyUnsentChangesAndApplyInSequence() {
        var publisher = new MachineStatusDeltaPublisher();
        var sequence = new AtomicLong(75);
        var dim = ResourceLocation.parse("minecraft:overworld");
        var stale = new MachineStatusKey(dim, new BlockPos(-1, 64, 0));
        var ready = new MachineStatus(MachineState.HAS_OUTPUT, 1, 1,
                ItemStack.EMPTY, new ItemStack(Items.IRON_INGOT), ItemStack.EMPTY);
        var current = new LinkedHashMap<MachineStatusKey, MachineStatus>();
        for (int i = 0; i < 4096; i++) current.put(new MachineStatusKey(dim, new BlockPos(i, 64, 0)), ready);
        List<MachineStatusDeltaPacket> sent = new ArrayList<>();
        publisher.publish(Map.of(stale, ready), sequence::incrementAndGet, sent::add);
        assertThrows(IllegalStateException.class, () -> publisher.publish(current, sequence::incrementAndGet,
                packet -> {
                    if (sent.size() == 2) throw new IllegalStateException("模拟最后一批发送失败");
                    sent.add(packet);
                }));
        publisher.publish(current, sequence::incrementAndGet, sent::add);
        publisher.publish(current, sequence::incrementAndGet, sent::add);
        assertEquals(List.of(76L, 77L, 79L), sent.stream().map(MachineStatusDeltaPacket::sequence).toList());
        assertEquals(List.of(1, 4096, 1), sent.stream().map(p -> p.entries().size()).toList());
        assertEquals(List.of(MachineStatusDeltaPacket.Entry.removed(dim, stale.pos())), sent.get(2).entries());

        MachineStatusDeltaClientPacketHandler.register();
        var cache = MachineStatusCache.getInstance();
        cache.clear();
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var packet : sent) {
                buf.clear();
                packet.encode(buf);
                var decoded = MachineStatusDeltaPacket.decode(buf);
                assertEquals(0, buf.readableBytes());
                assertEquals(packet.sequence(), decoded.sequence());
                assertEquals(packet.entries(), decoded.entries());
                ClientPacketBridge.dispatch(decoded);
            }
            ClientPacketBridge.dispatch(sent.get(0));
            assertEquals(MachineStatus.UNKNOWN, cache.get(dim, stale.pos()));
            current.forEach((key, status) -> assertEquals(status, cache.get(dim, key.pos())));
        } finally {
            cache.clear();
            buf.release();
        }
    }

    @Test
    void removalOnlyBatchPreservesAll4097Entries() {
        var publisher = new MachineStatusDeltaPublisher();
        var sequence = new AtomicLong();
        var dim = ResourceLocation.parse("minecraft:overworld");
        var current = new LinkedHashMap<MachineStatusKey, MachineStatus>();
        for (int i = 0; i < 4097; i++) {
            current.put(new MachineStatusKey(dim, new BlockPos(i, 64, 0)), MachineStatus.UNKNOWN);
        }
        publisher.publish(current, sequence::incrementAndGet, ignored -> {});
        List<MachineStatusDeltaPacket> removed = new ArrayList<>();
        publisher.publish(Map.of(), sequence::incrementAndGet, removed::add);
        assertEquals(List.of(4096, 1), removed.stream().map(p -> p.entries().size()).toList());
        assertEquals(List.of(3L, 4L), removed.stream().map(MachineStatusDeltaPacket::sequence).toList());
        for (var packet : removed) {
            for (var entry : packet.entries()) {
                assertTrue(entry.removed());
                assertEquals(MachineStatus.UNKNOWN, current.remove(new MachineStatusKey(entry.dim(), entry.pos())));
            }
        }
        assertTrue(current.isEmpty());
    }

    @Test
    void statusPacketsRejectInvalidCountsAndStillReadLegacyPayloads() {
        var entry = MachineStatusDeltaPacket.Entry.removed(ResourceLocation.parse("minecraft:overworld"), BlockPos.ZERO);
        assertThrows(IllegalArgumentException.class,
                () -> new MachineStatusDeltaPacket(Collections.nCopies(4097, entry)));
        var entries = new ArrayList<>(List.of(entry));
        var packet = new MachineStatusDeltaPacket(entries);
        entries.clear();
        assertEquals(List.of(entry), packet.entries());
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (int count : new int[]{-1, 4097}) {
                buf.clear();
                buf.writeVarInt(count);
                assertThrows(IllegalArgumentException.class, () -> MachineStatusDeltaPacket.decode(buf));
            }
            buf.clear();
            buf.writeVarInt(1).writeResourceLocation(entry.dim()).writeBlockPos(entry.pos()).writeBoolean(true);
            var decoded = MachineStatusDeltaPacket.decode(buf);
            assertEquals(0L, decoded.sequence());
            assertEquals(List.of(entry), decoded.entries());
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    @Test
    void roundTripsChunkHeaderAndStableEndpointId() {
        UUID bookId = UUID.randomUUID();
        MachineEndpointId endpointId = MachineEndpointId.create();
        BindingInfo binding = new BindingInfo(
                "example:terminal",
                new ResourceLocation("minecraft", "overworld"),
                new BlockPos(4, 65, -9),
                "block.example.machine",
                "Machine",
                "example:machine",
                null,
                bookId,
                endpointId, "北侧机器");
        RSBindingSyncPacket original =
                new RSBindingSyncPacket(List.of(binding), 42L, 1, 3);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        original.encode(buffer);
        RSBindingSyncPacket decoded = RSBindingSyncPacket.decode(buffer);

        assertEquals(42L, decoded.generation());
        assertEquals(1, decoded.chunkIndex());
        assertEquals(3, decoded.totalChunks());
        assertEquals(bookId, decoded.bindings().get(0).bindingBookId());
        assertEquals(endpointId, decoded.bindings().get(0).endpointId());
        assertEquals("北侧机器", decoded.bindings().get(0).customName());
    }

    @Test
    void dimensionAndPositionRoundTrip() {
        UnbindMachinePacket packet = new UnbindMachinePacket(
                new ResourceLocation("minecraft", "the_nether"),
                new BlockPos(-12345, 87, 654321));
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        packet.encode(buffer);
        UnbindMachinePacket decoded = UnbindMachinePacket.decode(buffer);

        assertEquals(packet.dim(), decoded.dim());
        assertEquals(packet.pos(), decoded.pos());
    }

    @Test
    void renameRequestRoundTripsTheExactBindingAndResetName() {
        UUID bookId = UUID.randomUUID();
        MachineEndpointId endpointId = MachineEndpointId.create();
        for (String name : List.of("一楼熔炉", "")) {
            MachineRenamePacket packet = new MachineRenamePacket(bookId, endpointId, name);
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                MachineRenamePacket.encode(packet, buffer);
                assertEquals(packet, MachineRenamePacket.decode(buffer));
                assertEquals(0, buffer.readableBytes());
            } finally {
                buffer.release();
            }
        }
    }

    @Test
    void roundTripsFavoritesAndAutomationBlocklist() {
        MachineFavoriteKey favorite = key(1);
        MachineFavoriteKey blocked = key(2);
        MachineFavoritesSyncPacket original =
                new MachineFavoritesSyncPacket(List.of(favorite), List.of(blocked), Map.of(favorite, -7, blocked, 10));
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        MachineFavoritesSyncPacket.encode(original, buffer);
        MachineFavoritesSyncPacket decoded = MachineFavoritesSyncPacket.decode(buffer);

        assertEquals(List.of(favorite), decoded.favorites());
        assertEquals(List.of(blocked), decoded.blocked());
        assertEquals(original.priorities(), decoded.priorities());
        var adjust = new MachineAutomationBlockTogglePacket(favorite, -1);
        MachineAutomationBlockTogglePacket.encode(adjust, buffer);
        assertEquals(adjust, MachineAutomationBlockTogglePacket.decode(buffer));
        buffer.release();
    }

    @Test
    void priorityDeltaHasOnlyOneKeyAndCanClearPriority() {
        var machine = key(11);
        for (int amount : new int[]{-99, 0, 13, 99}) {
            var packet = MachineFavoritesSyncPacket.priorityUpdate(machine, amount);
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                MachineFavoritesSyncPacket.encode(packet, buffer);
                var full = new MachineFavoritesSyncPacket(List.of(key(1), key(2)),
                        List.of(key(3), key(4)), Map.of(machine, 13, key(5), 8));
                FriendlyByteBuf fullBuffer = new FriendlyByteBuf(Unpooled.buffer());
                try {
                    MachineFavoritesSyncPacket.encode(full, fullBuffer);
                    assertTrue(buffer.readableBytes() < fullBuffer.readableBytes());
                    assertEquals(full, MachineFavoritesSyncPacket.decode(fullBuffer));
                } finally {
                    fullBuffer.release();
                }
                assertEquals(packet, MachineFavoritesSyncPacket.decode(buffer));
                assertEquals(0, buffer.readableBytes());
            } finally {
                buffer.release();
            }
        }
    }

    @Test
    void roundTripsBoxSelectionKeysAndDesiredState() {
        ResourceLocation overworld = new ResourceLocation("minecraft", "overworld");
        MachineFavoriteKey first = new MachineFavoriteKey(
                overworld, new BlockPos(1, 64, 2), "example||block.example.first");
        MachineFavoriteKey second = new MachineFavoriteKey(
                overworld, new BlockPos(3, 64, 4), "example||block.example.second");
        MachineAutomationBlockBatchPacket original =
                new MachineAutomationBlockBatchPacket(List.of(first, second), true);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        MachineAutomationBlockBatchPacket.encode(original, buffer);
        MachineAutomationBlockBatchPacket decoded =
                MachineAutomationBlockBatchPacket.decode(buffer);

        assertEquals(List.of(first, second), decoded.keys());
        assertTrue(decoded.blocked());
    }

    @Test
    void collectRequestPreservesTheSelectedBinding() {
        MachineCollectPacket request = new MachineCollectPacket(
                ResourceLocation.parse("minecraft:overworld"), new BlockPos(1, 64, 2),
                UUID.randomUUID(), MachineEndpointId.create(), true);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            request.encode(buffer);
            assertEquals(request, MachineCollectPacket.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    void recipeOpenDoesNotPrefillFromRsWhenTheTargetHasABdBinding() {
        ServerPlayer player = mock(ServerPlayer.class);
        ModList mods = mock(ModList.class);
        ResourceLocation dim = ResourceLocation.parse("minecraft:overworld");
        BlockPos bdMachine = new BlockPos(1, 64, 2);
        BlockPos rsMachine = new BlockPos(3, 64, 4);
        try (var modList = mockStatic(ModList.class);
             var bdBindings = mockStatic(BeyondDimensionsMachineOperations.class)) {
            modList.when(ModList::get).thenReturn(mods);
            when(mods.isLoaded(ModIds.BEYOND_DIMENSIONS)).thenReturn(true);
            when(mods.isLoaded(ModIds.REFINED_STORAGE)).thenReturn(true);
            bdBindings.when(() -> BeyondDimensionsMachineOperations.hasBinding(player, dim, bdMachine))
                    .thenReturn(true);

            assertFalse(OpenBoundMachineGuiPacket.allowsRsPrefill(player, dim, bdMachine));
            assertTrue(OpenBoundMachineGuiPacket.allowsRsPrefill(player, dim, rsMachine));
            when(mods.isLoaded(ModIds.REFINED_STORAGE)).thenReturn(false);
            assertFalse(OpenBoundMachineGuiPacket.allowsRsPrefill(player, dim, rsMachine));
        }
    }

    @Nested
    class MachinePrefillValidationTest {
        @Test
        void stonecutterDoesNotMergeAlternativeItems() {
            try (var fixture = new PrefillFixture(new ItemStack(Items.STONE, 5),
                    new ItemStack(Items.ANDESITE, 7))) {
                fixture.ingredients(Ingredient.of(Items.STONE, Items.ANDESITE));
                fixture.fillStonecutter();

                fixture.assertOnlyOneVariantExtracted();
            }
        }

        @Test
        void stonecutterDoesNotMergeDifferentNbt() {
            ItemStack first = new ItemStack(Items.STONE, 5);
            first.getOrCreateTag().putString("variant", "first");
            ItemStack second = new ItemStack(Items.STONE, 7);
            second.getOrCreateTag().putString("variant", "second");
            try (var fixture = new PrefillFixture(first, second)) {
                fixture.fillStonecutter();

                fixture.assertOnlyOneVariantExtracted();
            }
        }

        @Test
        void stonecutterTopUpPreservesExistingVariant() {
            ItemStack existing = new ItemStack(Items.STONE, 10);
            existing.getOrCreateTag().putString("variant", "kept");
            try (var fixture = new PrefillFixture(new ItemStack(Items.ANDESITE, 7),
                    new ItemStack(Items.STONE, 5), existing.copyWithCount(3))) {
                fixture.ingredients(Ingredient.of(Items.STONE, Items.ANDESITE));
                fixture.input.set(existing.copy());
                fixture.fillStonecutter();

                assertEquals(13, fixture.input.getItem().getCount());
                assertTrue(ItemStack.isSameItemSameTags(existing, fixture.input.getItem()));
                assertEquals(3, fixture.extracted.stream().mapToInt(ItemStack::getCount).sum());
            }
        }

        @Test
        void stonecutterHonorsSlotRejectionBeforeExtraction() {
            try (var fixture = new PrefillFixture(new ItemStack(Items.STONE, 5))) {
                fixture.accepts = stack -> false;
                fixture.fillStonecutter();

                assertTrue(fixture.input.getItem().isEmpty());
                assertTrue(fixture.extracted.isEmpty());
            }
        }

        @Test
        void stonecutterHonorsActualItemStackLimit() {
            try (var fixture = new PrefillFixture(new ItemStack(Items.ENDER_PEARL, 40))) {
                fixture.ingredients(Ingredient.of(Items.STONE, Items.ENDER_PEARL));
                fixture.fillStonecutter();

                assertEquals(16, fixture.input.getItem().getCount());
                assertEquals(16, fixture.extracted.get(0).getCount());
            }
        }

        @Test
        void stonecutterHonorsSlotCapacityWhenToppingUp() {
            try (var fixture = new PrefillFixture(new ItemStack(Items.STONE, 40))) {
                fixture.limit = 8;
                fixture.input.set(new ItemStack(Items.STONE, 6));
                fixture.fillStonecutter();

                assertEquals(8, fixture.input.getItem().getCount());
                assertEquals(2, fixture.extracted.get(0).getCount());
            }
        }

        @Test
        void stonecutterRejectsOtherRecipeTypes() {
            try (var fixture = new PrefillFixture(new ItemStack(Items.STONE, 5))) {
                doReturn(RecipeType.CRAFTING).when(fixture.recipe).getType();
                fixture.fillStonecutter();

                assertTrue(fixture.extracted.isEmpty());
            }
        }

        @Test
        void smithingChecksEachSlotBeforeExtraction() {
            try (var fixture = new PrefillFixture(new ItemStack(Items.STONE, 5))) {
                SmithingMenu menu = mock(SmithingMenu.class);
                fixture.player.containerMenu = menu;
                doReturn(RecipeType.SMITHING).when(fixture.recipe).getType();
                fixture.ingredients(Ingredient.of(Items.STONE), Ingredient.of(Items.STONE),
                        Ingredient.of(Items.STONE));
                fixture.accepts = stack -> false;
                when(menu.getSlot(0)).thenReturn(fixture.input);
                Slot base = new Slot(new SimpleContainer(1), 0, 0, 0);
                when(menu.getSlot(1)).thenReturn(base);
                when(menu.getSlot(2)).thenReturn(fixture.input);

                OpenBoundMachineGuiRsPrefill.prefillSmithingTable(
                        fixture.player, fixture.level, PrefillFixture.RECIPE_ID, null);

                assertTrue(fixture.input.getItem().isEmpty());
                assertEquals(1, base.getItem().getCount());
                assertEquals(1, fixture.extracted.size());
            }
        }

        @Test
        void smithingRejectsOtherRecipeTypes() {
            try (var fixture = new PrefillFixture(new ItemStack(Items.STONE, 5))) {
                fixture.player.containerMenu = mock(SmithingMenu.class);
                fixture.ingredients(Ingredient.of(Items.STONE), Ingredient.of(Items.STONE),
                        Ingredient.of(Items.STONE));

                OpenBoundMachineGuiRsPrefill.prefillSmithingTable(
                        fixture.player, fixture.level, PrefillFixture.RECIPE_ID, null);

                assertTrue(fixture.extracted.isEmpty());
            }
        }
    }

    private static final class PrefillFixture implements AutoCloseable {
        private static final ResourceLocation RECIPE_ID = new ResourceLocation("test", "prefill");
        final ServerPlayer player = mock(ServerPlayer.class);
        final ServerLevel level = mock(ServerLevel.class);
        final Recipe<?> recipe = mock(Recipe.class);
        final List<ItemStack> extracted = new ArrayList<>();
        Predicate<ItemStack> accepts = stack -> true;
        int limit = 64;
        final Slot input = new Slot(new SimpleContainer(1), 0, 0, 0) {
            @Override
            public boolean mayPlace(ItemStack stack) { return accepts.test(stack); }

            @Override
            public int getMaxStackSize() { return limit; }
        };
        final MockedStatic<RSIntegrationNetwork> networks = mockStatic(RSIntegrationNetwork.class);
        final MockedStatic<CraftStorageEndpoints> endpoints = mockStatic(CraftStorageEndpoints.class);

        PrefillFixture(ItemStack... stock) {
            INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
            CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
            ItemStackList cache = new ItemStackList();
            for (ItemStack stack : stock) cache.add(stack, stack.getCount());
            when(network.getItemStorageCache().getList()).thenReturn(cache);
            networks.when(() -> RSIntegrationNetwork.resolveNetworkFromPlayer(player)).thenReturn(network);
            endpoints.when(() -> CraftStorageEndpoints.fromResolvedNetwork(network)).thenReturn(endpoint);
            endpoints.when(() -> CraftStorageEndpoints.extractExact(eq(endpoint), eq(player), any(),
                    anyInt(), eq(false))).thenAnswer(call -> {
                ItemStack stack = call.getArgument(2);
                ItemStack result = stack.copyWithCount(call.getArgument(3));
                extracted.add(result.copy());
                return result;
            });
            RecipeManager manager = mock(RecipeManager.class);
            when(level.getRecipeManager()).thenReturn(manager);
            doReturn(Optional.of(recipe)).when(manager).byKey(RECIPE_ID);
            doReturn(RecipeType.STONECUTTING).when(recipe).getType();
            ingredients(Ingredient.of(Items.STONE));
            StonecutterMenu menu = mock(StonecutterMenu.class);
            player.containerMenu = menu;
            when(menu.getSlot(0)).thenReturn(input);
        }

        void ingredients(Ingredient... values) {
            when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, values));
        }

        void fillStonecutter() {
            OpenBoundMachineGuiRsPrefill.prefillStonecutterMenu(player, level, RECIPE_ID);
        }

        void assertOnlyOneVariantExtracted() {
            assertEquals(1, extracted.size());
            assertTrue(ItemStack.isSameItemSameTags(input.getItem(), extracted.get(0)));
            assertEquals(extracted.get(0).getCount(), input.getItem().getCount());
        }

        @Override
        public void close() {
            endpoints.close();
            networks.close();
        }
    }

    private static MachineFavoriteKey key(int index) {
        return new MachineFavoriteKey(new ResourceLocation("minecraft", "overworld"),
                new BlockPos(index, 64, -index), "block.example.machine_" + index);
    }
}
