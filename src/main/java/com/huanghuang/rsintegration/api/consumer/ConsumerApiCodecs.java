package com.huanghuang.rsintegration.api.consumer;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.ResourceMatchMode;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnostic;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationSeverity;
import com.huanghuang.rsintegration.api.execution.FailureReason;
import com.huanghuang.rsintegration.api.recipe.RecipeExecutionKind;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** 无传输副作用的 Consumer DTO 编解码器。 */
public final class ConsumerApiCodecs {
    public static final int WIRE_VERSION = 1;
    private static final int MAX_LIST_SIZE = 4096;
    private static final int MAX_MAP_SIZE = 256;
    private static final int MAX_STRING_LENGTH = 1024;
    private static final int MAX_NBT_DEPTH = 64;
    private static final int MAX_NBT_NODES = 16384;

    private ConsumerApiCodecs() {}

    public static <T> void writeResult(FriendlyByteBuf buf, ConsumerResult<T> result,
                                       BiConsumer<FriendlyByteBuf, T> payloadWriter) {
        writeVersion(buf);
        buf.writeBoolean(result.successful());
        if (result.successful()) payloadWriter.accept(buf, result.value());
        writeList(buf, result.diagnostics(), ConsumerApiCodecs::writeConsumerDiagnosticPayload);
        buf.writeBoolean(result.idempotentReplay());
    }

    public static <T> ConsumerResult<T> readResult(FriendlyByteBuf buf, Function<FriendlyByteBuf, T> payloadReader) {
        readVersion(buf);
        T value = buf.readBoolean() ? payloadReader.apply(buf) : null;
        return new ConsumerResult<>(value, readList(buf, ConsumerApiCodecs::readConsumerDiagnosticPayload), buf.readBoolean());
    }

