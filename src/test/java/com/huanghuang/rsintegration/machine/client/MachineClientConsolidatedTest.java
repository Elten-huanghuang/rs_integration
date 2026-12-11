package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class MachineClientConsolidatedTest {
    @Nested
    class BindingSyncChunkAccumulatorTest {
        @AfterEach
        void clearAccumulator() {
            BindingSyncChunkAccumulator.clear();
        }

        @Test
        void appliesOnlyAfterAllUniqueChunksOfTheCurrentGenerationArrive() {
            BindingInfo first = info(1);
            BindingInfo second = info(2);

            assertNull(BindingSyncChunkAccumulator.accept(1L, 0, 2, List.of(first)));
            assertNull(BindingSyncChunkAccumulator.accept(1L, 0, 2, List.of(first)));
            assertNull(BindingSyncChunkAccumulator.accept(2L, 1, 2, List.of(second)));
            assertEquals(List.of(first, second), BindingSyncChunkAccumulator.accept(
                    2L, 0, 2, List.of(first)));
        }

        private static BindingInfo info(int x) {
            return new BindingInfo(
                    "example:terminal",
                    new ResourceLocation("minecraft", "overworld"),
                    new BlockPos(x, 64, 0),
                    "block.example.machine",
                    "Machine",
                    "example:machine",
                    null);
        }
    }

    @Nested
    class MachineActionTransportTest {
        @Test
        void selectsProtocolFromLoadedBackendAndBindingSource() {
            assertEquals(MachineActionTransport.Backend.BEYOND_DIMENSIONS,
                    MachineActionTransport.resolveBackend(
                            "beyonddimensions:net_terminal_item", true));
            assertEquals(MachineActionTransport.Backend.REFINED_STORAGE,
                    MachineActionTransport.resolveBackend(
                            "beyonddimensions:net_terminal_item", false));
            assertEquals(MachineActionTransport.Backend.REFINED_STORAGE,
                    MachineActionTransport.resolveBackend(
                            "refinedstorage:grid", true));
            assertEquals(MachineActionTransport.Backend.REFINED_STORAGE,
                    MachineActionTransport.resolveBackend(null, true));
        }
    }

    @Nested
    class MachineEntryVisibilityTest {
        private static final ResourceLocation OVERWORLD =
                new ResourceLocation("minecraft", "overworld");

        @AfterEach
        void clearCaches() {
            MachinePreferenceClient.clear();
            BindingCache.getInstance().clear();
        }

        @Test
        void blockedGuiMachineLeavesEntryPointsButStaysInManagementList() {
            BindingInfo info = info("||block.example.gui", null);
            BindingCache.getInstance().updateBindings(List.of(info));
            assertEquals(1, MachineTabHandler.getAllMachines().size());

            MachinePreferenceClient.update(List.of(), List.of(MachineFavoriteKey.from(info)));

            assertTrue(MachineTabHandler.getAllMachines().isEmpty());
            assertEquals(List.of(info),
                    MachineTabHandler.getAllBoundMachinesForManagement());
        }

        @Test
        void nonGuiMachineIsManagementOnly() {
            BindingInfo info = info("example||block.example.no_gui", null);
            BindingCache.getInstance().updateBindings(List.of(info));

            assertTrue(MachineTabHandler.getAllMachines().isEmpty());
            assertEquals(List.of(info),
                    MachineTabHandler.getAllBoundMachinesForManagement());
        }

        private static BindingInfo info(String blockKey, String blockRegKey) {
            return new BindingInfo(
                    "example:terminal", OVERWORLD, new BlockPos(1, 64, 1),
                    blockKey, "Machine", blockRegKey, null);
        }
    }

    @Nested
    class MachinePreferenceClientTest {
        private static final ResourceLocation OVERWORLD =
                new ResourceLocation("minecraft", "overworld");

        @AfterEach
        void clearPreferences() {
            MachinePreferenceClient.clear();
        }

        @Test
        void blockedMachineCanBeMatchedFromBindingEntryAndInfo() {
            BlockPos pos = new BlockPos(4, 64, -2);
            String blockKey = "example||block.example.machine";
            MachineFavoriteKey key = new MachineFavoriteKey(OVERWORLD, pos, blockKey);
            MachinePreferenceClient.update(List.of(), List.of(key));
            BindingInfo info = new BindingInfo(
                    "example:terminal", OVERWORLD, pos, blockKey,
                    "Machine", "example:machine", null);
            BindingStorage.BindingEntry entry = new BindingStorage.BindingEntry(
                    OVERWORLD, pos, blockKey, "example:machine", null);

            assertTrue(MachinePreferenceClient.isBlocked(info));
            assertTrue(MachinePreferenceClient.isBlocked(entry));
            assertTrue(MachinePreferenceClient.isBlocked(OVERWORLD, pos, blockKey));
            assertFalse(MachinePreferenceClient.isBlocked(
                    OVERWORLD, pos.offset(1, 0, 0), blockKey));
        }
    }

}
