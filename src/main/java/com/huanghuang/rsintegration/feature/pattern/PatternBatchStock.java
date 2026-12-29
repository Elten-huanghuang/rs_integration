package com.huanghuang.rsintegration.feature.pattern;

import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.MaterialUse;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RawTagIdentity;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;

import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 阶段二只读材料联合核验：现有实物供给和原生外料共用一个原网额度，绝不执行预留或抽取。 */
public final class PatternBatchStock {
    private PatternBatchStock() {}

    public enum Status { VERIFIED, CONFLICT, UNKNOWN, OVERFLOW }

    public enum Detail {
        NONE, INCOMPLETE_PREVIEW, UNKNOWN_RSI_SOURCE, RAW_IDENTITY_UNVERIFIED, AMBIGUOUS_RAW_TAG,
        STOCK_UNAVAILABLE, CARRIED_UNVERIFIED, NETWORK_SOURCE_DISABLED, AMOUNT_LIMIT,
        AMOUNT_OVERFLOW, SIMULATION_UNVERIFIED, STOCK_CHANGED, SHORTAGE
    }

    /** 普通消费端的真实初始物料，而不是该端口计划产生的中间物或外部报价。 */
    public record InitialLine(StackKey logical, long amount, @Nullable FrozenKey emptyTagAlias) {}

    public record InitialUse(PatternStamp stamp, MaterialSourceSelection sources,
                             Map<FrozenKey, InitialLine> lines, Detail detail) {
        public InitialUse {
            Objects.requireNonNull(stamp);
            Objects.requireNonNull(sources);
            Objects.requireNonNull(detail);
            lines = Map.copyOf(lines);
        }
    }

    /** 已核准的同网需求、普通初料份额及实测不足数量。UNKNOWN 不伪造缺口。 */
    public record Check(Status status, Map<FrozenKey, Long> required, Map<FrozenKey, Long> sameNetworkRsi,
                        Map<FrozenKey, Long> deficits, Detail detail) {
        public Check {
            Objects.requireNonNull(status);
            Objects.requireNonNull(detail);
            required = Map.copyOf(required);
            sameNetworkRsi = Map.copyOf(sameNetworkRsi);
            deficits = Map.copyOf(deficits);
            if (status != Status.CONFLICT && !deficits.isEmpty()) {
                throw new IllegalArgumentException("unverified shortage");
            }
        }
    }

    @FunctionalInterface
    public interface StockReader {
        /** 在原网按精确原始身份返回全部请求键的当前可读余额，未存储=0；不确定返回 null。 */
        @Nullable Map<FrozenKey, Long> read(Set<FrozenKey> keys);
    }

    @FunctionalInterface
    public interface InventoryReader {
        /** 按此次选定的随身来源查询实际用到的类型；不允许使用合并后的网络总库存。 */
        @Nullable Map<StackKey, Long> read(Set<Item> itemTypes);
    }

    @FunctionalInterface
    public interface SimulationReader {
        /** 同一原网、每个已合并精确键只模拟一次可提取数量，绝不真实扣料。 */
        @Nullable Map<FrozenKey, Long> read(Map<FrozenKey, Long> required);
    }

    public static Check unknown() {
        return unknown(Detail.INCOMPLETE_PREVIEW);
    }

    public static Check unknown(Detail detail) {
        return failed(Status.UNKNOWN, detail);
    }

    private static Check failed(Status status, Detail detail) {
        return new Check(status, Map.of(), Map.of(), Map.of(), detail);
    }

