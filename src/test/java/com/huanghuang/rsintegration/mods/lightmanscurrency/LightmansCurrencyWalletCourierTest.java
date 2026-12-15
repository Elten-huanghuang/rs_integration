package com.huanghuang.rsintegration.mods.lightmanscurrency;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.mods.lightmanscurrency.LightmansCurrencyBridge.Wallet;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LightmansCurrencyWalletCourierTest extends BootstrapTest {
    private final ServerPlayer player = mock(ServerPlayer.class);
    private final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
    private final Wallet wallet = mock(Wallet.class);
    private final SimpleContainer contents = new SimpleContainer(new ItemStack(Items.EMERALD, 10));
    private final AtomicInteger persisted = new AtomicInteger(10);
    private final MaterialTransferAuditLedger audit = new MaterialTransferAuditLedger();

    @BeforeEach
    void setup() {
        var config = CommentedConfig.inMemory();
        RSIntegrationConfig.COMMON_SPEC.correct(config);
        RSIntegrationConfig.COMMON_SPEC.setConfig(config);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(wallet.inventory()).thenReturn(contents);
        when(wallet.save()).thenAnswer(call -> {
            persisted.set(contents.countItem(Items.EMERALD));
            return true;
        });
    }

    @AfterEach
    void resetConfig() {
        RSIntegrationConfig.COMMON_SPEC.setConfig(null);
    }

    private void tick() {
        try (var bridge = mockStatic(LightmansCurrencyBridge.class);
             var storage = mockStatic(StorageRestockSupport.class);
             var audits = mockStatic(MaterialTransferAuditLedger.class)) {
            bridge.when(() -> LightmansCurrencyBridge.open(player)).thenReturn(wallet);
            bridge.when(() -> LightmansCurrencyBridge.chainOf(any())).thenReturn("emeralds");
            storage.when(() -> StorageRestockSupport.resolve(player)).thenReturn(Optional.of(endpoint));
            audits.when(() -> MaterialTransferAuditLedger.get(player.server)).thenReturn(audit);
            LightmansCurrencyWalletCourier.runForPlayer(player);
        }
    }

    @Test
    void unknownInsertionIsDebitedOnceAndAuditedInsteadOfReplayed() {
        when(endpoint.insert(eq(player), any(), eq(false))).thenAnswer(call -> {
            assertEquals(0, persisted.get());
            return StorageOperationResult.indeterminateInsert(call.getArgument(1), StorageDiagnosticCode.BACKEND_EXCEPTION);
        });
        tick();
        tick();
        verify(endpoint).insert(eq(player), any(), eq(false));
        assertEquals(0, persisted.get());
        assertEquals(1, audit.pendingAttempts().size());
        assertEquals(10, audit.pendingAttempts().get(0).amount());
        assertEquals(player.getUUID(), audit.pendingAttempts().get(0).ownerId());
    }

    @Test
    void partialInsertRestoresOnlyKnownRemainderAndPreservesUnrequestedCoins() {
        RSIntegrationConfig.LC_WALLET_COURIER_MAX_ITEMS.set(6);
        when(endpoint.insert(eq(player), any(), eq(false))).thenAnswer(call -> {
            assertEquals(4, persisted.get());
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM,
                    call.getArgument(1), new ItemStack(Items.EMERALD, 2));
        });
        tick();
        assertEquals(6, persisted.get());
        assertEquals(0, audit.pendingAttempts().size());
    }

    @Test
    void rejectedWalletWritePreventsNetworkMutation() {
        when(wallet.save()).thenReturn(false);
        tick();
        verifyNoInteractions(endpoint);
        assertEquals(10, persisted.get());
    }
}
