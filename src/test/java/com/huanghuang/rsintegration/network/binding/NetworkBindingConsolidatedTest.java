package com.huanghuang.rsintegration.network.binding;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.machine.FurnaceMachineAccess;
import com.huanghuang.rsintegration.network.binding.MachineBindingService.PlayerEndpoint;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.CuriosAccess;
import ironfurnaces.tileentity.furnaces.BlockIronFurnaceTileBase;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class NetworkBindingConsolidatedTest {
    @Nested
    class BindingScanCacheTest extends BootstrapTest {
        @AfterEach
        void clearCache() {
            AltarBindingRegistry.invalidateScanCache();
            AltarBindingRegistry.registerStorageAvailabilityCheck((reference, player) -> false);
        }

        @Test
        void storageAvailabilityRefreshesAfterTwentyTicksOrExplicitInvalidation() {
            var env = RsiTestKit.mockEnv();
            ItemStack book = new ItemStack(Items.BOOK);
            env.inventory().items.set(0, book);
            AtomicBoolean storageAvailable = new AtomicBoolean(true);
            AltarBindingRegistry.registerStorageAvailabilityCheck(
                    (reference, player) -> storageAvailable.get());
            CompoundTag data = new CompoundTag();
            data.putInt("networkId", 1);
            AltarBindingRegistry.bind(env.playerId(), Level.OVERWORLD, BlockPos.ZERO,
                    new AltarBinding(AltarBinding.BD_NETWORK, Component.empty(), data));
            var entry = new BindingStorage.BindingEntry(Level.OVERWORLD.location(), BlockPos.ZERO,
                    "custom_gui", "minecraft:chest", null);
            try (var bindings = mockStatic(BindingStorage.class);
                 var curios = mockStatic(CuriosAccess.class)) {
                bindings.when(() -> BindingStorage.getBindings(env.server(), book)).thenReturn(List.of(entry));
                when(env.level().getGameTime()).thenReturn(100L);
                assertTrue(AltarBindingRegistry.hasAnyBindingForType(env.player(), ModType.CUSTOM_GUI));
                storageAvailable.set(false);
                assertTrue(AltarBindingRegistry.hasAnyBindingForType(env.player(), ModType.CUSTOM_GUI));
                bindings.verify(() -> BindingStorage.getBindings(env.server(), book), times(1));

                when(env.level().getGameTime()).thenReturn(119L);
                assertTrue(AltarBindingRegistry.hasAnyBindingForType(env.player(), ModType.CUSTOM_GUI));
                bindings.verify(() -> BindingStorage.getBindings(env.server(), book), times(1));

                when(env.level().getGameTime()).thenReturn(120L);
                assertFalse(AltarBindingRegistry.hasAnyBindingForType(env.player(), ModType.CUSTOM_GUI));
                bindings.verify(() -> BindingStorage.getBindings(env.server(), book), times(2));
                storageAvailable.set(true);
                AltarBindingRegistry.invalidateScanCache();
                assertTrue(AltarBindingRegistry.hasAnyBindingForType(env.player(), ModType.CUSTOM_GUI));
                bindings.verify(() -> BindingStorage.getBindings(env.server(), book), times(3));

                storageAvailable.set(false);
                when(env.level().getGameTime()).thenReturn(99L);
                assertFalse(AltarBindingRegistry.hasAnyBindingForType(env.player(), ModType.CUSTOM_GUI));
                bindings.verify(() -> BindingStorage.getBindings(env.server(), book), times(4));
            } finally {
                AltarBindingRegistry.unbindAll(Level.OVERWORLD, BlockPos.ZERO);
            }
        }

        @Test
        void inventoryAndBindingChangesInvalidateWithinTheSameTick() {
            var env = RsiTestKit.mockEnv();
            ItemStack book = new ItemStack(Items.BOOK);
            env.inventory().items.set(0, book);
            try (var bindings = mockStatic(BindingStorage.class);
                 var curios = mockStatic(CuriosAccess.class)) {
                bindings.when(() -> BindingStorage.getBindings(env.server(), book)).thenReturn(List.of());
                assertFalse(AltarBindingRegistry.hasAnyBindingForType(env.player(), ModType.CUSTOM_GUI));
                assertFalse(AltarBindingRegistry.hasAnyBindingForType(env.player(), ModType.CUSTOM_GUI));
                bindings.verify(() -> BindingStorage.getBindings(env.server(), book), times(1));

                env.inventory().setChanged();
                assertFalse(AltarBindingRegistry.hasAnyBindingForType(env.player(), ModType.CUSTOM_GUI));
                bindings.verify(() -> BindingStorage.getBindings(env.server(), book), times(2));

                AltarBindingRegistry.bind(env.playerId(), Level.OVERWORLD, BlockPos.ZERO,
                        new AltarBinding(AltarBinding.BD_NETWORK, Component.empty(), new CompoundTag()));
                assertFalse(AltarBindingRegistry.hasAnyBindingForType(env.player(), ModType.CUSTOM_GUI));
                bindings.verify(() -> BindingStorage.getBindings(env.server(), book), times(3));
            } finally {
                AltarBindingRegistry.unbindAll(Level.OVERWORLD, BlockPos.ZERO);
            }
        }
    }

    @Nested
    class BindingGuiChunkAccessTest extends BootstrapTest {
        private static final BlockPos ALTAR = new BlockPos(-4, 129, -35);

        @Test
        void unloadedMachineGuiProbeDoesNotReadOrLoadItsBlock() {
            Level level = mock(Level.class);
            when(level.hasChunkAt(ALTAR)).thenReturn(false);
            when(level.getBlockState(ALTAR)).thenReturn(Blocks.CHEST.defaultBlockState());

            assertFalse(BindingEventHandler.supportsGuiAt(level, ALTAR));

            verify(level, never()).getBlockState(ALTAR);
            verify(level, never()).getBlockEntity(ALTAR);
        }

        @Test
        void loadedMachineRetainsItsRegisteredGuiCapability() {
            Level level = mock(Level.class);
            when(level.hasChunkAt(ALTAR)).thenReturn(true);
            when(level.getBlockState(ALTAR)).thenReturn(Blocks.CHEST.defaultBlockState());
            String blockClass = Blocks.CHEST.getClass().getName();
            var previous = BindingEventHandler.CLASS_TARGET_MAP.get(blockClass);
            try {
                BindingEventHandler.CLASS_TARGET_MAP.put(blockClass,
                        new BindingEventHandler.MachineBindingTarget(
                                "test", ModType.CUSTOM_GUI, null, List.of(blockClass), "test", true));
                assertTrue(BindingEventHandler.supportsGuiAt(level, ALTAR));

                BindingEventHandler.CLASS_TARGET_MAP.put(blockClass,
                        new BindingEventHandler.MachineBindingTarget(
                                "test", ModType.CUSTOM_GUI, null, List.of(blockClass), "test", false));
                assertFalse(BindingEventHandler.supportsGuiAt(level, ALTAR));
            } finally {
                if (previous == null) {
                    BindingEventHandler.CLASS_TARGET_MAP.remove(blockClass);
                } else {
                    BindingEventHandler.CLASS_TARGET_MAP.put(blockClass, previous);
                }
            }
        }

        @Test
        void missingLevelOrPositionHasNoGui() {
            Level level = mock(Level.class);

            assertFalse(BindingEventHandler.supportsGuiAt(null, ALTAR));
            assertFalse(BindingEventHandler.supportsGuiAt(level, null));
            verify(level, never()).getBlockState(ALTAR);
        }
    }

    @Nested
    class BindingSyncCodecTest extends BootstrapTest {
        @Test
        void splitsLargeSnapshotsAtTheWireChunkBoundary() {
            List<BindingInfo> bindings = new ArrayList<>();
            for (int index = 0; index < BindingSyncCodec.CHUNK_SIZE + 1; index++) {
                bindings.add(binding(index));
            }

            List<BindingSyncCodec.Payload> chunks =
                    BindingSyncCodec.chunks(bindings, 9L);

            assertEquals(2, chunks.size());
            assertEquals(BindingSyncCodec.CHUNK_SIZE,
                    chunks.get(0).bindings().size());
            assertEquals(1, chunks.get(1).bindings().size());
            assertEquals(9L, chunks.get(0).generation());
            assertEquals(1, chunks.get(1).chunkIndex());
        }

        @Test
        void emptySnapshotStillSendsOneChunk() {
            List<BindingSyncCodec.Payload> chunks =
                    BindingSyncCodec.chunks(List.of(), 4L);

            assertEquals(1, chunks.size());
            assertEquals(0, chunks.get(0).bindings().size());
            assertEquals(1, chunks.get(0).totalChunks());
        }

        private static BindingInfo binding(int index) {
            return new BindingInfo(
                    "minecraft:stone", ResourceLocation.tryParse("minecraft:overworld"),
                    new BlockPos(index, 0, 0), "block.minecraft.stone",
                    "block.minecraft.stone", "minecraft:stone",
                    ItemStack.EMPTY, null, null);
        }
    }

    @Nested
    class GeneratorModeBindingExclusionTest extends BootstrapTest {
        private static final BlockPos POS = new BlockPos(3, 64, -7);
        private static final String IRON_FURNACE_KEY =
                "ironfurnaces_furnace||block.ironfurnaces.iron_furnace";
        private static final String VANILLA_FURNACE_KEY =
                "vanilla_furnace||block.minecraft.furnace";

        private ServerLevel levelWith(BlockEntity entity) {
            ServerLevel level = mock(ServerLevel.class);
            when(level.isLoaded(POS)).thenReturn(true);
            when(level.getBlockEntity(POS)).thenReturn(entity);
            return level;
        }

        @Test
        void generatorModeIronFurnaceIsExcluded() {
            BlockIronFurnaceTileBase furnace = mock(BlockIronFurnaceTileBase.class);
            when(furnace.isGenerator()).thenReturn(true);
            ServerLevel level = levelWith(furnace);

            assertFalse(AltarBindingRegistry.isCraftModeUsable(level, POS, IRON_FURNACE_KEY));
            assertTrue(FurnaceMachineAccess.isGeneratorMode(furnace));
        }

        @Test
        void ordinaryModeIronFurnaceStaysUsable() {
            BlockIronFurnaceTileBase furnace = mock(BlockIronFurnaceTileBase.class);
            when(furnace.isGenerator()).thenReturn(false);
            ServerLevel level = levelWith(furnace);

            assertTrue(AltarBindingRegistry.isCraftModeUsable(level, POS, IRON_FURNACE_KEY));
            assertFalse(FurnaceMachineAccess.isGeneratorMode(furnace));
        }

        @Test
        void nonIronFurnaceBindingIsNotAffected() {
            ServerLevel level = levelWith(mock(AbstractFurnaceBlockEntity.class));

            assertTrue(AltarBindingRegistry.isCraftModeUsable(level, POS, VANILLA_FURNACE_KEY));
        }

        @Test
        void unloadedChunkKeepsBindingUsable() {
            ServerLevel level = mock(ServerLevel.class);
            when(level.isLoaded(POS)).thenReturn(false);

            assertTrue(AltarBindingRegistry.isCraftModeUsable(level, POS, IRON_FURNACE_KEY));
        }
    }

    @Nested
    class MachineBindingRenameAccessTest extends BootstrapTest {
        @Test
        void renameOnlyAcceptsTheBookAndEndpointCurrentlyCarriedByThePlayer() {
            ServerPlayer player = mock(ServerPlayer.class);
            MachineBindingSavedData data = new MachineBindingSavedData();
            UUID carriedBook = UUID.randomUUID();
            UUID otherBook = UUID.randomUUID();
            MachineEndpointId carriedEndpoint = MachineEndpointId.create();
            MachineEndpointId otherEndpoint = MachineEndpointId.create();
            BindingStorage.BindingEntry entry = new BindingStorage.BindingEntry(
                    ResourceLocation.tryParse("minecraft:overworld"), BlockPos.ZERO,
                    "block.minecraft.stone", "minecraft:stone", null);
            data.put(carriedBook, carriedEndpoint, entry);
            data.put(otherBook, otherEndpoint, entry);

            try (var service = mockStatic(MachineBindingService.class, CALLS_REAL_METHODS);
                 var savedData = mockStatic(MachineBindingSavedData.class)) {
                service.when(() -> MachineBindingService.collectPlayerEndpoints(player))
                        .thenReturn(List.of(new PlayerEndpoint(carriedBook, null,
                                carriedEndpoint, entry, 1L)));
                savedData.when(() -> MachineBindingSavedData.get(player.server)).thenReturn(data);

                assertFalse(MachineBindingService.rename(player, otherBook, otherEndpoint, "越权名称"));
                assertFalse(MachineBindingService.rename(player, carriedBook, otherEndpoint, "错误端点"));
                assertTrue(MachineBindingService.rename(player, carriedBook, carriedEndpoint, "一楼机器"));
                assertEquals("一楼机器", data.bindings(carriedBook).get(0).customName());
                assertEquals("", data.bindings(otherBook).get(0).customName());
            }
        }
    }

    @Nested
    class MachineBindingSyncBridgeTest extends BootstrapTest {
        @AfterEach
        void clearSender() {
            MachineBindingSyncBridge.install(null);
        }

        @Test
        void forwardsOnlyNonNullPlayersToTheInstalledSender() {
            AtomicReference<ServerPlayer> received = new AtomicReference<>();
            MachineBindingSyncBridge.install(received::set);
            ServerPlayer player = mock(ServerPlayer.class);

            MachineBindingSyncBridge.send(player);

            assertSame(player, received.get());
            assertNotNull(received.get());
        }

        @Test
        void nullSenderInstallBecomesANoOp() {
            MachineBindingSyncBridge.install(null);

            AtomicBoolean called = new AtomicBoolean();
            MachineBindingSyncBridge.install(ignored -> called.set(true));
            MachineBindingSyncBridge.send(null);

            assertFalse(called.get());
        }
    }

    @Nested
    class OwnerScopedBindingIndexTest {
        @Test
        void sameMachineAndBackendRemainIsolatedByPlayer() {
            OwnerScopedBindingIndex<String, String, String> index = new OwnerScopedBindingIndex<>();
            UUID firstPlayer = UUID.randomUUID();
            UUID secondPlayer = UUID.randomUUID();

            index.put("shared-machine", firstPlayer, "storage", "first-network");
            index.put("shared-machine", secondPlayer, "storage", "second-network");

            assertEquals("first-network", index.get("shared-machine", firstPlayer, "storage"));
            assertEquals("second-network", index.get("shared-machine", secondPlayer, "storage"));
        }

        @Test
        void removingOnePlayersBindingDoesNotAffectAnotherPlayer() {
            OwnerScopedBindingIndex<String, String, String> index = new OwnerScopedBindingIndex<>();
            UUID firstPlayer = UUID.randomUUID();
            UUID secondPlayer = UUID.randomUUID();
            index.put("shared-machine", firstPlayer, "storage", "first-network");
            index.put("shared-machine", secondPlayer, "storage", "second-network");

            index.remove("shared-machine", firstPlayer, "storage");

            assertNull(index.get("shared-machine", firstPlayer, "storage"));
            assertEquals("second-network", index.get("shared-machine", secondPlayer, "storage"));
        }

        @Test
        void backendSlotsAreIndependentAndRebindingReplacesOnlyItsOwnSlot() {
            OwnerScopedBindingIndex<String, String, String> index = new OwnerScopedBindingIndex<>();
            UUID player = UUID.randomUUID();
            index.put("machine", player, "rs", "old-rs-network");
            index.put("machine", player, "bd", "bd-network");

            index.put("machine", player, "rs", "new-rs-network");

            assertEquals("new-rs-network", index.get("machine", player, "rs"));
            assertEquals("bd-network", index.get("machine", player, "bd"));
            assertEquals(2, index.valuesFor("machine", player).size());
        }
    }

}
