package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class BiomancyFuelLoadTest {
    @Test
    void rejectionsReturnPasteAndFallbackFuelThroughTheirOriginalLedgers() {
        var endpoint = mock(CraftStorageEndpoint.class);
        var player = mock(ServerPlayer.class);
        var paste = mock(ExtractionLedger.class);
        var fallback = mock(ExtractionLedger.class);
        var load = new BiomancyFuelLoad(endpoint, player);
        load.track(paste);
        load.track(fallback);
        load.finish(true);
        load.finish(true);
        verify(paste).refundCommittedToEndpoint(endpoint, player);
        verify(fallback).refundCommittedToEndpoint(endpoint, player);
        verify(paste, never()).settleAllCommitted();
        verify(fallback, never()).settleAllCommitted();
    }

    @Test
    void fuelAlreadyConvertedIntoConsumedNutrientsCannotBeRefunded() {
        var ledger = mock(ExtractionLedger.class);
        var load = new BiomancyFuelLoad(null, null);
        load.track(ledger);
        load.finish(false);
        load.finish(true);
        verify(ledger).settleAllCommitted();
        verify(ledger, never()).refundCommittedToEndpoint(null, null);
    }
}
