package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.crafting.plan.client.MissingMaterialBookmarkList;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.feature.pattern.PatternPendingPreview;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.PatternPreviewBatch;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse.Detail;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.Collections;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Bounds checks for corrupt plan and graph collection lengths. */
class PlanResponsePacketBoundsTest extends BootstrapTest {

    private static final int OVERSIZED_COUNT = PlanResponsePacket.MAX_DECODE_COUNT + 1;

    @Test
    void unavailableDependencyKeepsTheExistingWireCodeAndDisplaysTheIngredient() {
        var dependency = new ResourceLocation("crabbersdelight", "pearl");
        var plan = PlanResponse.incomplete(new ResourceLocation("test", "divine_pearl"),
                new ItemStack(Items.ENDER_PEARL), 1, null, null, null, null, null, null, Map.of(),
                IntegrationDiagnostic.unavailableDependency(dependency));
        FriendlyByteBuf buf = buffer();
        try {
            new PlanResponsePacket(plan).encode(buf);
            var decoded = PlanResponsePacket.decode(buf).plan();
            var diagnostic = decoded.diagnostics().get(0);
            assertEquals(IntegrationDiagnosticCode.MISSING_MATERIALS, diagnostic.code());
            assertEquals(IntegrationDiagnostic.Severity.WARNING, diagnostic.severity());
            var message = assertInstanceOf(TranslatableContents.class, diagnostic.clientMessage().getContents());
            assertEquals("rsi.plan.failure.dependency_unavailable", message.getKey());
            assertEquals(dependency.toString(), message.getArgs()[0]);
        } finally {
            buf.release();
        }
    }

    @Test
    void unresolvedPatternShowsOnlyTheAffectedMaterialAndReasonAfterRoundTrip() {
        var recipe = ResourceLocation.parse("test:pattern");
        var output = new ItemStack(Items.IRON_INGOT, 2);
        var unknown = new PatternBoundary(null, true);
        var root = PatternPendingPreview.root(recipe, output, 3, null, null, null, null, null, unknown);
        var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(root, 1L)).plan();
        assertEquals("minecraft:iron_ingot", decoded.diagnostics().get(0).arguments().get(2));
        assertEquals("6", decoded.diagnostics().get(0).arguments().get(3));

