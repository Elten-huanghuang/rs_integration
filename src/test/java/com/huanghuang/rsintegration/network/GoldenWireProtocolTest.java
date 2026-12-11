package com.huanghuang.rsintegration.network;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.consumer.ConsumerApiCodecs;
import com.huanghuang.rsintegration.api.consumer.ConsumerCraftability;
import com.huanghuang.rsintegration.api.consumer.ConsumerCraftabilityStatus;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionOptions;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionPage;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionPageState;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionRequest;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionRequestId;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionTicketId;
import com.huanghuang.rsintegration.api.consumer.ConsumerMachineSelector;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderId;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderState;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderStatus;
import com.huanghuang.rsintegration.api.consumer.ConsumerOutputDestination;
import com.huanghuang.rsintegration.api.consumer.ConsumerOutputResult;
import com.huanghuang.rsintegration.api.consumer.ConsumerPlanId;
import com.huanghuang.rsintegration.api.consumer.ConsumerPlanningPreferences;
import com.huanghuang.rsintegration.api.consumer.ConsumerRecipeKey;
import com.huanghuang.rsintegration.api.consumer.ConsumerRequestAmount;
import com.huanghuang.rsintegration.api.consumer.ConsumerResourceShortage;
import com.huanghuang.rsintegration.api.consumer.ConsumerResult;
import com.huanghuang.rsintegration.api.consumer.ConsumerStorageId;
import com.huanghuang.rsintegration.api.consumer.ConsumerStorageSelector;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnostic;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationSeverity;
import com.huanghuang.rsintegration.api.execution.FailureReason;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Modifier;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Target;
import com.huanghuang.rsintegration.feature.enchanting.EnchantingRestockResultPacket;
import com.huanghuang.rsintegration.feature.reforging.ReforgingRestockResultPacket;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockRequestPacket;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockResultPacket;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.huanghuang.rsintegration.network.binding.MachineRenamePacket;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;
import com.huanghuang.rsintegration.network.machine.MachineAutomationBlockBatchPacket;
import com.huanghuang.rsintegration.network.machine.MachineCollectPacket;
import com.huanghuang.rsintegration.network.machine.MachineFavoritesSyncPacket;
import com.huanghuang.rsintegration.network.machine.RSBindingSyncPacket;
import com.huanghuang.rsintegration.network.machine.UnbindMachinePacket;
import com.huanghuang.rsintegration.network.transfer.StoreAllPacket;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P0 Golden Wire Protocol Lock: captures deterministic byte-for-byte hashes for
 * core network packets and {@link ConsumerApiCodecs}. Any codec consolidation in
 * P1 must produce the exact same bytes on the wire.
 */
class GoldenWireProtocolTest extends BootstrapTest {
    private static final UUID UUID_1 = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID UUID_2 = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    private static final UUID UUID_3 = UUID.fromString("12345678-9abc-def0-1234-56789abcdef0");
    private static final ResourceLocation OVERWORLD = ResourceLocation.parse("minecraft:overworld");
    private static final ResourceLocation NETHER = ResourceLocation.parse("minecraft:the_nether");

