package com.huanghuang.rsintegration.mods.goety.magic;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.SessionCraftStorageEndpoint;
import com.huanghuang.rsintegration.magic.MagicResourceNetworkPool;
import com.huanghuang.rsintegration.mixin.goety.SoulCandlestickSoulSourceMixin;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.reflection.probes.GoetyReflection;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageReference;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class ModsGoetyMagicConsolidatedTest {
    @Nested
    class GoetyBrazierNativeSoulSourceTest extends BootstrapTest {
        private Class<?> previousCandleType;
        private final ServerLevel level = mock(ServerLevel.class);
        private final BlockEntity machine = mock(BlockEntity.class);
        private final Candle candle = mock(Candle.class);
        private final BlockPos candlePos = BlockPos.ZERO.above();

        @BeforeEach
        void setup() {
            previousCandleType = GoetyReflection.soulCandlestickBEClass;
            GoetyReflection.soulCandlestickBEClass = Candle.class;
            when(machine.getLevel()).thenReturn(level);
            when(machine.getBlockPos()).thenReturn(BlockPos.ZERO);
            when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
            when(level.getBlockEntity(candlePos)).thenReturn(candle);
        }

        @AfterEach
        void restoreReflection() {
            GoetyReflection.soulCandlestickBEClass = previousCandleType;
        }

        @Test
        void firstScanAtWorldTickZeroFindsExistingCandles() {
            when(level.getGameTime()).thenReturn(0L);
            var source = new GoetyBrazierNativeSoulSource(null, machine);
            assertEquals(List.of(candle), source.candles());
        }

        @Test
        void candleCacheRefreshesAfterFortyTicks() {
            var source = new GoetyBrazierNativeSoulSource(null, machine);
            when(level.getGameTime()).thenReturn(0L);
            assertEquals(List.of(candle), source.candles());
            when(level.getBlockEntity(candlePos)).thenReturn(null);
            when(level.getGameTime()).thenReturn(39L);
            assertEquals(List.of(candle), source.candles());
            when(level.getGameTime()).thenReturn(40L);
            assertTrue(source.candles().isEmpty());
        }

        @Test
        void unloadedPositionsAreNotQueried() {
            when(level.isLoaded(candlePos)).thenReturn(false);
            var source = new GoetyBrazierNativeSoulSource(null, machine);
            assertTrue(source.candles().isEmpty());
            verify(level, never()).getBlockEntity(candlePos);
        }

        private static final class Candle extends BlockEntity {
            private Candle() {
                super(null, BlockPos.ZERO, Blocks.STONE.defaultBlockState());
            }
        }
    }

    @Nested
    class GoetySoulRsEndpointTest extends BootstrapTest {
        @Test
        void resolvesStructuredRefinedStorageEndpointAtControllerLocation() throws ReflectiveOperationException {
            ServerPlayer player = mock(ServerPlayer.class);
            MinecraftServer server = mock(MinecraftServer.class);
            var serverField = ServerPlayer.class.getField("server");
            serverField.setAccessible(true);
            serverField.set(player, server);

            ServerLevel level = mock(ServerLevel.class);
            BlockPos controllerPos = new BlockPos(16, 64, -32);
            INetwork network = mock(INetwork.class);
            when(server.isSameThread()).thenReturn(true);
            when(server.getLevel(Level.OVERWORLD)).thenReturn(level);
            when(level.dimension()).thenReturn(Level.OVERWORLD);
            when(level.isLoaded(controllerPos)).thenReturn(true);
            when(network.getLevel()).thenReturn(level);
            when(network.getPosition()).thenReturn(controllerPos);
            CraftStorageEndpoint endpoint = endpoint(RefinedStorageReference.fromNetwork(network));

            try (MockedStatic<RSIntegrationNetwork> networks = mockStatic(RSIntegrationNetwork.class)) {
                networks.when(() -> RSIntegrationNetwork.resolveNetworkStrict(
                                server, Level.OVERWORLD, controllerPos))
                        .thenReturn(network);
                assertSame(network, GoetySoulCraftingTask.resolveRsNetwork(player, null, endpoint));
            }
        }

        @Test
        void doesNotReinterpretAnotherBackendAsRefinedStorage() {
            ServerPlayer player = mock(ServerPlayer.class);
            CraftStorageEndpoint endpoint = endpoint(new StorageReference(
                    new StorageBackendId("beyonddimensions"), "21"));
            INetwork legacyRs = mock(INetwork.class);

            try (MockedStatic<RSIntegrationNetwork> current = mockStatic(RSIntegrationNetwork.class)) {
                assertNull(GoetySoulCraftingTask.resolveRsNetwork(player, legacyRs, endpoint));
                current.verifyNoInteractions();
            }
        }

        @Test
        void legacyRefinedStorageNetworkRemainsUsableWithoutStructuredEndpoint() {
            ServerPlayer player = mock(ServerPlayer.class);
            INetwork legacyRs = mock(INetwork.class);

            try (MockedStatic<UnifiedDiskManager> disks =
                         mockStatic(UnifiedDiskManager.class)) {
                disks.when(() -> UnifiedDiskManager.existing(null)).thenReturn(null);
                assertEquals(0,
                        GoetySoulCraftingTask.availableInStorage(player, legacyRs, null));
            }
        }

        private static CraftStorageEndpoint endpoint(StorageReference reference) {
            StorageSession session = mock(StorageSession.class);
            when(session.reference()).thenReturn(reference);
            return new SessionCraftStorageEndpoint(session);
        }
    }

    @Nested
    class SoulCandlestickSoulSourceMixinTest {
        @Test
        void virtualSoulsNeverPretendThatAPhysicalCageExists() {
            for (var method : SoulCandlestickSoulSourceMixin.class.getDeclaredMethods()) {
                var inject = method.getAnnotation(Inject.class);
                if (inject != null) assertFalse(Arrays.asList(inject.method()).contains("checkCage"),
                        "原生 tick 在 checkCage 后会直接读取实体笼，不能把虚拟来源伪装成实体笼");
            }
        }

        @Test
        void uncagedVirtualCandleCancelsNativeDrainEvenAfterBudgetIsExhausted() throws Exception {
            var candle = new SoulCandlestickSoulSourceMixin() {};
            var pool = mock(MagicResourceNetworkPool.class);
            when(pool.remaining()).thenReturn(20L);
            when(pool.withdraw(20L)).thenReturn(20L);
            var coordinator = GoetySoulSourceCoordinator.create(20, pool, mock(GoetyNativeSoulSource.class));
            assertNotNull(coordinator);
            var owner = new Object();
            GoetyVirtualSoulAccess.attach(owner, coordinator, List.of(candle));
            try {
                var read = SoulCandlestickSoulSourceMixin.class.getDeclaredMethod(
                        "rsi$readUnifiedSouls", CallbackInfoReturnable.class);
                read.setAccessible(true);
                var souls = new CallbackInfoReturnable<Integer>("getSouls", true);
                read.invoke(candle, souls);
                assertEquals(20, souls.getReturnValueI());
                assertTrue(souls.isCancelled());

                var drain = SoulCandlestickSoulSourceMixin.class.getDeclaredMethod(
                        "rsi$consumeUnifiedSouls", int.class, BlockPos.class, CallbackInfo.class);
                drain.setAccessible(true);
                var first = new CallbackInfo("drainSouls", true);
                drain.invoke(candle, 20, BlockPos.ZERO, first);
                assertTrue(first.isCancelled());
                assertEquals(0, coordinator.available());
                var exhausted = new CallbackInfo("drainSouls", true);
                drain.invoke(candle, 1, BlockPos.ZERO, exhausted);
                assertTrue(exhausted.isCancelled());

                GoetyVirtualSoulAccess.detach(owner);
                var physical = new CallbackInfo("drainSouls", true);
                drain.invoke(candle, 1, BlockPos.ZERO, physical);
                assertFalse(physical.isCancelled());
            } finally {
                GoetyVirtualSoulAccess.detach(owner);
                coordinator.close();
            }
        }
    }

}