        var normal = new MaterialRef(ResourceLocation.parse("minecraft:gold_ingot"), "");
        var limited = new MaterialRef(ResourceLocation.parse("minecraft:iron_axe"), "{Damage:9}", false, true);
        var fluid = MaterialRef.fluid(ResourceLocation.parse("minecraft:water"));
        for (var candidate : List.of(limited, fluid)) {
            var alternatives = candidate.isFluid() ? List.of(fluid) : List.of(normal, candidate);
            var demand = new IngredientRef(alternatives, 2).withPatternBoundary(unknown);
            var result = PureRecipePlanner.pendingFreshOutput(demand, Map.of());
            var preview = PatternPendingPreview.result(recipe, output, 1, null, null, null, null, null,
                    PatternStamp.DISABLED, result);
            var plan = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(preview, 2L)).plan();
            var diagnostic = plan.diagnostics().get(0);
            assertTrue(diagnostic.patternReadOnly());
            assertNull(plan.graph());
            assertEquals(candidate.resourceId().toString(), diagnostic.arguments().get(2));
            assertFalse(diagnostic.arguments().toString().contains("Damage"));
            var message = assertInstanceOf(TranslatableContents.class, diagnostic.clientMessage().getContents());
            assertEquals(candidate.isFluid() ? "rsi.plan.failure.native_pattern_fluid"
                    : "rsi.plan.failure.native_pattern_predicate", message.getKey());
        }
    }

    @Test
    void nativePreviewUsesExistingDiagnosticWireAndDoesNotConvertDisplayRowsToStock() {
        var recipe = ResourceLocation.parse("test:pattern_root");
        var network = new StorageReference(new StorageBackendId("refinedstorage"), "authorized_network");
        var stamp = new PatternStamp(network, UUID.randomUUID(), PatternStamp.Mode.AUTHORIZED, 1L, 0L);
        ItemStack output = new ItemStack(Items.IRON_INGOT, 3);
        var absent = PatternTarget.of(output);
        var emptyStack = output.copy();
        emptyStack.setTag(new CompoundTag());
        var empty = PatternTarget.of(emptyStack);
        var boundary = new PatternBoundary(absent, false);
        var grouping = PatternPendingPreview.rootGrouping(stamp, output, 5, boundary);
        assertEquals(15L, grouping.groups().get(0).amount());
        assertEquals(-1, grouping.groups().get(0).allocations().get(0).consumer());
        assertEquals(15L, grouping.groups().get(0).allocations().get(0).amount());

        var base = PatternPendingPreview.root(recipe, output, 5, null, null, null, null, network, boundary);
        var repeated = new NativePatternPreview.Row(false, ResourceLocation.parse("minecraft:iron_ingot"),
                "same display", 17, false, 6);
        var first = new NativePatternPreview(NativePatternPreview.Status.OK, List.of(repeated, repeated),
                0, Map.of(), true, 1_000_000L);
        var fluid = new NativePatternPreview.Row(true, ResourceLocation.parse("minecraft:water"),
                "", 0, true, 200);
        var second = new NativePatternPreview(NativePatternPreview.Status.MISSING, List.of(fluid),
                0, Map.of(), false, 2_000_000L);
        var stock = new PatternBatchStock.Check(PatternBatchStock.Status.UNKNOWN, Map.of(), Map.of(), Map.of(),
                Detail.INCOMPLETE_PREVIEW);
        var batch = new PatternPreviewBatch(List.of(new PatternPreviewBatch.Entry(absent, 15L, first),
                new PatternPreviewBatch.Entry(empty, 2L, second)), stock, true);
        var plan = PatternPendingPreview.withNativeResults(base, batch);
        FriendlyByteBuf buf = buffer();
        try {
            new PlanResponsePacket(plan).encode(buf);
            var decoded = PlanResponsePacket.decode(buf).plan();
            assertFalse(decoded.success());
            assertTrue(decoded.executionBlocked());
            assertEquals(PlanOutcome.UNSUPPORTED_SEMANTICS, decoded.outcome());
            assertTrue(decoded.materials().isEmpty());
            assertTrue(decoded.missing().isEmpty());
            assertNull(decoded.graph());
            assertEquals(network, decoded.storageReference());
            assertEquals(plan.diagnostics(), decoded.diagnostics());
            assertTrue(decoded.diagnostics().stream().allMatch(IntegrationDiagnostic::patternReadOnly));
            var groups = decoded.diagnostics().stream().filter(d -> d.arguments().get(1).equals("native_group")).toList();
            assertEquals(2, groups.size());
            assertEquals(List.of("1","2"), groups.stream().map(d -> d.arguments().get(2)).toList());
            assertEquals(List.of("ABSENT","EMPTY"), groups.stream().map(d -> d.arguments().get(5)).toList());
            assertEquals(List.of("OK","MISSING"), groups.stream().map(d -> d.arguments().get(6)).toList());
            var rows = decoded.diagnostics().stream().filter(d -> d.arguments().get(1).equals("native_row")).toList();
            assertEquals(3, rows.size(), "碰撞的显示行不是物料账；不应被显示器再合并");
            assertEquals("fluid", rows.get(2).arguments().get(4));
            assertEquals("missing", rows.get(2).arguments().get(8));
            assertEquals("200", rows.get(2).arguments().get(9));
            var message = assertInstanceOf(TranslatableContents.class, rows.get(2).clientMessage().getContents());
            assertEquals("rsi.plan.native_preview.row_fluid", message.getKey());
            assertTrue(decoded.diagnostics().stream().noneMatch(d -> d.arguments().get(1).equals("native_conflict")));
        } finally {
            buf.release();
        }
    }

    @Test
    void nativePreviewBoundsVisibleRowsAndKeepsRealLongSharedDeficitSeparate() {
        var output = new ItemStack(Items.GOLD_INGOT);
        var target = PatternTarget.of(output);
        var base = PatternPendingPreview.root(ResourceLocation.parse("test:pattern"), output, 1,
                null, null, null, null, null, new PatternBoundary(target, false));
        var row = new NativePatternPreview.Row(false, ResourceLocation.parse("minecraft:copper_ingot"), "", 7, false, 1);
        var other = PatternTarget.of(new ItemStack(Items.IRON_INGOT));
        var copper = FrozenKey.item(new ItemStack(Items.COPPER_INGOT));
        long deficit = 5_000_000_000L;
        var stock = new PatternBatchStock.Check(PatternBatchStock.Status.CONFLICT, Map.of(copper, deficit + 7L),
                Map.of(), Map.of(copper, deficit), Detail.SHORTAGE);
        var preview = new NativePatternPreview(NativePatternPreview.Status.OK, Collections.nCopies(32, row),
                5, Map.of(copper, deficit + 7L), true, 0L);
        var batch = new PatternPreviewBatch(List.of(new PatternPreviewBatch.Entry(target, 1L, preview),
                new PatternPreviewBatch.Entry(other, 1L, preview)), stock, false);
        var plan = PatternPendingPreview.withNativeResults(base, batch);
        assertEquals(24L, plan.diagnostics().stream().filter(d -> d.arguments().get(1).equals("native_row")).count());
        var omitted = plan.diagnostics().stream().filter(d -> d.arguments().get(1).equals("native_rows_omitted")).toList();
        assertEquals(List.of("25","25"), omitted.stream().map(d -> d.arguments().get(3)).toList());
        var conflicts = plan.diagnostics().stream().filter(d -> d.arguments().get(1).equals("native_conflict")).toList();
        assertEquals(1, conflicts.size());
        assertEquals(Long.toString(deficit), conflicts.get(0).arguments().get(6));
        assertFalse(plan.success());
        assertTrue(plan.executionBlocked());
        var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(plan, 1L)).plan();
        var key = IngredientKey.of(new ItemStack(Items.COPPER_INGOT));
        assertEquals(Map.of(key, deficit), PlanMaterialBill.draftGaps(decoded));
        assertEquals(new PlanResponse.Availability(deficit + 7, 7, deficit), decoded.materials().get(key));
        assertFalse(decoded.canConfirmExecution());
        assertTrue(MissingMaterialBookmarkList.from(decoded).isEmpty());
    }

    @Test
    void nativeDraftUsesMarkedQuantitiesBeyondDiagnosticLimitWithoutSubtractingStockTwice() {
        var output = new ItemStack(Items.OAK_STAIRS, 4);
        var target = PatternTarget.of(output);
        var base = PatternPendingPreview.root(ResourceLocation.parse("minecraft:oak_stairs"), output, 1,
                null, null, null, null, null, new PatternBoundary(target, false));
        var log = ResourceLocation.parse("minecraft:oak_log");
        var ordinary = new NativePatternPreview.Row(false, log, "", 7, false, 24);
        var rows = new ArrayList<>(Collections.nCopies(12, ordinary));
        rows.add(new NativePatternPreview.Row(false, log, "", 3, true, 2));
        rows.add(new NativePatternPreview.Row(false, log, "", 3, true, 0));
        var tagged = new ItemStack(Items.OAK_LOG);
        tagged.getOrCreateTag().putInt("variant", 1);
        rows.add(new NativePatternPreview.Row(false, log, "…", 0, true, 5, IngredientKey.of(tagged)));
        var first = new NativePatternPreview(NativePatternPreview.Status.MISSING, rows, 0, Map.of(), false, 0);
        var second = new NativePatternPreview(NativePatternPreview.Status.MISSING,
                List.of(new NativePatternPreview.Row(false, log, "", 3, true, 1)), 0, Map.of(), false, 0);
        var batch = new PatternPreviewBatch(List.of(new PatternPreviewBatch.Entry(target, 4, first),
                new PatternPreviewBatch.Entry(PatternTarget.of(new ItemStack(Items.OAK_SLAB)), 6, second)),
                PatternBatchStock.unknown(), true);
        var response = PatternPendingPreview.withNativeResults(base, batch);
        var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(response, 1L)).plan();
        var plain = IngredientKey.of(new ItemStack(Items.OAK_LOG));
        assertEquals(Map.of(plain, 3L, IngredientKey.of(tagged), 5L), PlanMaterialBill.draftGaps(decoded));
        assertEquals(3, decoded.materials().get(plain).available());
        assertTrue(decoded.executionBlocked());
        assertFalse(decoded.canConfirmExecution());
    }

    @Test
    void roundTripPreservesNetShortageSeparatelyFromGrossDemandAndNbt() {
        var intermediate = com.huanghuang.rsintegration.crafting.model.IngredientKey.of(
                new ItemStack(net.minecraft.world.item.Items.IRON_INGOT));
        ItemStack strict = new ItemStack(net.minecraft.world.item.Items.POTION);
        strict.getOrCreateTag().putString("Potion", "minecraft:water");
        var raw = com.huanghuang.rsintegration.crafting.model.IngredientKey.of(strict);
        var materials = Map.of(intermediate, new PlanResponse.Availability(64, 0, 0),
                raw, new PlanResponse.Availability(10, 2, 3));
        var plan = new PlanResponse(false, "", new ItemStack(net.minecraft.world.item.Items.DIAMOND),
                List.of(), materials, List.of(), "test:recipe");
        FriendlyByteBuf buf = buffer();
        try {
            new PlanResponsePacket(plan).encode(buf);
            PlanResponse decoded = PlanResponsePacket.decode(buf).plan();
            org.junit.jupiter.api.Assertions.assertEquals(materials, decoded.materials());
            var entries = MissingMaterialBookmarkList.textEntries(decoded);
            org.junit.jupiter.api.Assertions.assertEquals(1, entries.size());
            org.junit.jupiter.api.Assertions.assertEquals(3, entries.get(0).missingCount());
            org.junit.jupiter.api.Assertions.assertEquals(strict.getTag(), entries.get(0).bookmark().getTag());
        } finally {
            buf.release();
        }
    }

    @Test
    void decodeRejectsNegativeMaterialShortage() {
        FriendlyByteBuf buf = packetPrefix();
        try {
            buf.writeVarInt(0);
            buf.writeVarInt(1);
            com.huanghuang.rsintegration.crafting.model.IngredientKey.of(
                    new ItemStack(net.minecraft.world.item.Items.IRON_INGOT)).write(buf);
            buf.writeVarLong(2);
            buf.writeVarLong(0);
            buf.writeVarLong(-1);
            assertThrows(DecoderException.class, () -> PlanResponsePacket.decode(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void decodeRejectsMaliciousStepCountBeforeAllocating() {
        FriendlyByteBuf buf = packetPrefix();
        buf.writeVarInt(Integer.MAX_VALUE);

        Throwable thrown = assertThrows(DecoderException.class,
                () -> PlanResponsePacket.decode(buf));
        assertFalse(thrown instanceof OutOfMemoryError);
    }

    @Test
    void decodeRejectsNegativeStepCount() {
        FriendlyByteBuf buf = packetPrefix();
        buf.writeVarInt(-1);

        assertThrows(DecoderException.class, () -> PlanResponsePacket.decode(buf));
    }

    @Test
    void graphRejectsEveryOversizedCollectionCount() {
        assertGraphCountRejected(buf -> buf.writeVarInt(OVERSIZED_COUNT));
        assertGraphCountRejected(buf -> {
            writeNodeHeader(buf);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
        assertGraphCountRejected(buf -> {
            writeNodeHeader(buf);
            buf.writeVarInt(0);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
        assertGraphCountRejected(buf -> {
            writeNodeHeader(buf);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
        assertGraphCountRejected(buf -> {
            writeNodeHeader(buf);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
        assertGraphCountRejected(buf -> {
            buf.writeVarInt(0);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
        assertGraphCountRejected(buf -> {
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
        assertGraphCountRejected(buf -> {
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(1);
            buf.writeItem(ItemStack.EMPTY);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
        assertGraphCountRejected(buf -> {
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
        assertGraphCountRejected(buf -> {
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
        // 节点、边、根、缺料、拓扑、魔力费用都为空后，检查材料候选的两层数量。
        assertGraphCountRejected(buf -> {
            for (int i = 0; i < 6; i++) buf.writeVarInt(0);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
        assertGraphCountRejected(buf -> {
            for (int i = 0; i < 6; i++) buf.writeVarInt(0);
            buf.writeVarInt(1);
            buf.writeItem(ItemStack.EMPTY);
            buf.writeVarInt(OVERSIZED_COUNT);
        });
    }

    @Test
    void graphGridRejectsMoreThanNineSlotsAndAnUnknownInput() {
        for (int size : List.of(10, 1)) {
            FriendlyByteBuf buf = buffer();
            try {
                buf.writeVarInt(1);
                buf.writeVarInt(1);
                buf.writeVarInt(0);
                buf.writeResourceLocation(ResourceLocation.parse("test:grid"));
                buf.writeUtf("generic");
                buf.writeVarInt(1);
                buf.writeItem(ItemStack.EMPTY);
                for (int i = 0; i < 4; i++) buf.writeVarInt(0);
                buf.writeBoolean(false);
                buf.writeVarInt(0);
                buf.writeByte(3);
                buf.writeByte(3);
                buf.writeByte(size);
                buf.writeVarInt(1);
                buf.writeVarInt(1);
                assertThrows(DecoderException.class, () -> PlanResponsePacket.readGraph(buf));
            } finally {
                buf.release();
            }
        }
    }

    @Test
    void truncatedGraphFailsInsteadOfReturningPartialView() {
        FriendlyByteBuf buf = buffer();
        buf.writeVarInt(1);
        buf.writeVarInt(1);

        assertThrows(RuntimeException.class, () -> PlanResponsePacket.readGraph(buf));
    }

    @Test
    void decodeRejectsOversizedRecipeIdUtf() {
        FriendlyByteBuf buf = buffer();
        buf.writeBoolean(true);
        buf.writeUtf("x".repeat(257), 32767);

        assertThrows(DecoderException.class, () -> PlanResponsePacket.decode(buf));
    }

    @Test
    void encodeRejectsEveryOversizedBusinessString() {
        assertEncodeRejected(plan("x".repeat(257), "Target", null, null,
                List.of(), List.of(), null, null, Set.of()));
        assertEncodeRejected(plan("test:recipe", "x".repeat(257), null, null,
                List.of(), List.of(), null, null, Set.of()));
        assertEncodeRejected(plan("test:recipe", "Target", "x".repeat(129), null,
                List.of(), List.of(), null, null, Set.of()));
        assertEncodeRejected(plan("test:recipe", "Target", null, "x".repeat(129),
                List.of(), List.of(), null, null, Set.of()));
        assertEncodeRejected(plan("test:recipe", "Target", null, null,
                List.of("x".repeat(2049)), List.of(), null, null, Set.of()));
        // modWarnings / embers name arrays are Components now, not length-capped
        // Strings — their bound is Component encoding, covered by vanilla.
        assertEncodeRejected(plan("test:recipe", "Target", null, null,
                List.of(), List.of(), null, null, Set.of("x".repeat(129))));
    }

    private static PlanResponse plan(String recipeId, String targetName,
                                     String executionModType, String executionDimension,
                                     List<String> missing, List<Component> warnings,
                                     Component[] aspectNames, Component[] inputNames,
                                     Set<String> boundMachineTypes) {
        return new PlanResponse(true, targetName, ItemStack.EMPTY, List.of(), Map.of(),
                missing, recipeId, executionModType, executionDimension, 0, 0, 0,
                warnings, 1, null, aspectNames, inputNames, 0, false, false,
                false, null, boundMachineTypes, Map.of(), null, null);
    }

    private static void assertEncodeRejected(PlanResponse plan) {
        FriendlyByteBuf buf = buffer();
        assertThrows(io.netty.handler.codec.EncoderException.class,
                () -> new PlanResponsePacket(plan).encode(buf));
    }

    private static void assertGraphCountRejected(Consumer<FriendlyByteBuf> writer) {
        FriendlyByteBuf buf = buffer();
        buf.writeVarInt(1);
        writer.accept(buf);
        assertThrows(DecoderException.class, () -> PlanResponsePacket.readGraph(buf));
    }

    private static FriendlyByteBuf packetPrefix() {
        FriendlyByteBuf buf = buffer();
        buf.writeBoolean(true);
        buf.writeUtf("test:recipe");
        buf.writeUtf("Target");
        buf.writeItem(ItemStack.EMPTY);
        return buf;
    }

    private static void writeNodeHeader(FriendlyByteBuf buf) {
        buf.writeVarInt(1);
        buf.writeVarInt(0);
        buf.writeResourceLocation(ResourceLocation.parse("test:node"));
        buf.writeUtf("generic", 128);
        buf.writeVarInt(1);
        buf.writeItem(ItemStack.EMPTY);
    }

    private static FriendlyByteBuf buffer() {
        return new FriendlyByteBuf(Unpooled.buffer());
    }
}
