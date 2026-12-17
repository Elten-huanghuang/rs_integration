package com.huanghuang.rsintegration.crafting.graph;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.ExtractionLedger.ReservationToken;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** 开工前需要从公共来源取得的材料，不包含图内上游生产的材料。 */
public record InitialMaterialPlan(Map<MaterialKey, Long> materials, List<Ingredient> reusable,
                           Map<MaterialKey, Map<ResourceLocation, Long>> sourceShares) {
    public InitialMaterialPlan(Map<MaterialKey, Long> materials, List<Ingredient> reusable) {
        this(materials, reusable, Map.of());
    }

    public InitialMaterialPlan {
        materials = Collections.unmodifiableMap(new LinkedHashMap<>(materials));
        reusable = List.copyOf(reusable);
        var shares = new LinkedHashMap<MaterialKey, Map<ResourceLocation, Long>>();
        sourceShares.forEach((key, sources) ->
                shares.put(key, Collections.unmodifiableMap(new LinkedHashMap<>(sources))));
        sourceShares = Collections.unmodifiableMap(shares);
    }

    public static InitialMaterialPlan from(CraftPlanGraph graph) {
        Map<MaterialKey, Long> required = new LinkedHashMap<>();
        Map<MaterialKey, Map<ResourceLocation, Long>> shares = new LinkedHashMap<>();
        graph.allocations().forEach(a -> collect(a.source(), a.material(), a.quantity(), required, shares));
        graph.rootDemands().forEach(root -> root.allocations().forEach(a ->
                collect(a.source(), a.material(), a.quantity(), required, shares)));
        List<Ingredient> reusable = graph.nodes().stream().flatMap(node -> node.inputs().stream())
                .filter(input -> input.consumption().reusableWithinWorkerBatch())
                .map(input -> input.ingredient()).toList();
        return new InitialMaterialPlan(required, reusable, shares);
    }

    /** 已按业务顺序预留实物时，只补本目标在图上获配的扩展份额。 */
    public static InitialMaterialPlan registeredPortion(List<RootAllocation> allocations) {
        Map<MaterialKey, Long> required = new LinkedHashMap<>();
        Map<MaterialKey, Map<ResourceLocation, Long>> shares = new LinkedHashMap<>();
        for (var allocation : allocations) {
            if (allocation.source() instanceof MaterialSource.InitialPool pool && pool.extensionId() != null) {
                collect(pool, allocation.material(), allocation.quantity(), required, shares);
            }
        }
        return new InitialMaterialPlan(required, List.of(), shares);
    }

    private static void collect(MaterialSource source, MaterialKey material, long count,
                                Map<MaterialKey, Long> required, Map<MaterialKey, Map<ResourceLocation, Long>> shares) {
        if (!(source instanceof MaterialSource.InitialPool initial)) return;
        required.merge(material, count, Math::addExact);
        if (initial.extensionId() != null) {
            shares.computeIfAbsent(material, ignored -> new LinkedHashMap<>())
                    .merge(initial.extensionId(), count, Math::addExact);
        }
    }

    /**
     * 按计划预留一批材料。每组拿到独立结算凭据，整批共用端点、报价、额度和预留历史。
     * 调用方持有账本，成功后统一提交；任一组失败就取消整批，不能用其他来源代付。
     */
    public static Optional<List<ReservationToken>> reserveBatch(
            ExtractionLedger ledger, ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
            UUID taskId, @Nullable RSICraftingMaterialSources.Plan plan, @Nullable StockSnapshot quote,
            List<InitialMaterialPlan> groups) {
        var types = new HashSet<Item>();
        for (var group : groups) group.materials.keySet().forEach(key -> types.add(key.item()));
        ledger.setStorageEndpoint(endpoint);
        if (!types.isEmpty()) ledger.useRegisteredSources(player, endpoint, types, taskId, plan);
        List<ReservationToken> tokens = new ArrayList<>(groups.size());
        for (var group : groups) {
            int mark = ledger.reservationMark();
            if (!reserveBatch(ledger, player, quote, group.materials, group.reusable, group.sourceShares)) {
                return Optional.empty();
            }
            tokens.add(ledger.tokenSince(mark));
        }
        return Optional.of(List.copyOf(tokens));
    }

    /** 单组整批结算直接使用调用方准备好的缺料表，不复制材料或收集逐条结算凭据。 */
    public static boolean reserveBatch(
            ExtractionLedger ledger, ServerPlayer player, @Nullable StockSnapshot quote,
            Map<MaterialKey, Long> materials, List<Ingredient> reusable,
            Map<MaterialKey, Map<ResourceLocation, Long>> sourceShares) {
        for (Ingredient ingredient : reusable) ledger.preferResonanceFor(ingredient);
        for (var entry : materials.entrySet()) {
            if (!ledger.reservePlannedMaterial(entry.getKey().toStack(1), entry.getValue(),
                    sourceShares.getOrDefault(entry.getKey(), Map.of()), quote, player)) {
                ledger.cancelUncommittedReservations();
                return false;
            }
        }
        return true;
    }

    /** 用正式取料的口径只读确认缺口。外部报价及读取失败交给正式取料处理。 */
    public static Optional<String> describeKnownInitialShortage(
            ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
            CraftPlanGraph graph, MaterialSourceSelection sources) {
        var plan = from(graph);
        var required = new LinkedHashMap<>(plan.materials());
        required.keySet().removeAll(plan.sourceShares().keySet());
        if (required.isEmpty()) return Optional.empty();

        var types = new HashSet<Item>();
        for (MaterialKey key : required.keySet()) types.add(key.item());
        try (var scope = sources.enter(); var probe = ExtractionLedger.forAcquisition(types)) {
            probe.setStorageEndpoint(endpoint);
            plan.reusable().forEach(probe::preferResonanceFor);
            for (var entry : required.entrySet()) {
                var shortage = probe.readPlannedShortage(entry.getKey().toStack(1), entry.getValue(), player);
                if (shortage != null) return Optional.of(shortage.describe());
            }
            return Optional.empty();
        }
    }
}