    @Test
    void locksByteForByteWireCompatibilityAcrossCorePacketsAndConsumerCodecs() {
        Map<String, String> hashes = new LinkedHashMap<>();

        // 1. Machine & binding packets
        BindingInfo binding = new BindingInfo(
                "example:terminal", OVERWORLD, new BlockPos(4, 65, -9),
                "block.example.machine", "Machine", "example:machine",
                null, UUID_1, new MachineEndpointId(UUID_2), "NorthFurnace");
        RSBindingSyncPacket sync = new RSBindingSyncPacket(List.of(binding), 42L, 1, 3);
        hashes.put("RSBindingSyncPacket", RsiTestKit.sha256Hex(
                RsiTestKit.encodeBytes(sync::encode)));

        UnbindMachinePacket unbind = new UnbindMachinePacket(NETHER, new BlockPos(-123, 87, 654));
        hashes.put("UnbindMachinePacket", RsiTestKit.sha256Hex(
                RsiTestKit.encodeBytes(unbind::encode)));

        MachineRenamePacket rename = new MachineRenamePacket(UUID_1, new MachineEndpointId(UUID_2), "Furnace-A");
        hashes.put("MachineRenamePacket", RsiTestKit.roundTripAndSha256(
                rename, b -> MachineRenamePacket.encode(rename, b), MachineRenamePacket::decode));

        MachineCollectPacket collect = new MachineCollectPacket(
                OVERWORLD, new BlockPos(1, 64, 2), UUID_1, new MachineEndpointId(UUID_2), true);
        hashes.put("MachineCollectPacket", RsiTestKit.roundTripAndSha256(
                collect, collect::encode, MachineCollectPacket::decode));

        MachineFavoriteKey k1 = new MachineFavoriteKey(OVERWORLD, new BlockPos(1, 64, 2), "mod||block.a");
        MachineFavoriteKey k2 = new MachineFavoriteKey(OVERWORLD, new BlockPos(3, 64, 4), "mod||block.b");
        MachineFavoritesSyncPacket favs = new MachineFavoritesSyncPacket(List.of(k1), List.of(k2));
        hashes.put("MachineFavoritesSyncPacket", RsiTestKit.sha256Hex(
                RsiTestKit.encodeBytes(b -> MachineFavoritesSyncPacket.encode(favs, b))));

        MachineAutomationBlockBatchPacket blockBatch = new MachineAutomationBlockBatchPacket(List.of(k1, k2), true);
        hashes.put("MachineAutomationBlockBatchPacket", RsiTestKit.sha256Hex(
                RsiTestKit.encodeBytes(b -> MachineAutomationBlockBatchPacket.encode(blockBatch, b))));

        // 2. Transfer & restock packets
        StoreAllPacket storeAll = new StoreAllPacket(
                Target.BEYOND_DIMENSIONS, EnumSet.of(Modifier.SHIFT, Modifier.CONTROL));
        hashes.put("StoreAllPacket", RsiTestKit.hex(
                RsiTestKit.encodeBytes(b -> StoreAllPacket.encode(storeAll, b))));

        VillagerRestockRequestPacket vrReq = new VillagerRestockRequestPacket(3);
        hashes.put("VillagerRestockRequestPacket", RsiTestKit.roundTripAndSha256(
                vrReq, b -> VillagerRestockRequestPacket.encode(vrReq, b), VillagerRestockRequestPacket::decode));

        VillagerRestockResultPacket vrRes = new VillagerRestockResultPacket(
                VillagerRestockResultPacket.Status.PARTIAL, 2, 5,
                List.of(new VillagerRestockResultPacket.Missing(new ItemStack(Items.EMERALD, 1), 7)));
        hashes.put("VillagerRestockResultPacket", RsiTestKit.sha256Hex(
                RsiTestKit.encodeBytes(b -> VillagerRestockResultPacket.encode(vrRes, b))));

        EnchantingRestockResultPacket enchRes = new EnchantingRestockResultPacket(
                EnchantingRestockResultPacket.Status.PARTIAL, 12, 52);
        hashes.put("EnchantingRestockResultPacket", RsiTestKit.roundTripAndSha256(
                enchRes, b -> EnchantingRestockResultPacket.encode(enchRes, b), EnchantingRestockResultPacket::decode));

        ReforgingRestockResultPacket refRes = new ReforgingRestockResultPacket(
                ReforgingRestockResultPacket.Status.COMPLETE, 16, 0);
        hashes.put("ReforgingRestockResultPacket", RsiTestKit.roundTripAndSha256(
                refRes, b -> ReforgingRestockResultPacket.encode(refRes, b), ReforgingRestockResultPacket::decode));

        // 3. ConsumerApiCodecs
        CompoundTag tag = new CompoundTag();
        tag.putString("k", "v");
        IntegrationResourceKey diamond = new IntegrationResourceKey(
                IntegrationResourceKey.ResourceKind.ITEM,
                ResourceLocation.parse("minecraft:diamond"), tag);
        ConsumerRecipeKey recipeKey = new ConsumerRecipeKey(
                ResourceLocation.parse("test:recipe"),
                diamond,
                new ConsumerRequestAmount.OutputUnits(7L),
                new ConsumerPlanningPreferences(
                        Map.of("slot", ResourceLocation.parse("test:forced")),
                        Map.of("mat", diamond),
                        Set.of(ResourceLocation.parse("test:excluded"))));
        ConsumerInspectionRequest inspReq = new ConsumerInspectionRequest(
                ResourceLocation.parse("test:consumer"),
                new ConsumerInspectionRequestId(UUID_1),
                List.of(recipeKey),
                new ConsumerMachineSelector.Preferred(OVERWORLD, new BlockPos(1, 64, 2), true),
                new ConsumerStorageSelector.Explicit(new ConsumerStorageId(UUID_2)),
                ConsumerOutputDestination.PLAYER_INVENTORY,
                new ConsumerInspectionOptions(32, true));
        hashes.put("ConsumerInspectionRequest", RsiTestKit.roundTripAndSha256(
                inspReq, b -> ConsumerApiCodecs.writeInspectionRequest(b, inspReq),
                ConsumerApiCodecs::readInspectionRequest));

        IntegrationDiagnostic diag = new IntegrationDiagnostic(
                IntegrationDiagnosticCode.SNAPSHOT_STALE,
                IntegrationSeverity.WARNING,
                ResourceLocation.parse("test:source"),
                Map.of("reason", "test"));
        ConsumerInspectionPage page = new ConsumerInspectionPage(
                new ConsumerInspectionTicketId(UUID_1), 0, ConsumerInspectionPageState.COMPLETE, null, 9L,
                List.of(
                        new ConsumerCraftability(
                                recipeKey, ConsumerCraftabilityStatus.READY, 2L, 2L,
                                List.of(), new ConsumerPlanId(UUID_3), List.of()),
                        new ConsumerCraftability(
                                recipeKey, ConsumerCraftabilityStatus.MISSING_MATERIALS, 2L, 0L,
                                List.of(new ConsumerResourceShortage(diamond, 4L, 1L)),
                                null, List.of(diag))));
        hashes.put("ConsumerInspectionPage", RsiTestKit.roundTripAndSha256(
                page, b -> ConsumerApiCodecs.writeInspectionPage(b, page),
                ConsumerApiCodecs::readInspectionPage));

        ConsumerResult<ConsumerOrderStatus> orderRes = ConsumerResult.success(new ConsumerOrderStatus(
                new ConsumerOrderId(UUID_3),
                ResourceLocation.parse("test:consumer"),
                ResourceLocation.parse("test:recipe"),
                ConsumerOrderState.DELIVERING,
                2L, 5L, 1L,
                List.of(new ConsumerOutputResult(diamond, 4L, ConsumerOutputDestination.RS_NETWORK, false)),
                FailureReason.TIMEOUT,
                List.of(diag)));
        hashes.put("ConsumerOrderStatusResult", RsiTestKit.roundTripAndSha256(
                orderRes,
                b -> ConsumerApiCodecs.writeResult(b, orderRes, ConsumerApiCodecs::writeOrderStatus),
                b -> ConsumerApiCodecs.readResult(b, ConsumerApiCodecs::readOrderStatus)));

        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("RSBindingSyncPacket", "6a661eedcbcca44c015d09560b9d2cfacaeed7d02a079c1eecbff10bd2f5b4ea");
        expected.put("UnbindMachinePacket", "9d70dbaaaa154e504589c96337c6f3ef676a90ba7df078171d434a57e2d8fd61");
        expected.put("MachineRenamePacket", "0ca953303845610f3353f62ecb0a4dea15d23144b5bb63365f7b17bc0724eb18");
        expected.put("MachineCollectPacket", "22e2c778820ae9a0907565b6ce0069274ea2e0ab64d3cf043ea31ff60b8ad5bf");
        expected.put("MachineFavoritesSyncPacket", "da83c787edc55791ce97a76dbac9dc6110f11a785886196f76ec9f601c16381d");
        expected.put("MachineAutomationBlockBatchPacket", "ed069ebf90fb32533d2039a37e9c49cd095abc1a49af3dbcf7937056a3732065");
        expected.put("StoreAllPacket", "0203");
        expected.put("VillagerRestockRequestPacket", "084fed08b978af4d7d196a7446a86b58009e636b611db16211b65a9aadff29c5");
        expected.put("VillagerRestockResultPacket", "21743dec452b75669adc97ca54d5b1116b392912286601b369ae26c2f0ab5d25");
        expected.put("EnchantingRestockResultPacket", "550348780aa617324e12178daabf14b5e3d62156097300bb617e008f72312b57");
        expected.put("ReforgingRestockResultPacket", "6e4d39af77594eafef002365d2cb6ce62e7003e2b6f367c7f6f7ba35239a2a49");
        expected.put("ConsumerInspectionRequest", "fe79575ca2440cfe7a5236c13c9624fb289894b56f163a03aff1c54b7334a4fe");
        expected.put("ConsumerInspectionPage", "32430dd822de3a4fb6797b0ba815fc98f183c9185c6cfe3b8ad18d3176aad730");
        expected.put("ConsumerOrderStatusResult", "46a26775c86543eb67eb2bf4be7e679ad4c7b73fd8f49ebdaf0343808e96ec99");

        assertEquals(expected, hashes);
    }
}
