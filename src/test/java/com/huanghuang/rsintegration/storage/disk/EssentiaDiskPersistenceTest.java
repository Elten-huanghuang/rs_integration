package com.huanghuang.rsintegration.storage.disk;

import com.huanghuang.rsintegration.feature.resonance.magic.ResonantVisBufferRegistry;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.Manifest;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.Saved;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.Snapshot;
import com.huanghuang.rsintegration.storage.disk.persistence.EssentiaDiskCodec;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class EssentiaDiskPersistenceTest extends BootstrapTest {
    private static final ResourceLocation IGNIS = ResourceLocation.fromNamespaceAndPath("thaumcraft", "ignis");
    private static final ResourceLocation AQUA = ResourceLocation.fromNamespaceAndPath("thaumcraft", "aqua");
    private static final ResourceLocation AER = ResourceLocation.fromNamespaceAndPath("thaumcraft", "aer");
    private static final ResourceLocation ORDO = ResourceLocation.fromNamespaceAndPath("thaumcraft", "ordo");

    @TempDir Path root;

    @AfterEach
    void cleanVisBuffers() {
        ResonantVisBufferRegistry.clearAll();
    }

    @Test
    void unifiedDiskCoreHandlesMultiAspectInsertExtractSimulateCapAndDirtyLifecycle() {
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(8);
        assertFalse(core.dirty());
        assertTrue(core.essentiaSnapshot().isEmpty());

        // simulate=true must not mutate state or mark dirty
        assertEquals(100L, core.insertEssentia(IGNIS, 100L, 150L, true));
        assertEquals(0L, core.essentiaAmount(IGNIS));
        assertFalse(core.dirty());

        // actual insert respects shared capacity across aspects
        assertEquals(100L, core.insertEssentia(IGNIS, 100L, 150L, false));
        assertEquals(50L, core.insertEssentia(AQUA, 80L, 150L, false));
        assertEquals(0L, core.insertEssentia(AER, 10L, 150L, false));
        assertEquals(100L, core.essentiaAmount(IGNIS));
        assertEquals(50L, core.essentiaAmount(AQUA));
        assertEquals(150L, core.totalEssentia());
        assertTrue(core.dirty());

        // snapshot is sorted & unmodifiable
        Map<ResourceLocation, Long> snap = core.essentiaSnapshot();
        assertEquals(Map.of(AQUA, 50L, IGNIS, 100L), snap);
        assertThrows(UnsupportedOperationException.class, () -> snap.put(AER, 1L));

        // acknowledge clears dirty
        core.acknowledgeEssentia(snap);
        assertFalse(core.dirty());

        // simulate extract does not mutate
        assertEquals(50L, core.extractEssentia(AQUA, 60L, true));
        assertEquals(50L, core.essentiaAmount(AQUA));
        assertFalse(core.dirty());

        // full extract removes zero-amount key cleanly
        assertEquals(50L, core.extractEssentia(AQUA, 60L, false));
        assertEquals(0L, core.essentiaAmount(AQUA));
        assertFalse(core.essentiaSnapshot().containsKey(AQUA));
        assertTrue(core.dirty());

        // overflow safety near Long.MAX_VALUE
        UnifiedDiskCore huge = UnifiedDiskCoreTest.core(8);
        assertEquals(Long.MAX_VALUE - 5L, huge.insertEssentia(IGNIS, Long.MAX_VALUE - 5L, Long.MAX_VALUE, false));
        assertEquals(5L, huge.insertEssentia(AQUA, 100L, Long.MAX_VALUE, false));
        assertEquals(Long.MAX_VALUE, huge.totalEssentia());
    }

    @Test
    void codecRoundTripsDeterministicallyAndRejectsCorruptPayloads() throws IOException {
        Map<ResourceLocation, Long> input = new LinkedHashMap<>();
        input.put(ORDO, 77L);
        input.put(AER, 12L);
        input.put(IGNIS, Long.MAX_VALUE);

        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(raw)) {
            EssentiaDiskCodec.write(out, input);
        }
        Map<ResourceLocation, Long> decoded;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw.toByteArray()))) {
            decoded = EssentiaDiskCodec.read(in);
            assertEquals(0, in.available());
        }
        assertEquals(input, decoded);
        assertEquals(java.util.List.of(AER, IGNIS, ORDO), java.util.List.copyOf(decoded.keySet()));

        // reject non-positive amount on write
        assertThrows(IOException.class, () -> {
            ByteArrayOutputStream bad = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bad)) {
                EssentiaDiskCodec.write(out, Map.of(IGNIS, 0L));
            }
        });

        // reject duplicate key on read
        ByteArrayOutputStream dup = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(dup)) {
            out.writeInt(2);
            out.writeUTF(IGNIS.toString());
            out.writeLong(10L);
            out.writeUTF(IGNIS.toString());
            out.writeLong(20L);
        }
        assertThrows(IOException.class, () -> {
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(dup.toByteArray()))) {
                EssentiaDiskCodec.read(in);
            }
        });

        // reject invalid ResourceLocation on read
        ByteArrayOutputStream badKey = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(badKey)) {
            out.writeInt(1);
            out.writeUTF("INVALID KEY WITH SPACES");
            out.writeLong(5L);
        }
        assertThrows(IOException.class, () -> {
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(badKey.toByteArray()))) {
                EssentiaDiskCodec.read(in);
            }
        });
    }

    @Test
    void emptyEssentiaEncodesLegacyV2FormatAndNonEmptyRoundTripsV3WithRollbackAndBackup() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UUID worldId = files.worldIdentity();
        UnifiedDiskCore core = new UnifiedDiskCore(worldId, UUID.randomUUID(), UUID.randomUUID(),
                new UnifiedDiskCore.Limits(8, 8, 1048576, 268435456));
        core.insertMagic(MagicResourceKind.MANA, 1234L, true);

        // Save without essentia -> MUST encode format version 2 (byte-identical to 1.6.4)
        Snapshot snapV2 = Snapshot.freeze(core);
        Saved savedV2 = files.save(snapV2, null);
        core.acknowledgeMagic(snapV2.coreMagic());
        core.acknowledgeEssentia(snapV2.essentia());

        Path manifestPath = root.resolve(core.diskId.toString()).resolve("manifest.bin");
        assertEquals(2, readManifestFormatVersion(manifestPath),
                "Empty essentia map must continue encoding manifest v2");

        // Insert essentia -> encodes format version 3
        core.insertEssentia(IGNIS, 320L, 65_536L, false);
        core.insertEssentia(AQUA, 48L, 65_536L, false);
        Snapshot snapV3 = Snapshot.freeze(core);
        Saved savedV3 = files.save(snapV3, savedV2.manifest());
        core.acknowledgeEssentia(snapV3.essentia());

        assertEquals(3, readManifestFormatVersion(manifestPath),
                "Non-empty essentia map must encode manifest v3");

        UnifiedDiskCore reloaded = files.load(core.worldId, core.diskId);
        assertEquals(1234L, reloaded.magicAmount(MagicResourceKind.MANA));
        assertEquals(320L, reloaded.essentiaAmount(IGNIS));
        assertEquals(48L, reloaded.essentiaAmount(AQUA));
        assertFalse(reloaded.dirty());

        // prepareBackup must succeed on v3 checkpoint
        assertDoesNotThrow(files::prepareBackup);

        // Commit another v3 update, then corrupt current manifest -> recoverPrevious restores prior v3 essentia
        core.insertEssentia(ORDO, 99L, 65_536L, false);
        Snapshot snapV3Next = Snapshot.freeze(core);
        Saved savedV3Next = files.save(snapV3Next, savedV3.manifest());
        core.acknowledgeEssentia(snapV3Next.essentia());

        Files.write(manifestPath, new byte[]{0, 1, 2, 3});
        DiskFileStore.Loaded recovered = files.loadCheckpoint(core.worldId, core.diskId, 0, 0);
        assertTrue(recovered.recovered());
        assertEquals(savedV3.manifest(), recovered.manifest());
        assertEquals(320L, recovered.core().essentiaAmount(IGNIS));
        assertEquals(48L, recovered.core().essentiaAmount(AQUA));
        assertEquals(0L, recovered.core().essentiaAmount(ORDO));

        // Draining all essentia downgrades saved manifest cleanly back to v2
        UnifiedDiskCore drained = recovered.core();
        drained.extractEssentia(IGNIS, 320L, false);
        drained.extractEssentia(AQUA, 48L, false);
        Snapshot emptyAgain = Snapshot.freeze(drained);
        Manifest savedBackToV2 = files.save(emptyAgain, recovered.manifest(), true).manifest();
        assertTrue(savedBackToV2.essentia().isEmpty());
        assertEquals(2, readManifestFormatVersion(manifestPath));
        assertNotEquals(savedV3Next.manifest(), savedBackToV2);
    }

    @Test
    void legacyV1ManifestLoadsCleanlyWithEmptyEssentiaMap() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UUID worldId = files.worldIdentity();
        UUID diskId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        Path diskDir = root.resolve(diskId.toString());
        Files.createDirectories(diskDir);

        ByteArrayOutputStream bodyBytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bodyBytes)) {
            out.writeInt(DiskFileStore.FORMAT); // v1
            out.writeLong(worldId.getMostSignificantBits());
            out.writeLong(worldId.getLeastSignificantBits());
            out.writeLong(diskId.getMostSignificantBits());
            out.writeLong(diskId.getLeastSignificantBits());
            out.writeBoolean(true);
            out.writeLong(ownerId.getMostSignificantBits());
            out.writeLong(ownerId.getLeastSignificantBits());
            out.writeInt(8);
            out.writeInt(8);
            out.writeInt(1048576);
            out.writeInt(268435456);
            out.writeLong(1L); // commit
            out.writeInt(0);   // 0 item pages
            out.writeInt(0);   // 0 fluid pages
        }
        byte[] body = bodyBytes.toByteArray();
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(body);
        ByteArrayOutputStream wrapped = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(wrapped)) {
            out.writeInt(0x52534955);
            out.writeInt(DiskFileStore.FORMAT);
            out.writeInt(body.length);
            out.write(body);
            out.write(hash);
        }
        Files.write(diskDir.resolve("manifest.bin"), wrapped.toByteArray());

        UnifiedDiskCore loaded = files.load(worldId, diskId);
        assertTrue(loaded.essentiaSnapshot().isEmpty());
        assertEquals(0L, loaded.totalEssentia());
        assertFalse(loaded.dirty());
    }

    @Test
    void resonantVisBufferRegistryIsPerNetworkBoundedAndClearedOnStop() {
        INetwork netA = mock(INetwork.class);
        INetwork netB = mock(INetwork.class);
        int cap = ResonantVisBufferRegistry.capacityPerPrimal();
        assertTrue(cap >= 100);

        // simulate insert does not mutate
        assertEquals(120, ResonantVisBufferRegistry.insert(netA, IGNIS, 120, true));
        assertEquals(0, ResonantVisBufferRegistry.stored(netA, IGNIS));

        // real insert caps at capacityPerPrimal
        assertEquals(cap, ResonantVisBufferRegistry.insert(netA, IGNIS, cap + 250, false));
        assertEquals(cap, ResonantVisBufferRegistry.stored(netA, IGNIS));
        assertEquals(0, ResonantVisBufferRegistry.stored(netB, IGNIS));

        // multiple primals accumulate independently
        assertEquals(200, ResonantVisBufferRegistry.insert(netA, AQUA, 200, false));
        assertEquals(cap + 200, ResonantVisBufferRegistry.totalStored(netA));
        assertEquals(Map.of(AQUA, 200, IGNIS, cap), ResonantVisBufferRegistry.snapshot(netA));

        // simulate extract preserves stock
        assertEquals(150, ResonantVisBufferRegistry.extract(netA, AQUA, 150, true));
        assertEquals(200, ResonantVisBufferRegistry.stored(netA, AQUA));

        // real extract removes zeroed entries
        assertEquals(200, ResonantVisBufferRegistry.extract(netA, AQUA, 500, false));
        assertEquals(0, ResonantVisBufferRegistry.stored(netA, AQUA));
        assertFalse(ResonantVisBufferRegistry.snapshot(netA).containsKey(AQUA));

        // clearAll wipes every network
        assertEquals(50, ResonantVisBufferRegistry.insert(netB, AER, 50, false));
        ResonantVisBufferRegistry.clearAll();
        assertEquals(0, ResonantVisBufferRegistry.totalStored(netA));
        assertEquals(0, ResonantVisBufferRegistry.totalStored(netB));
        assertTrue(ResonantVisBufferRegistry.snapshot(netA).isEmpty());
    }

    @Test
    void resonantThaumcraftBlocksDoNotShipStaticLootTables() {
        ClassLoader cl = EssentiaDiskPersistenceTest.class.getClassLoader();
        assertNull(cl.getResourceAsStream("data/rs_integration/loot_tables/blocks/resonant_essentia_jar.json"));
        assertNull(cl.getResourceAsStream("data/rs_integration/loot_tables/blocks/resonant_vis_relay.json"));
    }

    private static int readManifestFormatVersion(Path manifestFile) throws IOException {
        byte[] encoded = Files.readAllBytes(manifestFile);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded))) {
            int magic = in.readInt();
            assertEquals(0x52534955, magic);
            int wrapperFormat = in.readInt();
            assertEquals(DiskFileStore.FORMAT, wrapperFormat);
            int bodyLength = in.readInt();
            assertTrue(bodyLength >= Integer.BYTES);
            return in.readInt();
        }
    }
}