    public static void writeInspectionRequest(FriendlyByteBuf buf, ConsumerInspectionRequest v) { writeVersioned(buf, v, ConsumerApiCodecs::writeInspectionRequestPayload); }
    public static ConsumerInspectionRequest readInspectionRequest(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readInspectionRequestPayload); }

    public static void writeInspectionTicket(FriendlyByteBuf buf, ConsumerInspectionTicket v) { writeVersioned(buf, v, ConsumerApiCodecs::writeInspectionTicketPayload); }
    public static ConsumerInspectionTicket readInspectionTicket(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readInspectionTicketPayload); }

    public static void writeStorageOption(FriendlyByteBuf buf, ConsumerStorageOption v) { writeVersioned(buf, v, ConsumerApiCodecs::writeStorageOptionPayload); }
    public static ConsumerStorageOption readStorageOption(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readStorageOptionPayload); }

    public static void writeStorageOptions(FriendlyByteBuf buf, List<ConsumerStorageOption> v) { writeVersion(buf); writeList(buf, v, ConsumerApiCodecs::writeStorageOptionPayload); }
    public static List<ConsumerStorageOption> readStorageOptions(FriendlyByteBuf buf) { readVersion(buf); return readList(buf, ConsumerApiCodecs::readStorageOptionPayload); }

    public static void writeRecipeCatalogRequest(FriendlyByteBuf buf, ConsumerRecipeCatalogRequest v) { writeVersioned(buf, v, ConsumerApiCodecs::writeRecipeCatalogRequestPayload); }
    public static ConsumerRecipeCatalogRequest readRecipeCatalogRequest(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readRecipeCatalogRequestPayload); }

    public static void writeRecipeCatalogPage(FriendlyByteBuf buf, ConsumerRecipeCatalogPage v) { writeVersioned(buf, v, ConsumerApiCodecs::writeRecipeCatalogPagePayload); }
    public static ConsumerRecipeCatalogPage readRecipeCatalogPage(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readRecipeCatalogPagePayload); }

    public static void writeInspectionPage(FriendlyByteBuf buf, ConsumerInspectionPage v) { writeVersioned(buf, v, ConsumerApiCodecs::writeInspectionPagePayload); }
    public static ConsumerInspectionPage readInspectionPage(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readInspectionPagePayload); }

    public static void writeOrderRequest(FriendlyByteBuf buf, ConsumerOrderRequest v) { writeVersioned(buf, v, ConsumerApiCodecs::writeOrderRequestPayload); }
    public static ConsumerOrderRequest readOrderRequest(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readOrderRequestPayload); }

    public static void writeOrderReceipt(FriendlyByteBuf buf, ConsumerOrderReceipt v) { writeVersioned(buf, v, ConsumerApiCodecs::writeOrderReceiptPayload); }
    public static ConsumerOrderReceipt readOrderReceipt(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readOrderReceiptPayload); }

    public static void writeBatchOrderRequest(FriendlyByteBuf buf, ConsumerBatchOrderRequest v) { writeVersioned(buf, v, ConsumerApiCodecs::writeBatchOrderRequestPayload); }
    public static ConsumerBatchOrderRequest readBatchOrderRequest(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readBatchOrderRequestPayload); }

    public static void writeBatchOrderReceipt(FriendlyByteBuf buf, ConsumerBatchOrderReceipt v) { writeVersioned(buf, v, ConsumerApiCodecs::writeBatchOrderReceiptPayload); }
    public static ConsumerBatchOrderReceipt readBatchOrderReceipt(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readBatchOrderReceiptPayload); }

    public static void writeOrderStatus(FriendlyByteBuf buf, ConsumerOrderStatus v) { writeVersioned(buf, v, ConsumerApiCodecs::writeOrderStatusPayload); }
    public static ConsumerOrderStatus readOrderStatus(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readOrderStatusPayload); }

    public static void writeCancelResult(FriendlyByteBuf buf, ConsumerCancelResult v) { writeVersioned(buf, v, ConsumerApiCodecs::writeCancelResultPayload); }
    public static ConsumerCancelResult readCancelResult(FriendlyByteBuf buf) { return readVersioned(buf, ConsumerApiCodecs::readCancelResultPayload); }

    public static void writeAck(FriendlyByteBuf buf, ConsumerAck ack) { writeVersion(buf); buf.writeBoolean(ack.accepted()); }
    public static ConsumerAck readAck(FriendlyByteBuf buf) { readVersion(buf); return new ConsumerAck(buf.readBoolean()); }

    private static <T> void writeVersioned(FriendlyByteBuf buf, T v, BiConsumer<FriendlyByteBuf, T> w) { writeVersion(buf); w.accept(buf, v); }
    private static <T> T readVersioned(FriendlyByteBuf buf, Function<FriendlyByteBuf, T> r) { readVersion(buf); return r.apply(buf); }

    // ── Payloads ────────────────────────────────────────────────

    private static void writeInspectionRequestPayload(FriendlyByteBuf buf, ConsumerInspectionRequest r) {
        buf.writeResourceLocation(r.consumerId());
        buf.writeUUID(r.requestId().value());
        writeList(buf, r.recipes(), ConsumerApiCodecs::writeRecipeKey);
        writeMachineSelector(buf, r.machineSelector());
        writeStorageSelector(buf, r.storageSelector());
        writeEnum(buf, r.outputDestination());
        buf.writeVarInt(r.options().pageSize());
        buf.writeBoolean(r.options().includeRecursiveSummary());
    }

    private static ConsumerInspectionRequest readInspectionRequestPayload(FriendlyByteBuf buf) {
        return new ConsumerInspectionRequest(
                buf.readResourceLocation(),
                new ConsumerInspectionRequestId(buf.readUUID()),
                readList(buf, ConsumerApiCodecs::readRecipeKey),
                readMachineSelector(buf),
                readStorageSelector(buf),
                readEnum(buf, ConsumerOutputDestination.class),
                new ConsumerInspectionOptions(buf.readVarInt(), buf.readBoolean()));
    }

    private static void writeRecipeKey(FriendlyByteBuf buf, ConsumerRecipeKey key) {
        buf.writeResourceLocation(key.recipeId());
        writeOptional(buf, key.targetOutput(), ConsumerApiCodecs::writeResourceKey);
        if (key.amount() instanceof ConsumerRequestAmount.Executions e) {
            buf.writeByte(0);
            buf.writeVarInt(e.count());
        } else {
            buf.writeByte(1);
            buf.writeVarLong(((ConsumerRequestAmount.OutputUnits) key.amount()).quantity());
        }
        writeStringMap(buf, key.preferences().forcedRecipes(), FriendlyByteBuf::writeResourceLocation);
        writeStringMap(buf, key.preferences().materialLocks(), ConsumerApiCodecs::writeResourceKey);
        writeCollection(buf, key.preferences().excludedRecipes(), FriendlyByteBuf::writeResourceLocation);
    }

    private static ConsumerRecipeKey readRecipeKey(FriendlyByteBuf buf) {
        ResourceLocation recipeId = buf.readResourceLocation();
        IntegrationResourceKey target = readOptional(buf, ConsumerApiCodecs::readResourceKey);
        ConsumerRequestAmount amount = switch (buf.readUnsignedByte()) {
            case 0 -> new ConsumerRequestAmount.Executions(buf.readVarInt());
            case 1 -> new ConsumerRequestAmount.OutputUnits(buf.readVarLong());
            default -> throw new IllegalArgumentException("unknown consumer request amount kind");
        };
        ConsumerPlanningPreferences prefs = new ConsumerPlanningPreferences(
                readStringMap(buf, FriendlyByteBuf::readResourceLocation),
                readStringMap(buf, ConsumerApiCodecs::readResourceKey),
                readCollection(buf, LinkedHashSet::new, FriendlyByteBuf::readResourceLocation));
        return new ConsumerRecipeKey(recipeId, target, amount, prefs);
    }

    private static void writeMachineSelector(FriendlyByteBuf buf, ConsumerMachineSelector s) {
        if (s instanceof ConsumerMachineSelector.AutomaticBound) {
            buf.writeByte(0);
        } else if (s instanceof ConsumerMachineSelector.Exact e) {
            buf.writeByte(1);
            buf.writeResourceLocation(e.dimension());
            buf.writeBlockPos(e.position());
        } else {
            ConsumerMachineSelector.Preferred p = (ConsumerMachineSelector.Preferred) s;
            buf.writeByte(2);
            buf.writeResourceLocation(p.dimension());
            buf.writeBlockPos(p.position());
            buf.writeBoolean(p.allowAutomaticFallback());
        }
    }

    private static ConsumerMachineSelector readMachineSelector(FriendlyByteBuf buf) {
        return switch (buf.readUnsignedByte()) {
            case 0 -> new ConsumerMachineSelector.AutomaticBound();
            case 1 -> new ConsumerMachineSelector.Exact(buf.readResourceLocation(), buf.readBlockPos());
            case 2 -> new ConsumerMachineSelector.Preferred(buf.readResourceLocation(), buf.readBlockPos(), buf.readBoolean());
            default -> throw new IllegalArgumentException("unknown consumer machine selector");
        };
    }

    private static void writeStorageSelector(FriendlyByteBuf buf, ConsumerStorageSelector s) {
        if (s instanceof ConsumerStorageSelector.Default) {
            buf.writeByte(0);
        } else if (s instanceof ConsumerStorageSelector.PlayerInventoryOnly) {
            buf.writeByte(1);
        } else {
            buf.writeByte(2);
            buf.writeUUID(((ConsumerStorageSelector.Explicit) s).storageId().value());
        }
    }

    private static ConsumerStorageSelector readStorageSelector(FriendlyByteBuf buf) {
        return switch (buf.readUnsignedByte()) {
            case 0 -> new ConsumerStorageSelector.Default();
            case 1 -> new ConsumerStorageSelector.PlayerInventoryOnly();
            case 2 -> new ConsumerStorageSelector.Explicit(new ConsumerStorageId(buf.readUUID()));
            default -> throw new IllegalArgumentException("unknown consumer storage selector");
        };
    }

    private static void writeStorageOptionPayload(FriendlyByteBuf buf, ConsumerStorageOption o) {
        buf.writeUUID(o.storageId().value());
        writeString(buf, Component.Serializer.toJson(o.displayName()));
        buf.writeBoolean(o.playerInventoryIncluded());
        buf.writeVarLong(o.revision());
    }

    private static ConsumerStorageOption readStorageOptionPayload(FriendlyByteBuf buf) {
        ConsumerStorageId id = new ConsumerStorageId(buf.readUUID());
        Component name = Component.Serializer.fromJson(readString(buf));
        if (name == null) throw new IllegalArgumentException("storage display name is invalid");
        return new ConsumerStorageOption(id, name, buf.readBoolean(), buf.readVarLong());
    }

    private static void writeRecipeCatalogRequestPayload(FriendlyByteBuf buf, ConsumerRecipeCatalogRequest r) {
        writeRecipeQuery(buf, r.query());
        buf.writeVarInt(r.pageSize());
        buf.writeVarLong(r.cursor());
    }

    private static ConsumerRecipeCatalogRequest readRecipeCatalogRequestPayload(FriendlyByteBuf buf) {
        return new ConsumerRecipeCatalogRequest(readRecipeQuery(buf), buf.readVarInt(), buf.readVarLong());
    }

    private static void writeRecipeCatalogPagePayload(FriendlyByteBuf buf, ConsumerRecipeCatalogPage p) {
        writeRecipeQuery(buf, p.query());
        buf.writeVarLong(p.recipeRevision());
        buf.writeVarLong(p.cursor());
        writeOptional(buf, p.nextCursor(), FriendlyByteBuf::writeVarLong);
        writeList(buf, p.candidates(), ConsumerApiCodecs::writeRecipeCandidate);
    }

    private static ConsumerRecipeCatalogPage readRecipeCatalogPagePayload(FriendlyByteBuf buf) {
        return new ConsumerRecipeCatalogPage(
                readRecipeQuery(buf), buf.readVarLong(), buf.readVarLong(),
                readOptional(buf, FriendlyByteBuf::readVarLong),
                readList(buf, ConsumerApiCodecs::readRecipeCandidate));
    }

    private static void writeRecipeQuery(FriendlyByteBuf buf, ConsumerRecipeQuery q) {
        if (q instanceof ConsumerRecipeQuery.All) {
            buf.writeByte(0);
        } else if (q instanceof ConsumerRecipeQuery.ByRecipeId id) {
            buf.writeByte(1);
            buf.writeResourceLocation(id.recipeId());
        } else if (q instanceof ConsumerRecipeQuery.ByOutput o) {
            buf.writeByte(2);
            writeResourceKey(buf, o.output());
            writeEnum(buf, o.matchMode());
        } else if (q instanceof ConsumerRecipeQuery.ByOutputs o) {
            buf.writeByte(3);
            writeList(buf, o.outputs(), ConsumerApiCodecs::writeResourceKey);
            writeEnum(buf, o.matchMode());
        } else {
            buf.writeByte(4);
            buf.writeResourceLocation(((ConsumerRecipeQuery.ByProcess) q).processId());
        }
    }

    private static ConsumerRecipeQuery readRecipeQuery(FriendlyByteBuf buf) {
        return switch (buf.readUnsignedByte()) {
            case 0 -> new ConsumerRecipeQuery.All();
            case 1 -> new ConsumerRecipeQuery.ByRecipeId(buf.readResourceLocation());
            case 2 -> new ConsumerRecipeQuery.ByOutput(readResourceKey(buf), readEnum(buf, ResourceMatchMode.class));
            case 3 -> new ConsumerRecipeQuery.ByOutputs(readList(buf, ConsumerApiCodecs::readResourceKey), readEnum(buf, ResourceMatchMode.class));
            case 4 -> new ConsumerRecipeQuery.ByProcess(buf.readResourceLocation());
            default -> throw new IllegalArgumentException("unknown consumer recipe query");
        };
    }

    private static void writeRecipeCandidate(FriendlyByteBuf buf, ConsumerRecipeCandidate c) {
        buf.writeResourceLocation(c.recipeId());
        buf.writeResourceLocation(c.processId());
        writeEnum(buf, c.executionKind());
        writeList(buf, c.declaredOutputs(), ConsumerApiCodecs::writeResourceKey);
    }

    private static ConsumerRecipeCandidate readRecipeCandidate(FriendlyByteBuf buf) {
        return new ConsumerRecipeCandidate(buf.readResourceLocation(), buf.readResourceLocation(),
                readEnum(buf, RecipeExecutionKind.class), readList(buf, ConsumerApiCodecs::readResourceKey));
    }

    private static void writeInspectionTicketPayload(FriendlyByteBuf buf, ConsumerInspectionTicket t) {
        buf.writeUUID(t.ticketId().value());
        buf.writeUUID(t.playerId());
        buf.writeResourceLocation(t.consumerId());
        buf.writeVarInt(t.totalRecipes());
        buf.writeVarInt(t.pageSize());
        buf.writeVarLong(t.snapshotRevision());
    }

    private static ConsumerInspectionTicket readInspectionTicketPayload(FriendlyByteBuf buf) {
        return new ConsumerInspectionTicket(new ConsumerInspectionTicketId(buf.readUUID()), buf.readUUID(),
                buf.readResourceLocation(), buf.readVarInt(), buf.readVarInt(), buf.readVarLong());
    }

    private static void writeInspectionPagePayload(FriendlyByteBuf buf, ConsumerInspectionPage p) {
        buf.writeUUID(p.ticketId().value());
        buf.writeVarInt(p.pageIndex());
        writeEnum(buf, p.state());
        writeOptional(buf, p.nextPageIndex(), FriendlyByteBuf::writeVarInt);
        buf.writeVarLong(p.snapshotRevision());
        writeList(buf, p.results(), ConsumerApiCodecs::writeCraftability);
    }

    private static ConsumerInspectionPage readInspectionPagePayload(FriendlyByteBuf buf) {
        return new ConsumerInspectionPage(new ConsumerInspectionTicketId(buf.readUUID()), buf.readVarInt(),
                readEnum(buf, ConsumerInspectionPageState.class), readOptional(buf, FriendlyByteBuf::readVarInt),
                buf.readVarLong(), readList(buf, ConsumerApiCodecs::readCraftability));
    }

    private static void writeCraftability(FriendlyByteBuf buf, ConsumerCraftability c) {
        writeRecipeKey(buf, c.recipe());
        writeEnum(buf, c.status());
        buf.writeVarLong(c.requestedQuantity());
        buf.writeVarLong(c.executableQuantity());
        writeList(buf, c.shortages(), ConsumerApiCodecs::writeShortage);
        writeOptional(buf, c.planId(), (b, id) -> b.writeUUID(id.value()));
        writeList(buf, c.diagnostics(), ConsumerApiCodecs::writeDiagnosticPayload);
    }

    private static ConsumerCraftability readCraftability(FriendlyByteBuf buf) {
        return new ConsumerCraftability(readRecipeKey(buf), readEnum(buf, ConsumerCraftabilityStatus.class),
                buf.readVarLong(), buf.readVarLong(),
                readList(buf, ConsumerApiCodecs::readShortage),
                readOptional(buf, b -> new ConsumerPlanId(b.readUUID())),
                readList(buf, ConsumerApiCodecs::readDiagnosticPayload));
    }

    private static void writeShortage(FriendlyByteBuf buf, ConsumerResourceShortage s) {
        writeResourceKey(buf, s.resource());
        buf.writeVarLong(s.required());
        buf.writeVarLong(s.available());
    }

    private static ConsumerResourceShortage readShortage(FriendlyByteBuf buf) {
        return new ConsumerResourceShortage(readResourceKey(buf), buf.readVarLong(), buf.readVarLong());
    }

    private static void writeOrderRequestPayload(FriendlyByteBuf buf, ConsumerOrderRequest r) {
        buf.writeResourceLocation(r.consumerId());
        buf.writeUUID(r.externalRequestId().value());
        buf.writeUUID(r.planId().value());
    }

    private static ConsumerOrderRequest readOrderRequestPayload(FriendlyByteBuf buf) {
        return new ConsumerOrderRequest(buf.readResourceLocation(),
                new ConsumerExternalRequestId(buf.readUUID()), new ConsumerPlanId(buf.readUUID()));
    }

    private static void writeOrderReceiptPayload(FriendlyByteBuf buf, ConsumerOrderReceipt r) {
        buf.writeUUID(r.orderId().value());
        writeEnum(buf, r.state());
    }

    private static ConsumerOrderReceipt readOrderReceiptPayload(FriendlyByteBuf buf) {
        return new ConsumerOrderReceipt(new ConsumerOrderId(buf.readUUID()), readEnum(buf, ConsumerOrderState.class));
    }

    private static void writeBatchOrderRequestPayload(FriendlyByteBuf buf, ConsumerBatchOrderRequest r) {
        buf.writeResourceLocation(r.consumerId());
        buf.writeUUID(r.batchRequestId().value());
        writeList(buf, r.orders(), ConsumerApiCodecs::writeOrderRequestPayload);
    }

    private static ConsumerBatchOrderRequest readBatchOrderRequestPayload(FriendlyByteBuf buf) {
        return new ConsumerBatchOrderRequest(buf.readResourceLocation(), new ConsumerBatchRequestId(buf.readUUID()),
                readList(buf, ConsumerApiCodecs::readOrderRequestPayload));
    }

    private static void writeBatchOrderReceiptPayload(FriendlyByteBuf buf, ConsumerBatchOrderReceipt r) {
        buf.writeUUID(r.batchRequestId().value());
        writeList(buf, r.entries(), (b, e) -> {
            b.writeUUID(e.externalRequestId().value());
            writeResult(b, e.result(), ConsumerApiCodecs::writeOrderReceiptPayload);
        });
    }

    private static ConsumerBatchOrderReceipt readBatchOrderReceiptPayload(FriendlyByteBuf buf) {
        return new ConsumerBatchOrderReceipt(new ConsumerBatchRequestId(buf.readUUID()),
                readList(buf, b -> new ConsumerBatchOrderEntry(
                        new ConsumerExternalRequestId(b.readUUID()),
                        readResult(b, ConsumerApiCodecs::readOrderReceiptPayload))));
    }

    private static void writeOrderStatusPayload(FriendlyByteBuf buf, ConsumerOrderStatus s) {
        buf.writeUUID(s.orderId().value());
        buf.writeResourceLocation(s.consumerId());
        buf.writeResourceLocation(s.recipeId());
        writeEnum(buf, s.state());
        buf.writeVarLong(s.completedOperations());
        buf.writeVarLong(s.totalOperations());
        buf.writeVarLong(s.runningOperations());
        writeList(buf, s.outputs(), ConsumerApiCodecs::writeOutputResult);
        writeOptional(buf, s.failureReason(), ConsumerApiCodecs::writeEnum);
        writeList(buf, s.diagnostics(), ConsumerApiCodecs::writeDiagnosticPayload);
    }

    private static ConsumerOrderStatus readOrderStatusPayload(FriendlyByteBuf buf) {
        return new ConsumerOrderStatus(new ConsumerOrderId(buf.readUUID()), buf.readResourceLocation(),
                buf.readResourceLocation(), readEnum(buf, ConsumerOrderState.class),
                buf.readVarLong(), buf.readVarLong(), buf.readVarLong(),
                readList(buf, ConsumerApiCodecs::readOutputResult),
                readOptional(buf, b -> readEnum(b, FailureReason.class)),
                readList(buf, ConsumerApiCodecs::readDiagnosticPayload));
    }

    private static void writeOutputResult(FriendlyByteBuf buf, ConsumerOutputResult o) {
        writeResourceKey(buf, o.resource());
        buf.writeVarLong(o.amount());
        writeEnum(buf, o.destination());
        buf.writeBoolean(o.delivered());
    }

    private static ConsumerOutputResult readOutputResult(FriendlyByteBuf buf) {
        return new ConsumerOutputResult(readResourceKey(buf), buf.readVarLong(),
                readEnum(buf, ConsumerOutputDestination.class), buf.readBoolean());
    }

    private static void writeCancelResultPayload(FriendlyByteBuf buf, ConsumerCancelResult r) {
        buf.writeUUID(r.orderId().value());
        writeEnum(buf, r.state());
    }

    private static ConsumerCancelResult readCancelResultPayload(FriendlyByteBuf buf) {
        return new ConsumerCancelResult(new ConsumerOrderId(buf.readUUID()), readEnum(buf, ConsumerOrderState.class));
    }

    private static void writeResourceKey(FriendlyByteBuf buf, IntegrationResourceKey r) {
        writeEnum(buf, r.kind());
        buf.writeResourceLocation(r.id());
        CompoundTag id = r.identity();
        validateTag(id, 0, new int[]{0});
        buf.writeNbt(id);
    }

    private static IntegrationResourceKey readResourceKey(FriendlyByteBuf buf) {
        IntegrationResourceKey.ResourceKind kind = readEnum(buf, IntegrationResourceKey.ResourceKind.class);
        ResourceLocation id = buf.readResourceLocation();
        CompoundTag identity = buf.readNbt();
        CompoundTag safe = identity == null ? new CompoundTag() : identity;
        validateTag(safe, 0, new int[]{0});
        return new IntegrationResourceKey(kind, id, safe);
    }

    private static void writeDiagnosticPayload(FriendlyByteBuf buf, IntegrationDiagnostic d) {
        writeEnum(buf, d.code());
        writeEnum(buf, d.severity());
        writeOptional(buf, d.sourceId(), FriendlyByteBuf::writeResourceLocation);
        writeStringMap(buf, d.attributes(), ConsumerApiCodecs::writeString);
    }

    private static IntegrationDiagnostic readDiagnosticPayload(FriendlyByteBuf buf) {
        return new IntegrationDiagnostic(
                readEnum(buf, IntegrationDiagnosticCode.class),
                readEnum(buf, IntegrationSeverity.class),
                readOptional(buf, FriendlyByteBuf::readResourceLocation),
                readStringMap(buf, ConsumerApiCodecs::readString));
    }

    private static void writeConsumerDiagnosticPayload(FriendlyByteBuf buf, ConsumerDiagnostic d) {
        writeEnum(buf, d.code());
        writeEnum(buf, d.severity());
        writeString(buf, d.detail());
        buf.writeBoolean(d.retryable());
    }

    private static ConsumerDiagnostic readConsumerDiagnosticPayload(FriendlyByteBuf buf) {
        return new ConsumerDiagnostic(readEnum(buf, ConsumerDiagnosticCode.class),
                readEnum(buf, IntegrationSeverity.class), readString(buf), buf.readBoolean());
    }

    // ── Primitives & safety bounds ──────────────────────────────

    private static void validateTag(@Nullable Object value, int depth, int[] nodes) {
        if (value == null) return;
        if (depth > MAX_NBT_DEPTH || ++nodes[0] > MAX_NBT_NODES) {
            throw new IllegalArgumentException("NBT payload is too complex");
        }
        if (value instanceof CompoundTag compound) {
            for (String key : compound.getAllKeys()) {
                if (key.length() > MAX_STRING_LENGTH) throw new IllegalArgumentException("NBT key is too long");
                validateTag(compound.get(key), depth + 1, nodes);
            }
        } else if (value instanceof ListTag list) {
            for (int i = 0; i < list.size(); i++) validateTag(list.get(i), depth + 1, nodes);
        }
    }

    private static void writeVersion(FriendlyByteBuf buf) { buf.writeVarInt(WIRE_VERSION); }

    private static void readVersion(FriendlyByteBuf buf) {
        int v = buf.readVarInt();
        if (v != WIRE_VERSION) throw new IllegalArgumentException("unsupported consumer wire version: " + v);
    }

    private static void writeString(FriendlyByteBuf buf, String v) {
        if (v.length() > MAX_STRING_LENGTH) throw new IllegalArgumentException("string is too long");
        buf.writeUtf(v, MAX_STRING_LENGTH);
    }

    private static String readString(FriendlyByteBuf buf) { return buf.readUtf(MAX_STRING_LENGTH); }

    private static <E extends Enum<E>> void writeEnum(FriendlyByteBuf buf, E v) { writeString(buf, v.name()); }

    private static <E extends Enum<E>> E readEnum(FriendlyByteBuf buf, Class<E> type) {
        String name = readString(buf);
        try {
            return Enum.valueOf(type, name);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown " + type.getSimpleName() + ": " + name, e);
        }
    }

    private static <T> void writeOptional(FriendlyByteBuf buf, @Nullable T v, BiConsumer<FriendlyByteBuf, T> w) {
        buf.writeBoolean(v != null);
        if (v != null) w.accept(buf, v);
    }

    @Nullable
    private static <T> T readOptional(FriendlyByteBuf buf, Function<FriendlyByteBuf, T> r) {
        return buf.readBoolean() ? r.apply(buf) : null;
    }

    private static <T> void writeList(FriendlyByteBuf buf, List<T> list, BiConsumer<FriendlyByteBuf, T> w) {
        if (list.size() > MAX_LIST_SIZE) throw new IllegalArgumentException("list is too large");
        buf.writeVarInt(list.size());
        for (T v : list) w.accept(buf, v);
    }

    private static <T> List<T> readList(FriendlyByteBuf buf, Function<FriendlyByteBuf, T> r) {
        int size = readSize(buf);
        List<T> out = new ArrayList<>(size);
        for (int i = 0; i < size; i++) out.add(r.apply(buf));
        return List.copyOf(out);
    }

    private static <T, C extends Collection<T>> void writeCollection(FriendlyByteBuf buf, C col, BiConsumer<FriendlyByteBuf, T> w) {
        if (col.size() > MAX_LIST_SIZE) throw new IllegalArgumentException("collection is too large");
        buf.writeVarInt(col.size());
        for (T v : col) w.accept(buf, v);
    }

    private static <T, C extends Collection<T>> C readCollection(FriendlyByteBuf buf, Function<Integer, C> factory,
                                                                Function<FriendlyByteBuf, T> r) {
        int size = readSize(buf);
        C out = factory.apply(size);
        for (int i = 0; i < size; i++) out.add(r.apply(buf));
        return out;
    }

    private static <T> void writeStringMap(FriendlyByteBuf buf, Map<String, T> map, BiConsumer<FriendlyByteBuf, T> w) {
        if (map.size() > MAX_MAP_SIZE) throw new IllegalArgumentException("map is too large");
        buf.writeVarInt(map.size());
        map.forEach((k, v) -> { writeString(buf, k); w.accept(buf, v); });
    }

    private static <T> Map<String, T> readStringMap(FriendlyByteBuf buf, Function<FriendlyByteBuf, T> r) {
        int size = buf.readVarInt();
        if (size < 0 || size > MAX_MAP_SIZE) throw new IllegalArgumentException("invalid map size: " + size);
        Map<String, T> out = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) out.put(readString(buf), r.apply(buf));
        return Map.copyOf(out);
    }

    private static int readSize(FriendlyByteBuf buf) {
        int size = buf.readVarInt();
        if (size < 0 || size > MAX_LIST_SIZE) throw new IllegalArgumentException("invalid collection size: " + size);
        return size;
    }
}