    /**
     * PurePlanGraphAdapter 的实际供给回放是 FIFO：初始批先入账，每次生产/归还批追加。
     * 因此每个精确规划键的初始实物支付量等于累计 MaterialUse 的实物份额，封顶于初始余额。
     * 不重建图，不复制全库存；燃料已先从求解库存扣除，在此计回普通订单的初料。
     */
    public static InitialUse capture(PlanningSnapshot snapshot, PureRecipePlanner.Result plan) {
        var stamp = snapshot.patternStamp();
        var sources = snapshot.preferences().materialSources();
        if (plan.materialFlow() == null || !plan.hasPendingPatterns()) {
            return new InitialUse(stamp, sources, Map.of(), Detail.UNKNOWN_RSI_SOURCE);
        }
        var flow = plan.materialFlow();
        if (snapshot.frozenTerminal() == null && snapshot.extensionStock().isEmpty()
                && plan.steps().isEmpty() && flow.outputTarget() && !flow.additionalOutput()
                && flow.excludedInitialOutput() == null && flow.roots().size() == 1 && flow.events().size() == 1
                && flow.events().get(0) instanceof PureRecipePlanner.PatternDemand demand
                && demand.consumer() == -1 && demand.port() == 0 && demand.demand().equals(flow.roots().get(0))
                && demand.amount() == demand.demand().count()) {
            // 明确新做的整根直接委托，没有普通支付项，不需要伪造普通库存读取成功。
            return new InitialUse(stamp, sources, Map.of(), Detail.NONE);
        }
        if (!snapshot.networkStockReadable()) {
            return new InitialUse(stamp, sources, Map.of(), Detail.UNKNOWN_RSI_SOURCE);
        }
        Map<StackKey, Long> consumed = new LinkedHashMap<>();
        Map<StackKey, Long> initial = snapshot.availableItems();
        try {
            if (snapshot.frozenTerminal() != null) {
                for (var run : snapshot.frozenTerminal().runs()) {
                    for (var fuel : run.fuel()) {
                        consumed.merge(fuel.key(), (long) fuel.quantity(), Math::addExact);
                        if (consumed.get(fuel.key()) > initial.getOrDefault(fuel.key(), 0L)) {
                            return new InitialUse(stamp, sources, Map.of(), Detail.UNKNOWN_RSI_SOURCE);
                        }
                    }
                }
            }
            var excludedOutput = flow.excludedInitialOutput();
            Set<MaterialRef> predictedDynamic = new LinkedHashSet<>();
            for (var event : flow.events()) {
                if (event instanceof PureRecipePlanner.Production production) {
                    if (dynamic(production.output())) predictedDynamic.add(production.output());
                    for (var output : production.recipe().guaranteedOutputs().keySet()) {
                        if (dynamic(output)) predictedDynamic.add(output);
                    }
                    for (var returned : production.inputReturns().values()) {
                        if (dynamic(returned.material())) predictedDynamic.add(returned.material());
                    }
                    continue;
                }
                if (!(event instanceof MaterialUse use)) continue;
                // sourceShares 属于独立报价，不能当作原生网络里的实物。
                for (var materialUse : use.materials().entrySet()) {
                    MaterialRef material = materialUse.getKey();
                    if (material.equals(excludedOutput)) continue;
                    if (dynamic(material)) {
                        // 真实初始库存投影只含确定身份。此类预测状态必须有之前的产物/返还事件证据。
                        if (!predictedDynamic.contains(material)) {
                            return new InitialUse(stamp, sources, Map.of(), Detail.UNKNOWN_RSI_SOURCE);
                        }
                        continue;
                    }
                    // 原规划流体凭据会归一化原始身份及来源；此处不猜测其同网份额。
                    if (!material.isItem()) {
                        return new InitialUse(stamp, sources, Map.of(), Detail.UNKNOWN_RSI_SOURCE);
                    }
                    Item item = BuiltInRegistries.ITEM.getOptional(material.itemId()).orElse(null);
                    if (item == null || item == Items.AIR) {
                        return new InitialUse(stamp, sources, Map.of(), Detail.RAW_IDENTITY_UNVERIFIED);
                    }
                    StackKey logical = StackKey.fromCanonical(item, material.nbt());
                    long before = consumed.getOrDefault(logical, 0L);
                    long available = Math.max(0L, initial.getOrDefault(logical, 0L) - before);
                    long amount = Math.min(available, materialUse.getValue());
                    if (amount > 0L) {
                        // 严格槽位的原始空 Tag 与无 Tag 不可由归一后的普通键猜测。
                        if (material.nbt().isEmpty()
                                && (use.demand().slotBinding() != null
                                    || use.demand().nbtMatchMode() == NbtMatchMode.STACK_IDENTITY)
                                && use.demand().rawTagIdentity() != RawTagIdentity.ABSENT) {
                            return new InitialUse(stamp, sources, Map.of(), Detail.RAW_IDENTITY_UNVERIFIED);
                        }
                        consumed.put(logical, Math.addExact(before, amount));
                    }
                }
            }
            Map<FrozenKey, InitialLine> lines = new LinkedHashMap<>();
            for (var entry : consumed.entrySet()) {
                StackKey logical = entry.getKey();
                // 水/岩浆桶的规划可用量还可能含后端派生容器。不能根据聚合余额猜实物份额。
                if (logical.item() == Items.WATER_BUCKET || logical.item() == Items.LAVA_BUCKET) {
                    return new InitialUse(stamp, sources, Map.of(), Detail.UNKNOWN_RSI_SOURCE);
                }
                ItemStack stack = logical.toStack();
                if (stack.isEmpty() || !logical.equals(StackKey.of(stack, true))
                        || !stack.areCapsCompatible((CapabilityDispatcher) null)) {
                    return new InitialUse(stamp, sources, Map.of(), Detail.RAW_IDENTITY_UNVERIFIED);
                }
                FrozenKey key = FrozenKey.item(stack);
                FrozenKey alias = null;
                if (stack.getTag() == null) {
                    ItemStack emptyTag = stack.copy();
                    emptyTag.setTag(new CompoundTag());
                    if (emptyTag.getTag() == null || !emptyTag.getTag().isEmpty()) {
                        return new InitialUse(stamp, sources, Map.of(), Detail.RAW_IDENTITY_UNVERIFIED);
                    }
                    alias = FrozenKey.item(emptyTag);
                    if (alias.equals(key)) {
                        return new InitialUse(stamp, sources, Map.of(), Detail.RAW_IDENTITY_UNVERIFIED);
                    }
                }
                if (lines.putIfAbsent(key, new InitialLine(logical, entry.getValue(), alias)) != null) {
                    return new InitialUse(stamp, sources, Map.of(), Detail.RAW_IDENTITY_UNVERIFIED);
                }
            }
            return new InitialUse(stamp, sources, lines, Detail.NONE);
        } catch (ArithmeticException overflow) {
            return new InitialUse(stamp, sources, Map.of(), Detail.AMOUNT_OVERFLOW);
        } catch (RuntimeException | LinkageError unsupported) {
            return new InitialUse(stamp, sources, Map.of(), Detail.RAW_IDENTITY_UNVERIFIED);
        }
    }

