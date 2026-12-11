package com.huanghuang.rsintegration.storage.disk;

import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.core.ResourceTable;
import com.huanghuang.rsintegration.storage.disk.core.ResourceTable.PageSnapshot;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskSummary;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.Snapshot;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedStatic;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UnifiedDiskQuarantineTest extends BootstrapTest {
    @TempDir Path directory;
    private record Fixture(DiskFileStore files, UnifiedDiskCore original, DiskFileStore.Saved saved, FrozenKey healthy, byte[] payload) {}

    private static FrozenKey.Kind other(FrozenKey.Kind k) { return k == FrozenKey.Kind.ITEM ? FrozenKey.Kind.FLUID : FrozenKey.Kind.ITEM; }
    private static FrozenKey key(FrozenKey.Kind kind, boolean first) {
        if (kind == FrozenKey.Kind.ITEM) {
            ItemStack s = new ItemStack(first ? Items.STONE : Items.DIAMOND); s.getOrCreateTag().putString("custom", first ? "待恢复物品" : "正常物品");
            return FrozenKey.item(s);
        }
        FluidStack f = new FluidStack(first ? Fluids.LAVA : Fluids.WATER, 1); CompoundTag t = new CompoundTag(); t.putInt("temperature", first ? 400 : 20); f.setTag(t);
        return FrozenKey.fluid(f);
    }
    private static byte[] encode(CompoundTag tag) throws IOException { var out = new ByteArrayOutputStream(); NbtIo.write(tag, new DataOutputStream(out)); return out.toByteArray(); }
    private static CompoundTag decode(byte[] bytes) throws IOException { return NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes)), new NbtAccounter(FrozenKey.MAX_BYTES * 16L)); }
    private byte[] manifestBytes(UUID diskId) throws IOException { return Files.readAllBytes(directory.resolve(diskId.toString()).resolve("manifest.bin")); }
    private static Snapshot replaceFirst(Snapshot s, FrozenKey.Kind k, byte[] payload) { return replace(s, k, 0, payload); }
    private static Snapshot replace(Snapshot s, FrozenKey.Kind k, int slot, byte[] payload) {
        List<PageSnapshot> pages = k == FrozenKey.Kind.ITEM ? s.items() : s.fluids(); int idx = slot / ResourceTable.PAGE_SIZE; PageSnapshot p = pages.get(idx);
        byte[][] keys = p.keys().clone(); keys[slot % ResourceTable.PAGE_SIZE] = payload;
        List<PageSnapshot> rep = new ArrayList<>(pages); rep.set(idx, new PageSnapshot(p.index(), p.keyRevision(), p.amountRevision(), keys, p.generations(), p.orders(), p.amounts()));
        return new Snapshot(s.world(), s.disk(), s.owner(), s.limits(), s.itemPages(), s.fluidPages(), k == FrozenKey.Kind.ITEM ? rep : s.items(), k == FrozenKey.Kind.FLUID ? rep : s.fluids(), s.coreMagic());
    }

    private Fixture missingDisk(FrozenKey.Kind kind, int cap, int payLim, int extraBytes) throws Exception {
        DiskFileStore files = new DiskFileStore(directory);
        UnifiedDiskCore core = new UnifiedDiskCore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new UnifiedDiskCore.Limits(cap, cap, FrozenKey.MAX_BYTES, payLim));
        FrozenKey miss = key(kind, true), healthy = key(kind, false);
        core.insert(miss, 17, true); if (cap > 1) core.insert(healthy, 31, true); core.insert(key(other(kind), false), 91, true);
        CompoundTag raw = decode(miss.payload()); raw.putString(kind == FrozenKey.Kind.ITEM ? "id" : "FluidName", "removed_mod:resource");
        if (extraBytes > 0) raw.getCompound(kind == FrozenKey.Kind.ITEM ? "tag" : "Tag").putByteArray("large", new byte[extraBytes]);
        if (kind == FrozenKey.Kind.ITEM) { CompoundTag caps = new CompoundTag(); caps.putString("removed_mod:capability", "原始能力数据"); raw.put("ForgeCaps", caps); }
        byte[] payload = encode(raw);
        return new Fixture(files, core, files.save(replaceFirst(Snapshot.freeze(core), kind, payload), null), healthy, payload);
    }

    private UnifiedDiskCore load(Fixture f) throws IOException { return f.files.load(f.original.worldId, f.original.diskId); }

    private MockedStatic<?> changeRestoredIdentity(FrozenKey.Kind kind, boolean mutateInput) {
        if (kind == FrozenKey.Kind.ITEM) {
            var s = mockStatic(ItemStack.class, CALLS_REAL_METHODS);
            s.when(() -> ItemStack.of(any(CompoundTag.class))).thenAnswer(c -> {
                ItemStack r = (ItemStack) c.callRealMethod();
                if (r.hasTag() && "待恢复物品".equals(r.getTag().getString("custom"))) { if (!mutateInput) r.setTag(r.getTag().copy()); r.getTag().putString("custom", "恢复时已变化"); }
                return r;
            });
            return s;
        }
        var s = mockStatic(FluidStack.class, CALLS_REAL_METHODS);
        s.when(() -> FluidStack.loadFluidStackFromNBT(any(CompoundTag.class))).thenAnswer(c -> {
            FluidStack r = (FluidStack) c.callRealMethod();
            if (r.hasTag() && r.getTag().getInt("temperature") == 400) { if (!mutateInput) r.setTag(r.getTag().copy()); r.getTag().putInt("temperature", 999); }
            return r;
        });
        return s;
    }

    private static void assertPreserved(ResourceTable t, Fixture f) {
        assertNull(t.key(0)); assertEquals(17, t.amount(0)); assertEquals(1, t.quarantinedSize());
        assertEquals(ResourceLocation.parse("removed_mod:resource"), t.quarantined(0).resource());
        PageSnapshot p = t.snapshot(true).get(0); assertArrayEquals(f.payload, p.keys()[0]); assertEquals(1, p.generations()[0]); assertEquals(1, p.orders()[0]);
    }

    @Test void changedCapabilitiesAreQuarantinedWithoutDisablingHealthyItemsOrFluids() throws Exception {
        DiskFileStore files = new DiskFileStore(directory); UnifiedDiskCore orig = UnifiedDiskCoreTest.core(4);
        FrozenKey aff = key(FrozenKey.Kind.ITEM, true), ok = key(FrozenKey.Kind.ITEM, false);
        orig.insert(aff, 17, true); orig.insert(ok, 31, true); orig.insert(key(FrozenKey.Kind.FLUID, false), 91, true);
        CompoundTag raw = decode(aff.payload()); CompoundTag caps = new CompoundTag(); caps.putString("changed_mod:capability", "不能丢弃的原始数据"); raw.put("ForgeCaps", caps);
        byte[] payload = encode(raw);
        var saved = files.save(replaceFirst(Snapshot.freeze(orig), FrozenKey.Kind.ITEM, payload), null);
        byte[] before = manifestBytes(orig.diskId);
        try (var s = mockStatic(ItemStack.class, CALLS_REAL_METHODS)) {
            s.when(() -> ItemStack.of(any(CompoundTag.class))).thenAnswer(c -> { c.<CompoundTag>getArgument(0).remove("ForgeCaps"); return c.callRealMethod(); });
            UnifiedDiskCore loaded = files.load(orig.worldId, orig.diskId);
            assertNull(loaded.items.key(0)); assertEquals(17, loaded.items.amount(0)); assertEquals(1, loaded.items.quarantinedSize());
            assertEquals(ResourceLocation.parse("minecraft:stone"), loaded.items.quarantined(0).resource());
            assertArrayEquals(payload, loaded.items.quarantined(0).payload());
            assertEquals(31, loaded.items.amount(ok)); assertEquals(91, loaded.fluids.total()); assertFalse(loaded.dirty());
            assertEquals(payload.length + ok.payloadBytes() + key(FrozenKey.Kind.FLUID, false).payloadBytes(), loaded.payloadBytes());
            assertArrayEquals(before, manifestBytes(orig.diskId));
            assertEquals(4, loaded.extract(FrozenKey.Kind.ITEM, loaded.items.exactSlot(ok), 4, true));
            files.save(Snapshot.freeze(loaded), saved.manifest());
            UnifiedDiskCore rel = files.load(orig.worldId, orig.diskId);
            assertArrayEquals(payload, rel.items.quarantined(0).payload()); assertEquals(17, rel.items.amount(0)); assertEquals(27, rel.items.amount(ok));
        }
    }

    @ParameterizedTest @EnumSource(FrozenKey.Kind.class)
    void changedIdentitiesPreserveSlotsAndRecoverAfterCompatibleDeserializationReturns(FrozenKey.Kind kind) throws Exception {
        DiskFileStore files = new DiskFileStore(directory); UnifiedDiskCore orig = UnifiedDiskCoreTest.core(2);
        FrozenKey aff = key(kind, true), ok = key(kind, false); long amt = Integer.MAX_VALUE + 17L;
        orig.insert(aff, amt, true); orig.insert(ok, 31, true); var saved = files.save(Snapshot.freeze(orig), null);
        try (var ignored = changeRestoredIdentity(kind, false)) {
            UnifiedDiskCore loaded = files.load(orig.worldId, orig.diskId); ResourceTable t = loaded.table(kind);
            assertEquals(1, t.size()); assertEquals(1, t.quarantinedSize()); assertFalse(t.canCreate());
            assertEquals(amt, t.amount(0)); assertEquals(0, loaded.extract(kind, 0, 1, true));
            assertArrayEquals(aff.payload(), t.quarantined(0).payload()); assertEquals(orig.payloadBytes(), loaded.payloadBytes());
            assertEquals(31, t.amount(ok)); assertFalse(loaded.dirty());
            loaded.extract(kind, t.exactSlot(ok), 31, true); loaded.insert(ok, 7, true);
            assertTrue(files.save(Snapshot.freeze(loaded), saved.manifest()).keySegmentsWritten() > 0);
            PageSnapshot p = files.load(orig.worldId, orig.diskId).table(kind).snapshot(true).get(0);
            assertArrayEquals(aff.payload(), p.keys()[0]); assertEquals(1, p.generations()[0]); assertEquals(1, p.orders()[0]); assertEquals(amt, p.amounts()[0]);
        }
        UnifiedDiskCore rest = files.load(orig.worldId, orig.diskId); ResourceTable t = rest.table(kind);
        assertEquals(0, t.quarantinedSize()); assertEquals(2, t.size()); assertEquals(0, t.exactSlot(aff));
        assertEquals(amt, t.amount(aff)); assertEquals(7, t.amount(ok)); assertArrayEquals(aff.payload(), t.key(0).payload());
    }

    @ParameterizedTest @EnumSource(FrozenKey.Kind.class)
    void deserializerMutationCannotRewriteTheIdentityUsedForValidation(FrozenKey.Kind kind) throws Exception {
        FrozenKey orig = key(kind, true); byte[] payload = orig.payload();
        try (var ignored = changeRestoredIdentity(kind, true)) {
            var fail = assertThrows(FrozenKey.IdentityChangedException.class, () -> FrozenKey.load(kind, payload));
            assertEquals(kind, fail.kind()); assertEquals(orig.resourceId(), fail.resource());
            assertTrue(fail.getMessage().contains(orig.resourceId().toString()));
            assertTrue(fail.getMessage().contains(kind == FrozenKey.Kind.ITEM ? "tag" : "Tag"));
        }
        assertArrayEquals(payload, FrozenKey.load(kind, payload).payload());
    }

    @Test void missingDamageTagRestoresWithExactLookupAndPreservesOriginalBytes() throws Exception {
        DiskFileStore files = new DiskFileStore(directory); UnifiedDiskCore orig = UnifiedDiskCoreTest.core(2);
        ItemStack sword = new ItemStack(Items.IRON_SWORD); FrozenKey canon = FrozenKey.item(sword);
        orig.insert(key(FrozenKey.Kind.ITEM, false), 17, true); orig.insert(canon, 7, true);
        CompoundTag raw = decode(canon.payload()); raw.remove("tag"); byte[] leg = encode(raw);
        var saved = files.save(replaceFirst(Snapshot.freeze(orig), FrozenKey.Kind.ITEM, leg), null);
        UnifiedDiskCore loaded = files.load(orig.worldId, orig.diskId);
        assertEquals(0, loaded.items.quarantinedSize()); assertEquals(1, loaded.items.size());
        assertEquals(24, loaded.items.amount(FrozenKey.queryItem(sword))); assertEquals(0, loaded.items.exactSlot(canon));
        assertEquals(0, loaded.items.key(0).itemStack(1).getDamageValue()); assertArrayEquals(leg, loaded.items.key(0).payload()); assertEquals(leg.length, loaded.payloadBytes());
        files.save(Snapshot.freeze(loaded), saved.manifest());
        UnifiedDiskCore rel = files.load(orig.worldId, orig.diskId);
        assertEquals(24, rel.items.amount(canon)); assertEquals(1, rel.extract(FrozenKey.Kind.ITEM, 0, 1, true));
        assertEquals(23, rel.items.amount(canon)); assertArrayEquals(leg, rel.items.key(0).payload());
    }

    @Test void damageNormalizationPreservesOtherTagsAndRejectsChangesToActualDamage() throws Exception {
        ItemStack leg = new ItemStack(Items.IRON_LEGGINGS); leg.getOrCreateTag().putString("custom", "keep");
        FrozenKey canon = FrozenKey.item(leg); CompoundTag raw = decode(canon.payload()); CompoundTag tag = raw.getCompound("tag"); tag.remove("Damage");
        byte[] bytes = encode(raw); FrozenKey loaded = FrozenKey.load(FrozenKey.Kind.ITEM, bytes);
        assertEquals(canon, loaded); assertEquals("keep", loaded.itemStack(1).getTag().getString("custom")); assertArrayEquals(bytes, loaded.payload());
        tag.putInt("Damage", -1); byte[] bad = encode(raw);
        assertThrows(FrozenKey.IdentityChangedException.class, () -> FrozenKey.load(FrozenKey.Kind.ITEM, bad));
    }

    @ParameterizedTest @EnumSource(FrozenKey.Kind.class)
    void extensionFieldsArePreservedInQuarantineAcrossSavesWithoutDisablingHealthyInventory(FrozenKey.Kind kind) throws Exception {
        DiskFileStore files = new DiskFileStore(directory);
        for (String field : List.of("ForgeData", "mod:component", "legacy_field")) {
            UnifiedDiskCore orig = UnifiedDiskCoreTest.core(2); FrozenKey aff = key(kind, true), ok = key(kind, false);
            long amt = Integer.MAX_VALUE + 17L;
            orig.insert(aff, amt, true); orig.insert(ok, 31, true); orig.insert(key(other(kind), false), 91, true);
            CompoundTag raw = decode(aff.payload());
            if ("ForgeData".equals(field)) { CompoundTag ext = new CompoundTag(); ext.putString("mod:original", "必须保留的扩展数据"); raw.put(field, ext); }
            else if ("mod:component".equals(field)) raw.putLong(field, Long.MAX_VALUE);
            else raw.putString(field, "旧版资源元数据");
            byte[] payload = encode(raw);
            var saved = files.save(replaceFirst(Snapshot.freeze(orig), kind, payload), null); byte[] before = manifestBytes(orig.diskId);
            var diag = assertThrows(FrozenKey.IdentityChangedException.class, () -> FrozenKey.load(kind, payload));
            assertEquals(aff.resourceId(), diag.resource()); assertTrue(diag.getMessage().contains(field));
            UnifiedDiskCore loaded = files.load(orig.worldId, orig.diskId); ResourceTable t = loaded.table(kind);
            assertNull(t.key(0)); assertEquals(amt, t.amount(0)); assertEquals(1, t.quarantinedSize()); assertFalse(t.canCreate());
            assertEquals(0, loaded.extract(kind, 0, 1, true)); assertEquals(31, t.amount(ok)); assertEquals(91, loaded.table(other(kind)).total());
            assertArrayEquals(payload, t.quarantined(0).payload());
            assertEquals(orig.payloadBytes() - aff.payloadBytes() + payload.length, loaded.payloadBytes());
            assertFalse(loaded.dirty()); assertArrayEquals(before, manifestBytes(orig.diskId));
            loaded.extract(kind, t.exactSlot(ok), 31, true); loaded.insert(ok, 7, true);
            assertTrue(files.save(Snapshot.freeze(loaded), saved.manifest()).keySegmentsWritten() > 0);
            UnifiedDiskCore rel = files.load(orig.worldId, orig.diskId); PageSnapshot p = rel.table(kind).snapshot(true).get(0);
            assertArrayEquals(payload, p.keys()[0]); assertEquals(amt, p.amounts()[0]);
            assertEquals(1, p.generations()[0]); assertEquals(1, p.orders()[0]); assertEquals(7, rel.table(kind).amount(ok));
        }
    }

    @ParameterizedTest @EnumSource(FrozenKey.Kind.class)
    void invalidPayloadFieldsStillRejectTheWholeDiskInsteadOfBeingQuarantined(FrozenKey.Kind kind) throws Exception {
        DiskFileStore files = new DiskFileStore(directory);
        for (String prob : List.of("tag_type", "caps_type", "amount_type", "nan", "missing_with_nan")) {
            UnifiedDiskCore core = UnifiedDiskCoreTest.core(2); FrozenKey orig = key(kind, true); core.insert(orig, 17, true);
            CompoundTag raw = decode(orig.payload()); String tf = kind == FrozenKey.Kind.ITEM ? "tag" : "Tag";
            switch (prob) {
                case "tag_type" -> raw.putInt(tf, 1);
                case "caps_type" -> raw.putInt("ForgeCaps", 1);
                case "amount_type" -> raw.putLong(kind == FrozenKey.Kind.ITEM ? "Count" : "Amount", 1L);
                case "nan", "missing_with_nan" -> { raw.getCompound(tf).putDouble("invalid", Double.NaN); if ("missing_with_nan".equals(prob)) raw.putString(kind == FrozenKey.Kind.ITEM ? "id" : "FluidName", "removed_mod:resource"); }
            }
            files.save(replaceFirst(Snapshot.freeze(core), kind, encode(raw)), null); byte[] before = manifestBytes(core.diskId);
            IOException fail = assertThrows(IOException.class, () -> files.load(core.worldId, core.diskId), prob);
            assertFalse(fail instanceof FrozenKey.UnavailableResourceException, prob);
            assertTrue(fail.getMessage().contains(raw.getString(kind == FrozenKey.Kind.ITEM ? "id" : "FluidName")));
            assertTrue(fail.getMessage().contains("slot=0"));
            if ("tag_type".equals(prob) || "caps_type".equals(prob)) assertTrue(fail.getMessage().contains("tag_type".equals(prob) ? tf : "ForgeCaps"));
            assertArrayEquals(before, manifestBytes(core.diskId));
        }
    }

    @ParameterizedTest @EnumSource(FrozenKey.Kind.class)
    void missingEntriesSurviveAmountOnlySavesAndKeyRewrites(FrozenKey.Kind kind) throws Exception {
        Fixture f = missingDisk(kind, 4, 268435456, 0); UnifiedDiskCore core = load(f); ResourceTable t = core.table(kind);
        assertFalse(core.dirty()); assertEquals(1, t.size()); assertEquals(2, t.occupiedSize());
        assertEquals(31, t.total()); assertEquals(48, t.storedTotal()); assertEquals(1, t.first(f.healthy.type()));
        t.forEach((k, a) -> { assertEquals(f.healthy, k); assertEquals(31, a); });
        assertPreserved(t, f); assertEquals(0, core.extract(kind, 0, 17, false)); assertEquals(0, core.extract(kind, 0, 17, true));
        byte[] exp = t.quarantined(0).payload(); exp[0] ^= 1; assertPreserved(t, f);
        assertEquals(f.payload.length + f.healthy.payloadBytes() + key(other(kind), false).payloadBytes(), core.payloadBytes());
        core.insert(f.healthy, 4, true); Snapshot amtOnly = Snapshot.freeze(core);
        assertNull((kind == FrozenKey.Kind.ITEM ? amtOnly.items() : amtOnly.fluids()).get(0).keys());
        var saved = f.files.save(amtOnly, f.saved.manifest());
        assertEquals(0, saved.keySegmentsWritten()); assertEquals(1, saved.amountPagesWritten());
        core = load(f); t = core.table(kind); assertEquals(35, t.amount(f.healthy)); assertPreserved(t, f);
        core.extract(kind, t.exactSlot(f.healthy), 35, true); assertEquals(9, core.insert(f.healthy, 9, true)); assertNotEquals(0, t.exactSlot(f.healthy));
        assertTrue(f.files.save(Snapshot.freeze(core), saved.manifest()).keySegmentsWritten() > 0);
        core = load(f); assertEquals(9, core.table(kind).total()); assertPreserved(core.table(kind), f);
    }

    @ParameterizedTest @EnumSource(FrozenKey.Kind.class)
    void quarantinedSlotsStillConsumeCapacityAndOtherInventoryRemainsUsable(FrozenKey.Kind kind) throws Exception {
        Fixture f = missingDisk(kind, 1, 268435456, 0); UnifiedDiskCore core = load(f);
        assertFalse(core.table(kind).canCreate()); assertEquals(0, core.insert(f.healthy, 1, false)); assertEquals(0, core.insert(f.healthy, 1, true));
        assertEquals(91, core.table(other(kind)).total()); assertEquals(5, core.extract(other(kind), 0, 5, true));
        f.files.save(Snapshot.freeze(core), f.saved.manifest()); assertPreserved(load(f).table(kind), f);
        UnifiedDiskSummary sum = UnifiedDiskSummary.from(core);
        assertEquals(17, kind == FrozenKey.Kind.ITEM ? sum.items() : sum.fluids());
        assertEquals(1, kind == FrozenKey.Kind.ITEM ? sum.itemTypes() : sum.fluidTypes());
    }

    @ParameterizedTest @EnumSource(FrozenKey.Kind.class)
    void quarantinedPayloadStillConsumesSharedByteBudget(FrozenKey.Kind kind) throws Exception {
        Fixture f = missingDisk(kind, 4, 1048576, 700000); UnifiedDiskCore core = load(f);
        FrozenKey large;
        if (kind == FrozenKey.Kind.ITEM) { ItemStack s = f.healthy.itemStack(1); s.getOrCreateTag().putByteArray("large", new byte[400000]); large = FrozenKey.item(s); }
        else { FluidStack s = f.healthy.fluidStack(1); s.getTag().putByteArray("large", new byte[400000]); large = FrozenKey.fluid(s); }
        assertEquals(0, core.insert(large, 1, false)); assertEquals(0, core.insert(large, 1, true));
        assertFalse(core.dirty()); assertPreserved(core.table(kind), f);
    }

    @ParameterizedTest @EnumSource(FrozenKey.Kind.class)
    void restoredRegistrationRecoversExactPayloadCountSlotGenerationAndOrder(FrozenKey.Kind kind) throws Exception {
        DiskFileStore files = new DiskFileStore(directory); UnifiedDiskCore orig = UnifiedDiskCoreTest.core(4);
        FrozenKey miss = key(kind, true), ok = key(kind, false); orig.insert(miss, 17, true); orig.insert(ok, 31, true);
        var saved = files.save(Snapshot.freeze(orig), null); byte[] payload = miss.payload();
        try (var keys = mockStatic(FrozenKey.class, CALLS_REAL_METHODS)) {
            keys.when(() -> FrozenKey.load(kind, payload)).thenThrow(new FrozenKey.MissingResourceException(kind, ResourceLocation.parse(kind == FrozenKey.Kind.ITEM ? "minecraft:stone" : "minecraft:lava")));
            UnifiedDiskCore q = files.load(orig.worldId, orig.diskId); assertEquals(1, q.table(kind).quarantinedSize());
            q.extract(kind, 1, 31, true); q.insert(ok, 7, true);
            saved = files.save(Snapshot.freeze(q), saved.manifest()); assertTrue(saved.keySegmentsWritten() > 0);
        }
        UnifiedDiskCore rest = files.load(orig.worldId, orig.diskId); ResourceTable t = rest.table(kind);
        assertEquals(0, t.quarantinedSize()); assertEquals(2, t.size()); assertEquals(24, t.total());
        assertEquals(0, t.exactSlot(miss)); assertEquals(17, t.amount(miss)); assertArrayEquals(payload, t.key(0).payload());
        PageSnapshot p = t.snapshot(true).get(0); assertEquals(1, p.generations()[0]); assertEquals(1, p.orders()[0]);
        assertEquals(3, p.orders()[t.exactSlot(ok)]); assertEquals(5, rest.extract(kind, 0, 5, true));
        files.save(Snapshot.freeze(rest), saved.manifest()); assertEquals(12, files.load(orig.worldId, orig.diskId).table(kind).amount(miss));
    }

    @Test void malformedPayloadsStillRejectTheWholeDiskAndKeepCheckpoint() throws Exception {
        DiskFileStore files = new DiskFileStore(directory);
        for (String prob : List.of("invalid_id", "invalid_amount", "invalid_nbt")) {
            UnifiedDiskCore core = UnifiedDiskCoreTest.core(4); FrozenKey st = key(FrozenKey.Kind.ITEM, true); core.insert(st, 17, true);
            CompoundTag raw = decode(st.payload()); raw.putString("id", "invalid_id".equals(prob) ? "bad id" : "removed_mod:resource");
            if ("invalid_amount".equals(prob)) raw.putByte("Count", (byte) 2);
            files.save(replaceFirst(Snapshot.freeze(core), FrozenKey.Kind.ITEM, "invalid_nbt".equals(prob) ? new byte[]{10, 0} : encode(raw)), null);
            byte[] before = manifestBytes(core.diskId);
            assertThrows(IOException.class, () -> files.load(core.worldId, core.diskId), prob);
            assertArrayEquals(before, manifestBytes(core.diskId));
        }
    }

    @Test void bothInventoriesCanBeEntirelyQuarantinedWithoutBecomingUnavailable() throws Exception {
        DiskFileStore files = new DiskFileStore(directory); UnifiedDiskCore orig = UnifiedDiskCoreTest.core(1);
        FrozenKey item = key(FrozenKey.Kind.ITEM, true), fluid = key(FrozenKey.Kind.FLUID, true);
        orig.insert(item, 17, true); orig.insert(fluid, 23, true);
        CompoundTag it = decode(item.payload()), ft = decode(fluid.payload()); it.putString("id", "removed_mod:item"); ft.putString("FluidName", "removed_mod:fluid");
        byte[] ip = encode(it), fp = encode(ft);
        var saved = files.save(replaceFirst(replaceFirst(Snapshot.freeze(orig), FrozenKey.Kind.ITEM, ip), FrozenKey.Kind.FLUID, fp), null);
        UnifiedDiskCore loaded = files.load(orig.worldId, orig.diskId);
        assertEquals(0, loaded.items.total()); assertEquals(0, loaded.fluids.total());
        assertEquals(1, loaded.items.quarantinedSize()); assertEquals(1, loaded.fluids.quarantinedSize());
        assertEquals(new UnifiedDiskSummary(17, 23, new long[3], 1, 1, 1, 1), UnifiedDiskSummary.from(loaded));
        assertFalse(loaded.dirty()); assertEquals(0, files.save(Snapshot.freeze(loaded), saved.manifest()).keySegmentsWritten());
        assertArrayEquals(ip, loaded.items.snapshot(true).get(0).keys()[0]); assertArrayEquals(fp, loaded.fluids.snapshot(true).get(0).keys()[0]);
    }

    @Test void quarantineOnLaterPageSurvivesExpansionAndKeepsHighestInsertionOrderReserved() throws Exception {
        DiskFileStore files = new DiskFileStore(directory); UnifiedDiskCore orig = UnifiedDiskCoreTest.core(515);
        for (int i = 0; i < 514; i++) orig.insert(UnifiedDiskCoreTest.variant(i), 17, true);
        CompoundTag raw = decode(orig.items.key(513).payload()); raw.putString("id", "removed_mod:last"); byte[] payload = encode(raw);
        var saved = files.save(replace(Snapshot.freeze(orig), FrozenKey.Kind.ITEM, 513, payload), null);
        UnifiedDiskCore exp = files.load(orig.worldId, orig.diskId, 1024, 1024);
        assertEquals(513, exp.items.size()); assertEquals(1, exp.items.quarantinedSize()); assertFalse(exp.dirty());
        var expSaved = files.save(Snapshot.freeze(exp), saved.manifest()); assertEquals(0, expSaved.keySegmentsWritten());
        exp.extract(FrozenKey.Kind.ITEM, 512, 17, true); FrozenKey next = UnifiedDiskCoreTest.variant(999);
        assertEquals(7, exp.insert(next, 7, true)); assertEquals(512, exp.items.exactSlot(next));
        files.save(Snapshot.freeze(exp), expSaved.manifest());
        UnifiedDiskCore rel = files.load(orig.worldId, orig.diskId);
        assertEquals(17, rel.items.amount(513)); assertArrayEquals(payload, rel.items.quarantined(513).payload());
        PageSnapshot p = rel.items.snapshot(true).get(1);
        assertEquals(514, p.orders()[1]); assertEquals(1, p.generations()[1]); assertEquals(515, p.orders()[0]); assertEquals(2, p.generations()[0]);
        assertEquals(1024, rel.limits.items());
    }

    @ParameterizedTest @EnumSource(FrozenKey.Kind.class)
    void corruptPagesStillRejectDisksContainingMissingResources(FrozenKey.Kind kind) throws Exception {
        Fixture f = missingDisk(kind, 4, 268435456, 0);
        var pages = kind == FrozenKey.Kind.ITEM ? f.saved.manifest().items() : f.saved.manifest().fluids();
        Path page = directory.resolve(f.original.diskId.toString()).resolve(pages.get(0).amounts());
        byte[] bytes = Files.readAllBytes(page); bytes[30] ^= 1; Files.write(page, bytes);
        assertThrows(IOException.class, () -> load(f));
    }
}
