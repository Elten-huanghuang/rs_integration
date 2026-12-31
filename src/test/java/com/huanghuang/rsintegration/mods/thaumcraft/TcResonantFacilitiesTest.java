package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.feature.resonance.magic.ResonantVisBufferRegistry;
import com.huanghuang.rsintegration.mods.thaumcraft.TcResonantEssentiaJarBlockEntity.HybridTransportContract;
import com.huanghuang.rsintegration.mods.thaumcraft.TcResonantVisRelayBlockEntity.VisTransferContract;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.aspect.BuiltinAspects;
import dev.tc4port.thaumcraft.api.aspect.VisAction;
import dev.tc4port.thaumcraft.api.essentia.EssentiaTransferMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class TcResonantFacilitiesTest extends BootstrapTest {
    private static final AspectId IGNIS = BuiltinAspects.IGNIS;
    private static final AspectId AQUA = BuiltinAspects.AQUA;
    private static final AspectId AER = BuiltinAspects.AER;
    private static final AspectId ORDO = BuiltinAspects.ORDO;

    @AfterEach
    void clearVisRegistry() {
        ResonantVisBufferRegistry.clearAll();
    }

    @Test
    void hybridJarUnfilteredModeFollowsReservoirContract() {
        Map<ResourceLocation, Long> snapshot = new TreeMap<>();
        snapshot.put(IGNIS.value(), 120L);
        snapshot.put(AQUA.value(), 45L);

        assertNull(HybridTransportContract.suctionType(true, true, null));
        assertEquals(TcResonantEssentiaJarBlockEntity.UNFILTERED_SUCTION,
                HybridTransportContract.suctionAmount(true, true, null));
        assertEquals(0, HybridTransportContract.suctionAmount(true, false, null));
        assertEquals(TcResonantEssentiaJarBlockEntity.UNFILTERED_MIN_SUCTION,
                HybridTransportContract.minimumSuction(true, null));

        assertNull(HybridTransportContract.essentiaType(true, null, 0L));
        assertEquals(165, HybridTransportContract.essentiaAmount(true, null, 0L, 165L));
        assertEquals(Integer.MAX_VALUE,
                HybridTransportContract.essentiaAmount(true, null, 0L, Long.MAX_VALUE));

        assertEquals(120, HybridTransportContract.availableEssentia(true, null, IGNIS, 120L));
        assertEquals(45, HybridTransportContract.availableEssentia(true, null, AQUA, 45L));
        assertEquals(0, HybridTransportContract.availableEssentia(true, null, AER, 0L));
        assertEquals(0, HybridTransportContract.availableEssentia(true, null, null, 100L));

        // TreeMap deterministic order: thaumcraft:aqua before thaumcraft:ignis
        assertEquals(AQUA, HybridTransportContract.extractableAspect(true, null, snapshot));
        assertNull(HybridTransportContract.extractableAspect(true, null, Map.of()));
    }

    @Test
    void hybridJarFilteredModeLocksSuctionAndOutputToLabelAspect() {
        Map<ResourceLocation, Long> snapshot = new TreeMap<>();
        snapshot.put(AQUA.value(), 50L);
        snapshot.put(IGNIS.value(), 200L);

        assertEquals(IGNIS, HybridTransportContract.suctionType(true, true, IGNIS));
        assertNull(HybridTransportContract.suctionType(true, false, IGNIS));
        assertEquals(TcResonantEssentiaJarBlockEntity.FILTERED_SUCTION,
                HybridTransportContract.suctionAmount(true, true, IGNIS));
        assertEquals(0, HybridTransportContract.suctionAmount(true, false, IGNIS));
        assertEquals(TcResonantEssentiaJarBlockEntity.FILTERED_MIN_SUCTION,
                HybridTransportContract.minimumSuction(true, IGNIS));

        assertEquals(IGNIS, HybridTransportContract.essentiaType(true, IGNIS, 200L));
        assertNull(HybridTransportContract.essentiaType(true, IGNIS, 0L));
        assertEquals(200, HybridTransportContract.essentiaAmount(true, IGNIS, 200L, 250L));
        assertEquals(0, HybridTransportContract.essentiaAmount(true, IGNIS, 0L, 250L));

        assertEquals(200, HybridTransportContract.availableEssentia(true, IGNIS, IGNIS, 200L));
        assertEquals(0, HybridTransportContract.availableEssentia(true, IGNIS, AQUA, 50L));

        assertEquals(IGNIS, HybridTransportContract.extractableAspect(true, IGNIS, snapshot));
        assertNull(HybridTransportContract.extractableAspect(true, AER, snapshot));
    }

    @Test
    void unboundOrUnreachableJarNeverAcceptsOrVoidsEssentia() {
        Map<ResourceLocation, Long> snapshot = Map.of(IGNIS.value(), 100L);
        assertNull(HybridTransportContract.suctionType(false, true, IGNIS));
        assertEquals(0, HybridTransportContract.suctionAmount(false, true, null));
        assertEquals(0, HybridTransportContract.suctionAmount(false, true, IGNIS));
        assertEquals(0, HybridTransportContract.minimumSuction(false, null));
        assertEquals(0, HybridTransportContract.minimumSuction(false, IGNIS));
        assertNull(HybridTransportContract.essentiaType(false, IGNIS, 100L));
        assertEquals(0, HybridTransportContract.essentiaAmount(false, null, 100L, 100L));
        assertNull(HybridTransportContract.extractableAspect(false, null, snapshot));
        assertEquals(0, HybridTransportContract.availableEssentia(false, null, IGNIS, 100L));

        TcResonantEssentiaJarBlockEntity jar = new TcResonantEssentiaJarBlockEntity(
                mock(BlockEntityType.class), BlockPos.ZERO, Blocks.GLASS.defaultBlockState());
        for (Direction dir : Direction.values()) {
            assertTrue(jar.isConnectable(dir));
            assertFalse(jar.canInputFrom(dir));
            assertFalse(jar.canOutputTo(dir));
            assertEquals(0, jar.suctionAmount(dir));
            assertEquals(0, jar.addEssentia(IGNIS, 16, dir, EssentiaTransferMode.EXECUTE));
            assertEquals(0, jar.takeEssentia(IGNIS, 16, dir, EssentiaTransferMode.EXECUTE));
        }
        assertTrue(jar.renderExtendedTube());
        assertEquals(0, jar.extractEssentia(IGNIS, 16, EssentiaTransferMode.EXECUTE));
    }

    @Test
    void jarAndRelayNbtSerializationIsStatelessAndAntiDupe() {
        CompoundTag binding = new CompoundTag();
        binding.putString("Dimension", "minecraft:overworld");
        binding.putInt("X", 10);
        binding.putInt("Y", 64);
        binding.putInt("Z", -5);

        TcResonantEssentiaJarBlockEntity jar = new TcResonantEssentiaJarBlockEntity(
                mock(BlockEntityType.class), BlockPos.ZERO, Blocks.GLASS.defaultBlockState());
        jar.setBinding(binding);
        jar.setFilterAspect(IGNIS);

        CompoundTag jarTag = new CompoundTag();
        jar.saveAdditional(jarTag);
        assertTrue(jarTag.contains("RSBinding"));
        assertEquals(IGNIS.value().toString(), jarTag.getString("FilterAspect"));
        // Must never persist authoritative essentia fields or TC4 jar storage keys
        assertFalse(jarTag.contains("Aspects"));
        assertFalse(jarTag.contains("Aspect"));
        assertFalse(jarTag.contains("Amount"));

        TcResonantEssentiaJarBlockEntity reloadedJar = new TcResonantEssentiaJarBlockEntity(
                mock(BlockEntityType.class), BlockPos.ZERO, Blocks.GLASS.defaultBlockState());
        reloadedJar.load(jarTag);
        assertTrue(reloadedJar.isBoundTo(binding));
        assertEquals(IGNIS, reloadedJar.filterAspectId());
        // Without a live server network, display data cannot be extracted as real essentia
        assertEquals(0, reloadedJar.extractEssentia(IGNIS, 64, EssentiaTransferMode.EXECUTE));
        assertEquals(0, reloadedJar.addEssentia(IGNIS, 64, Direction.UP, EssentiaTransferMode.EXECUTE));

        TcResonantVisRelayBlockEntity relay = new TcResonantVisRelayBlockEntity(
                mock(BlockEntityType.class), BlockPos.ZERO, Blocks.STONE.defaultBlockState());
        relay.setBinding(binding);

        CompoundTag relayTag = new CompoundTag();
        relay.saveAdditional(relayTag);
        assertTrue(relayTag.contains("RSBinding"));
        assertFalse(relayTag.contains("Vis"));
        assertFalse(relayTag.contains("Buffer"));

        TcResonantVisRelayBlockEntity reloadedRelay = new TcResonantVisRelayBlockEntity(
                mock(BlockEntityType.class), BlockPos.ZERO, Blocks.STONE.defaultBlockState());
        reloadedRelay.load(relayTag);
        assertTrue(reloadedRelay.isBoundTo(binding));
        assertFalse(reloadedRelay.canSupplyVis());
        assertEquals(0, reloadedRelay.takeVis(IGNIS, 100, VisAction.EXECUTE, 0));
    }

    @Test
    void visRelayTakeVisRespectsAlreadySimulatedAndHarvestReentrancyGuard() {
        INetwork network = mock(INetwork.class);
        assertEquals(100, ResonantVisBufferRegistry.insert(network, IGNIS.value(), 100, false));
        TcResonantVisRelayBlockEntity.VisExtractor extractor = (primalId, amount, simulate) ->
                ResonantVisBufferRegistry.extract(network, primalId, amount, simulate);

        // SIMULATE with alreadySimulated=0 does not mutate buffer
        assertEquals(70, VisTransferContract.takeVis(
                true, false, IGNIS, 70, VisAction.SIMULATE, 0, extractor));
        assertEquals(100, ResonantVisBufferRegistry.stored(network, IGNIS.value()));

        // SIMULATE with alreadySimulated=60 only exposes remaining 40 cv
        assertEquals(40, VisTransferContract.takeVis(
                true, false, IGNIS, 80, VisAction.SIMULATE, 60, extractor));
        // SIMULATE when alreadySimulated >= stored returns 0
        assertEquals(0, VisTransferContract.takeVis(
                true, false, IGNIS, 80, VisAction.SIMULATE, 100, extractor));
        assertEquals(0, VisTransferContract.takeVis(
                true, false, IGNIS, 80, VisAction.SIMULATE, 120, extractor));

        // Overflow safety when requested + alreadySimulated exceeds Integer.MAX_VALUE
        assertEquals(40, VisTransferContract.takeVis(
                true, false, IGNIS, Integer.MAX_VALUE, VisAction.SIMULATE, 60, extractor));

        // Re-entrancy guard during harvest blocks self-draining completely
        assertFalse(VisTransferContract.canSupply(true, false, true));
        assertEquals(0, VisTransferContract.takeVis(
                true, true, IGNIS, 50, VisAction.EXECUTE, 0, extractor));
        assertEquals(100, ResonantVisBufferRegistry.stored(network, IGNIS.value()));

        // Invalid arguments & unbound state return 0 without mutation
        assertEquals(0, VisTransferContract.takeVis(false, false, IGNIS, 50, VisAction.EXECUTE, 0, extractor));
        assertEquals(0, VisTransferContract.takeVis(true, false, null, 50, VisAction.EXECUTE, 0, extractor));
        assertEquals(0, VisTransferContract.takeVis(true, false, IGNIS, 0, VisAction.EXECUTE, 0, extractor));
        assertEquals(0, VisTransferContract.takeVis(true, false, IGNIS, -5, VisAction.EXECUTE, 0, extractor));
        assertEquals(0, VisTransferContract.takeVis(true, false, IGNIS, 50, null, 0, extractor));
        assertEquals(0, VisTransferContract.takeVis(true, false, IGNIS, 50, VisAction.SIMULATE, -1, extractor));
        assertEquals(100, ResonantVisBufferRegistry.stored(network, IGNIS.value()));

        // EXECUTE deducts real centivis and caps at remaining stock
        assertEquals(65, VisTransferContract.takeVis(
                true, false, IGNIS, 65, VisAction.EXECUTE, 0, extractor));
        assertEquals(35, ResonantVisBufferRegistry.stored(network, IGNIS.value()));
        assertEquals(35, VisTransferContract.takeVis(
                true, false, IGNIS, 80, VisAction.EXECUTE, 0, extractor));
        assertEquals(0, ResonantVisBufferRegistry.stored(network, IGNIS.value()));
    }

    @Test
    void thaumicStorageFluidBridgeMapsStaticAndDynamicFluidsAccurately() {
        ResourceLocation ignisId = IGNIS.value();
        ResourceLocation staticIgnis = TcThaumicStorageFluidBridge.staticFluidId(ignisId);
        assertEquals(new ResourceLocation("thaumicstorage", "thaumcraft_ignis"), staticIgnis);
        assertEquals(ignisId, TcThaumicStorageFluidBridge.aspectIdForFluid(staticIgnis, null));
        assertEquals(ignisId, TcThaumicStorageFluidBridge.aspectIdForFluid(staticIgnis, new CompoundTag()));

        // Static fluids must reject non-empty NBT tags
        CompoundTag strayTag = new CompoundTag();
        strayTag.putString("Extra", "bad");
        assertNull(TcThaumicStorageFluidBridge.aspectIdForFluid(staticIgnis, strayTag));

        // Addon static aspect mapping
        ResourceLocation addonAspect = new ResourceLocation("thaumictinkerer", "gula");
        ResourceLocation addonFluid = TcThaumicStorageFluidBridge.staticFluidId(addonAspect);
        assertEquals(new ResourceLocation("thaumicstorage", "thaumictinkerer_gula"), addonFluid);
        assertEquals(addonAspect, TcThaumicStorageFluidBridge.aspectIdForFluid(addonFluid, null));

        // Dynamic essentia fluid mapping
        ResourceLocation dynamicId = TcThaumicStorageFluidBridge.DYNAMIC_ESSENTIA_FLUID_ID;
        assertTrue(TcThaumicStorageFluidBridge.isDynamicEssentiaFluid(dynamicId));
        assertFalse(TcThaumicStorageFluidBridge.isDynamicEssentiaFluid(staticIgnis));

        CompoundTag aerTag = TcThaumicStorageFluidBridge.dynamicAspectTag(AER.value());
        assertEquals("thaumcraft:aer", aerTag.getString(TcThaumicStorageFluidBridge.DYNAMIC_ASPECT_NBT_KEY));
        assertEquals(AER.value(), TcThaumicStorageFluidBridge.aspectIdForFluid(dynamicId, aerTag));

        // Malformed dynamic tags and foreign fluids are rejected
        assertNull(TcThaumicStorageFluidBridge.aspectIdForFluid(dynamicId, null));
        assertNull(TcThaumicStorageFluidBridge.aspectIdForFluid(dynamicId, new CompoundTag()));

        CompoundTag intTag = new CompoundTag();
        intTag.putInt(TcThaumicStorageFluidBridge.DYNAMIC_ASPECT_NBT_KEY, 42);
        assertNull(TcThaumicStorageFluidBridge.aspectIdForFluid(dynamicId, intTag));

        CompoundTag noNamespaceTag = new CompoundTag();
        noNamespaceTag.putString(TcThaumicStorageFluidBridge.DYNAMIC_ASPECT_NBT_KEY, "aer");
        assertNull(TcThaumicStorageFluidBridge.aspectIdForFluid(dynamicId, noNamespaceTag));

        CompoundTag emptyPathTag = new CompoundTag();
        emptyPathTag.putString(TcThaumicStorageFluidBridge.DYNAMIC_ASPECT_NBT_KEY, "thaumcraft:");
        assertNull(TcThaumicStorageFluidBridge.aspectIdForFluid(dynamicId, emptyPathTag));

        CompoundTag invalidCharsTag = new CompoundTag();
        invalidCharsTag.putString(TcThaumicStorageFluidBridge.DYNAMIC_ASPECT_NBT_KEY, "thaumcraft:INVALID SPACE");
        assertNull(TcThaumicStorageFluidBridge.aspectIdForFluid(dynamicId, invalidCharsTag));

        assertNull(TcThaumicStorageFluidBridge.aspectIdForFluid(
                new ResourceLocation("minecraft", "water"), null));
        assertNull(TcThaumicStorageFluidBridge.aspectIdForFluid(
                new ResourceLocation("thaumicstorage", "noseparator"), null));
    }

    @Test
    void essentiaProbeHasAllAndMissingComputeExactDeficits() {
        Map<AspectId, Long> available = Map.of(IGNIS, 32L, AQUA, 10L);
        Map<AspectId, Integer> satisfied = Map.of(IGNIS, 32, AQUA, 5);
        assertTrue(TcEssentiaProbe.hasAll(available, satisfied));
        assertTrue(TcEssentiaProbe.missing(available, satisfied).isEmpty());
        assertTrue(TcEssentiaProbe.hasAll(Map.of(), Map.of()));
        assertTrue(TcEssentiaProbe.missing(Map.of(), null).isEmpty());

        Map<AspectId, Integer> shortage = new LinkedHashMap<>();
        shortage.put(IGNIS, 20);
        shortage.put(AQUA, 15);
        shortage.put(ORDO, 8);
        shortage.put(AER, 0);
        assertFalse(TcEssentiaProbe.hasAll(available, shortage));
        assertEquals(Map.of(AQUA, 5, ORDO, 8), TcEssentiaProbe.missing(available, shortage));
    }

    @Test
    void visRelayPerNetworkHarvestGuardBlocksSameNetworkRelaysWithoutBlockingOtherNetworks() {
        INetwork netA = mock(INetwork.class);
        INetwork netB = mock(INetwork.class);
        assertEquals(120, ResonantVisBufferRegistry.insert(netA, IGNIS.value(), 120, false));
        assertEquals(80, ResonantVisBufferRegistry.insert(netB, IGNIS.value(), 80, false));

        TcResonantVisRelayBlockEntity.VisExtractor extA = (primalId, amount, simulate) ->
                ResonantVisBufferRegistry.extract(netA, primalId, amount, simulate);
        TcResonantVisRelayBlockEntity.VisExtractor extB = (primalId, amount, simulate) ->
                ResonantVisBufferRegistry.extract(netB, primalId, amount, simulate);

        assertFalse(TcResonantVisRelayBlockEntity.isNetworkHarvesting(netA));
        TcResonantVisRelayBlockEntity.beginNetworkHarvest(netA);
        try {
            assertTrue(TcResonantVisRelayBlockEntity.isNetworkHarvesting(netA));
            assertFalse(TcResonantVisRelayBlockEntity.isNetworkHarvesting(netB));

            // Second relay on the same network netA must not supply during netA's harvest
            assertFalse(VisTransferContract.canSupply(true, false,
                    TcResonantVisRelayBlockEntity.isNetworkHarvesting(netA)));
            assertEquals(0, VisTransferContract.takeVis(
                    true, TcResonantVisRelayBlockEntity.isNetworkHarvesting(netA),
                    IGNIS, 50, VisAction.EXECUTE, 0, extA));
            assertEquals(120, ResonantVisBufferRegistry.stored(netA, IGNIS.value()));

            // Relay on unrelated network netB remains unaffected
            assertTrue(VisTransferContract.canSupply(true, false,
                    TcResonantVisRelayBlockEntity.isNetworkHarvesting(netB)));
            assertEquals(30, VisTransferContract.takeVis(
                    true, TcResonantVisRelayBlockEntity.isNetworkHarvesting(netB),
                    IGNIS, 30, VisAction.EXECUTE, 0, extB));
            assertEquals(50, ResonantVisBufferRegistry.stored(netB, IGNIS.value()));

            // Nested harvest depth stays active until matching endNetworkHarvest
            TcResonantVisRelayBlockEntity.beginNetworkHarvest(netA);
            TcResonantVisRelayBlockEntity.endNetworkHarvest(netA);
            assertTrue(TcResonantVisRelayBlockEntity.isNetworkHarvesting(netA));
        } finally {
            TcResonantVisRelayBlockEntity.endNetworkHarvest(netA);
        }

        assertFalse(TcResonantVisRelayBlockEntity.isNetworkHarvesting(netA));
        assertEquals(40, VisTransferContract.takeVis(
                true, TcResonantVisRelayBlockEntity.isNetworkHarvesting(netA),
                IGNIS, 40, VisAction.EXECUTE, 0, extA));
        assertEquals(80, ResonantVisBufferRegistry.stored(netA, IGNIS.value()));
    }

    @Test
    void activeIntakeDetectsSameBoundNetworkJarsByIdentity() {
        INetwork netA = mock(INetwork.class);
        INetwork netB = mock(INetwork.class);
        assertTrue(TcResonantEssentiaJarBlockEntity.isSameBoundNetwork(netA, netA));
        assertFalse(TcResonantEssentiaJarBlockEntity.isSameBoundNetwork(netA, netB));
        assertFalse(TcResonantEssentiaJarBlockEntity.isSameBoundNetwork(null, netA));
        assertFalse(TcResonantEssentiaJarBlockEntity.isSameBoundNetwork(netA, null));
        assertFalse(TcResonantEssentiaJarBlockEntity.isSameBoundNetwork(null, null));
    }
}