    /**
     * 调用方只可在同一授权请求的所有分组均已取得预览后调用。验证按一次当前原网余额、
     * 原有网络优先分配规则及真实随身来源进行，再按合计数量做精确模拟；不持有物料锁。
     */
    public static Check verify(InitialUse initial, List<NativePatternPreview> previews,
                               StockReader stocks, InventoryReader carried, SimulationReader simulate) {
        if (initial.detail() == Detail.AMOUNT_OVERFLOW) return failed(Status.OVERFLOW, initial.detail());
        if (initial.detail() != Detail.NONE) return unknown(initial.detail());
        if (initial.stamp().mode() != PatternStamp.Mode.AUTHORIZED || initial.stamp().reference() == null
                || initial.stamp().player() == null || initial.stamp().version() <= 0L || previews.isEmpty()) {
            return unknown();
        }
        Map<FrozenKey, Long> required = new LinkedHashMap<>();
        try {
            for (var preview : previews) {
                if (preview == null || preview.status() != NativePatternPreview.Status.OK || !preview.externalVerified()) {
                    return unknown();
                }
                for (var entry : preview.external().entrySet()) {
                    if (entry.getValue() <= 0L) return unknown();
                    required.merge(entry.getKey(), entry.getValue(), Math::addExact);
                }
            }
            if (!initial.sources().storageNetwork() && !required.isEmpty()) {
                return unknown(Detail.NETWORK_SOURCE_DISABLED);
            }

            Set<FrozenKey> query = new LinkedHashSet<>(required.keySet());
            if (initial.sources().storageNetwork()) {
                initial.lines().forEach((key, line) -> {
                    query.add(key);
                    if (line.emptyTagAlias() != null) query.add(line.emptyTagAlias());
                });
            }
            Map<FrozenKey, Long> stock = query.isEmpty() ? Map.of() : stocks.read(Set.copyOf(query));
            if (!completeNonnegative(query, stock)) return unknown(Detail.STOCK_UNAVAILABLE);

            Map<FrozenKey, Long> sameNetwork = new LinkedHashMap<>();
            Map<StackKey, Long> carriedNeeded = new LinkedHashMap<>();
            Set<Item> carriedTypes = new LinkedHashSet<>();
            for (var entry : initial.lines().entrySet()) {
                var line = entry.getValue();
                long available = stock.getOrDefault(entry.getKey(), 0L);
                if (initial.sources().storageNetwork() && line.emptyTagAlias() != null
                        && stock.getOrDefault(line.emptyTagAlias(), 0L) > 0L) {
                    // StackKey 会把原生 null/空 Tag 合并。存在别名库存时来源不可精确复核。
                    return unknown(Detail.AMBIGUOUS_RAW_TAG);
                }
                if (initial.sources().storageNetwork() && line.amount() > Integer.MAX_VALUE
                        && available >= Integer.MAX_VALUE) {
                    // 原生可见缓存 int 饱和不能证明网络优先实际应负责多少份额。
                    return unknown(Detail.AMOUNT_LIMIT);
                }
                long network = initial.sources().storageNetwork() ? Math.min(line.amount(), available) : 0L;
                if (network > 0L) {
                    sameNetwork.put(entry.getKey(), network);
                    required.merge(entry.getKey(), network, Math::addExact);
                }
                long remaining = line.amount() - network;
                if (remaining > 0L) {
                    carriedNeeded.merge(line.logical(), remaining, Math::addExact);
                    carriedTypes.add(line.logical().item());
                }
            }
            if (!carriedNeeded.isEmpty()) {
                if (!initial.sources().inventory() && !initial.sources().backpacks()) {
                    return unknown(Detail.CARRIED_UNVERIFIED);
                }
                Map<StackKey, Long> inventory = carried.read(Set.copyOf(carriedTypes));
                if (inventory == null) return unknown(Detail.CARRIED_UNVERIFIED);
                for (var entry : carriedNeeded.entrySet()) {
                    if (inventory.getOrDefault(entry.getKey(), 0L) < entry.getValue()) {
                        return unknown(Detail.CARRIED_UNVERIFIED);
                    }
                }
            }
            if (required.values().stream().anyMatch(amount -> amount > Integer.MAX_VALUE)) {
                return unknown(Detail.AMOUNT_LIMIT);
            }
            if (required.isEmpty()) return new Check(Status.VERIFIED, required, sameNetwork, Map.of(), Detail.NONE);
            // 仅对最终去重总额做一次模拟；可见库存不是可提取权限或实际提取能力的证明。
            Map<FrozenKey, Long> extractable = simulate.read(Map.copyOf(required));
            if (!completeNonnegative(required.keySet(), extractable)) return unknown(Detail.SIMULATION_UNVERIFIED);
            Map<FrozenKey, Long> deficits = new LinkedHashMap<>();
            for (var entry : required.entrySet()) {
                long amount = entry.getValue();
                long simulated = extractable.get(entry.getKey());
                if (simulated > amount) return unknown(Detail.SIMULATION_UNVERIFIED);
                if (simulated < amount) deficits.put(entry.getKey(), amount - simulated);
                else if (stock.get(entry.getKey()) < amount) {
                    // 两份读数不一致，网络优先源份额或原生计算快照已不可靠，不能当已核准。
                    return unknown(Detail.STOCK_CHANGED);
                }
            }
            return deficits.isEmpty()
                    ? new Check(Status.VERIFIED, required, sameNetwork, Map.of(), Detail.NONE)
                    : new Check(Status.CONFLICT, required, sameNetwork, deficits, Detail.SHORTAGE);
        } catch (ArithmeticException overflow) {
            return failed(Status.OVERFLOW, Detail.AMOUNT_OVERFLOW);
        } catch (RuntimeException | LinkageError unavailable) {
            return unknown(Detail.STOCK_UNAVAILABLE);
        }
    }

    private static boolean dynamic(MaterialRef material) {
        return material.runtimeNbt() || material.constrainedNbt();
    }

    private static boolean completeNonnegative(Set<FrozenKey> keys, @Nullable Map<FrozenKey, Long> counts) {
        if (counts == null) return false;
        for (FrozenKey key : keys) {
            Long amount = counts.get(key);
            if (amount == null || amount < 0L) return false;
        }
        return true;
    }
}
