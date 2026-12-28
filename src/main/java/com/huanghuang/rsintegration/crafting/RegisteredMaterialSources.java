package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.api.ApiServiceRegistry;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources.*;
import com.huanghuang.rsintegration.api.RSIPlanExtensions;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;

import javax.annotation.Nullable;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 将扩展材料源快照转换为规划数据，并管理其共享额度。 */
public final class RegisteredMaterialSources {
    public static final String QUOTE_CHANGED = "rsi.plan.failure.material_quote_changed";
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

    private RegisteredMaterialSources() {}

    private record Registration(RSIPlanExtensions.Source toggle, Source source) {}
    record Pool(ResourceLocation source, ResourceLocation id) {}
    record Stock(ResourceLocation source, StackKey key, Pool pool, BigInteger cost, long limit) {}
    public record Share(ResourceLocation source, StackKey key, long count) {}
    /** 确认时只需保留实际用到的变体和计价条件，无需缓存玩家的全部可用物品。 */
    public record QuotedVariant(ResourceLocation source, StackKey key, ResourceLocation pool, BigInteger unitCost) {}

    /** 只为扩展来源保留有序历史；回调可以长期持有以前的快照。 */
    static final class ReservationHistory {
        private final Map<ResourceLocation, Map<Integer, Allocation>> bySource = new HashMap<>();

        void add(ResourceLocation source, int entryId, Allocation allocation) {
            bySource.computeIfAbsent(source, ignored -> new LinkedHashMap<>()).put(entryId, allocation);
        }

        void remove(ResourceLocation source, int entryId) {
            var allocations = bySource.get(source);
            if (allocations == null) return;
            allocations.remove(entryId);
            if (allocations.isEmpty()) bySource.remove(source);
        }

        List<Allocation> earlier(ResourceLocation source) {
            var allocations = bySource.get(source);
            return allocations == null ? List.of() : List.copyOf(allocations.values());
        }
    }

    public static boolean register(ResourceLocation id, RSIPlanExtensions.Source toggle, Source source) {
        return RSICraftingMaterialSources.register(id, toggle, source);
    }

    public static boolean hasEnabled(MaterialSourceSelection selection) {
        var enabled = switches(selection);
        return registrations().stream().anyMatch(entry -> enabled.contains(entry.getValue().toggle()));
    }

    private static List<Map.Entry<ResourceLocation, Registration>> registrations() {
        return ApiServiceRegistry.sortedSnapshot(RSICraftingMaterialSources.class, Object[].class)
                .entrySet().stream()
                .map(entry -> Map.entry(entry.getKey(),
                        new Registration((RSIPlanExtensions.Source) entry.getValue()[0],
                                (Source) entry.getValue()[1])))
                .toList();
    }

    private static EnumSet<RSIPlanExtensions.Source> switches(MaterialSourceSelection selection) {
        var enabled = EnumSet.noneOf(RSIPlanExtensions.Source.class);
        if (selection.inventory()) enabled.add(RSIPlanExtensions.Source.INVENTORY);
        if (selection.storageNetwork()) enabled.add(RSIPlanExtensions.Source.STORAGE_NETWORK);
        if (selection.backpacks()) enabled.add(RSIPlanExtensions.Source.BACKPACKS);
        return enabled;
    }

    public static Context context(ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
                                  MaterialSourceSelection selection, Set<Item> types, Phase phase,
                                  @Nullable Plan plan, @Nullable UUID taskId) {
        var network = Optional.ofNullable(endpoint).map(value -> value.session().reference())
                .map(reference -> new RSIPlanExtensions.Network(reference.backendId().value(), reference.networkId()));
        return new Context(player, network, switches(selection), types, phase,
                Optional.ofNullable(plan), Optional.ofNullable(taskId));
    }

    public static StockSnapshot capture(Context context) {
        if (context.player().getServer() == null || !context.player().getServer().isSameThread()) {
            return StockSnapshot.EMPTY;
        }
        Map<Pool, BigInteger> balances = new HashMap<>();
        Map<StackKey, List<Stock>> offers = new LinkedHashMap<>();
        for (var entry : registrations()) {
            if (!context.enabledSources().contains(entry.getValue().toggle())) continue;
            try {
                Snapshot snapshot = entry.getValue().source().snapshot(context);
                ResourceLocation id = entry.getKey();
                Map<StackKey, Stock> unique = new LinkedHashMap<>();
                for (Offer offer : snapshot.offers()) {
                    StackKey key = StackKey.of(offer.target(), true);
                    if (!context.itemTypes().isEmpty() && !context.itemTypes().contains(key.item())) continue;
                    if (offer.unitCost().signum() > 0
                            && snapshot.balances().get(offer.pool()).compareTo(offer.unitCost()) < 0) continue;
                    var stock = new Stock(id, key, new Pool(id, offer.pool()), offer.unitCost(), offer.limit());
                    if (unique.putIfAbsent(key, stock) != null) {
                        throw new IllegalArgumentException("duplicate variant in material source " + id);
                    }
                }
                unique.forEach((key, stock) -> {
                    if (stock.cost().signum() > 0) {
                        balances.put(stock.pool(), snapshot.balances().get(stock.pool().id()));
                    }
                    offers.computeIfAbsent(key, ignored -> new ArrayList<>()).add(stock);
                });
            } catch (RuntimeException | LinkageError failure) {
                RsiCore.LOGGER.warn("[RSI-Materials] Source {} snapshot failed", entry.getKey(), failure);
            }
        }
        return new StockSnapshot(balances, offers);
    }

    public static StockSnapshot capture(ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
                                        MaterialSourceSelection selection, Set<Item> types, Phase phase,
                                        @Nullable Plan plan, @Nullable UUID taskId) {
        if (!hasEnabled(selection)) return StockSnapshot.EMPTY;
        return capture(context(player, endpoint, selection, types, phase, plan, taskId));
    }

    static Optional<Reservation> reserve(ResourceLocation id, Context context, Allocation requested,
                                         List<Allocation> earlier) {
        Object[] raw = ApiServiceRegistry.sortedSnapshot(RSICraftingMaterialSources.class, Object[].class).get(id);
        Registration registration = raw == null ? null
                : new Registration((RSIPlanExtensions.Source) raw[0], (Source) raw[1]);
        if (registration == null || !context.enabledSources().contains(registration.toggle())) return Optional.empty();
        try {
            return Objects.requireNonNull(registration.source().reserve(context, requested, List.copyOf(earlier)));
        } catch (RuntimeException | LinkageError failure) {
            RsiCore.LOGGER.warn("[RSI-Materials] Source {} reservation failed", id, failure);
            return Optional.empty();
        }
    }

    /** 仅包含 ID、物品身份和数值额度，可传给后台规划线程。 */
    public static final class StockSnapshot {
        public static final StockSnapshot EMPTY = new StockSnapshot(Map.of(), Map.of());

        private final Map<Pool, BigInteger> balances;
        private final Map<StackKey, List<Stock>> offers;
        private final Map<Item, List<StackKey>> variantsByItem;

        public StockSnapshot(Map<Pool, BigInteger> balances, Map<StackKey, List<Stock>> offers) {
            this.balances = Map.copyOf(balances);
            Map<StackKey, List<Stock>> copy = new LinkedHashMap<>();
            offers.forEach((key, values) -> copy.put(key, List.copyOf(values)));
            this.offers = Collections.unmodifiableMap(copy);
            Map<Item, List<StackKey>> indexed = new HashMap<>();
            copy.keySet().forEach(key -> indexed.computeIfAbsent(key.item(), ignored -> new ArrayList<>()).add(key));
            indexed.replaceAll((item, keys) -> List.copyOf(keys));
            this.variantsByItem = Map.copyOf(indexed);
        }

        @Override
        public boolean equals(Object other) {
            return this == other || other instanceof StockSnapshot stock
                    && balances.equals(stock.balances) && offers.equals(stock.offers);
        }

        @Override
        public int hashCode() {
            return Objects.hash(balances, offers);
        }

        public boolean isEmpty() { return offers.isEmpty(); }
        public Set<StackKey> variants() { return offers.keySet(); }
        public List<StackKey> variants(Item item) { return variantsByItem.getOrDefault(item, List.of()); }
        public Budget budget() { return new Budget(this); }

        /** 单独为此变体使用全部初始余额的上界。不同变体共享的额度不能据此实际分配。 */
        public long supplyUpperBound(StackKey key) {
            long total = 0L;
            for (Stock offer : offers.getOrDefault(key, List.of())) {
                long count = affordable(offer, offer.limit(), balances);
                if (count >= Long.MAX_VALUE - total) return Long.MAX_VALUE;
                total += count;
            }
            return total;
        }

        private Stock offerFor(ResourceLocation source, StackKey key) {
            for (Stock offer : offers.getOrDefault(key, List.of())) {
                if (offer.source().equals(source)) return offer;
            }
            throw new IllegalArgumentException("Missing material quote: " + source + " / " + key);
        }

        public QuotedVariant quotedVariant(ResourceLocation source, StackKey key) {
            var offer = offerFor(source, key);
            return new QuotedVariant(source, key, offer.pool().id(), offer.cost());
        }

        /** 只保留已分配的报价和对应额度池，避免确认期间持有全部可兑换物品。 */
        public StockSnapshot forQuotedVariants(Set<QuotedVariant> used) {
            if (used.isEmpty()) return EMPTY;
            var selected = new LinkedHashMap<StackKey, List<Stock>>();
            var pools = new HashMap<Pool, BigInteger>();
            for (var variant : used) {
                var offer = offerFor(variant.source(), variant.key());
                selected.computeIfAbsent(variant.key(), ignored -> new ArrayList<>()).add(offer);
                var balance = balances.get(offer.pool());
                if (balance != null) pools.put(offer.pool(), balance);
            }
            return new StockSnapshot(pools, selected);
        }

        public StockSnapshot withoutVariant(StackKey key) {
            if (!offers.containsKey(key)) return this;
            var filtered = new LinkedHashMap<>(offers);
            filtered.remove(key);
            return filtered.isEmpty() ? EMPTY : new StockSnapshot(balances, filtered);
        }

        /** 只比较计划用到的报价。未使用的来源变化不影响确认。 */
        public boolean hasSameTerms(StockSnapshot current, Share share) {
            var previous = offers.getOrDefault(share.key(), List.of());
            var candidates = current.offers.getOrDefault(share.key(), List.of());
            for (Stock old : previous) {
                if (!old.source().equals(share.source())) continue;
                return candidates.stream().anyMatch(offer -> offer.source().equals(share.source())
                        && offer.pool().equals(old.pool()) && offer.cost().equals(old.cost())
                        && offer.limit() >= old.limit());
            }
            return false;
        }

        /** 只保留比上一次可用性更高的报价，供预览缓存检查。 */
        public StockSnapshot improvedOffersComparedTo(StockSnapshot previous) {
            if (isEmpty() || equals(previous)) return EMPTY;
            Map<StackKey, List<Stock>> improved = new LinkedHashMap<>();
            offers.forEach((key, current) -> {
                List<Stock> earlier = previous.offers.getOrDefault(key, List.of());
                for (Stock offer : current) {
                    if (earlier.stream().anyMatch(old -> old.source().equals(offer.source())
                            && old.pool().equals(offer.pool()) && old.limit() >= offer.limit()
                            && old.cost().compareTo(offer.cost()) <= 0
                            && (old.cost().signum() == 0 || offer.cost().signum() > 0 && previous.balances.get(old.pool())
                                    .compareTo(balances.get(offer.pool())) >= 0))) continue;
                    improved.computeIfAbsent(key, ignored -> new ArrayList<>()).add(offer);
                }
            });
            return improved.isEmpty() ? EMPTY : new StockSnapshot(balances, improved);
        }

        /** 用同一份额度核验全部外部材料需求。 */
        public boolean covers(Map<StackKey, Long> required, Map<StackKey, Long> physical) {
            Budget budget = budget();
            for (var entry : required.entrySet()) {
                long shortfall = entry.getValue() - physical.getOrDefault(entry.getKey(), 0L);
                if (shortfall > 0 && budget.take(entry.getKey(), shortfall).stream().mapToLong(Share::count).sum() != shortfall) {
                    return false;
                }
            }
            return true;
        }

        /** 实物缺口仍与原份额一致，且来源仍能供料时，可以保留预览中已报价的份额。 */
        public boolean matchesAllocation(Map<StackKey, Long> required, Map<StackKey, Long> physical,
                                         List<Share> planned) {
            Budget budget = budget();
            Map<StackKey, Long> allocated = new HashMap<>();
            for (Share share : planned) {
                if (!budget.retain(share)) return false;
                allocated.merge(share.key(), share.count(),
                        (left, right) -> right <= 0 ? left : (left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right));
            }
            for (var entry : required.entrySet()) {
                long shortfall = Math.max(0, entry.getValue() - physical.getOrDefault(entry.getKey(), 0L));
                if (shortfall != allocated.getOrDefault(entry.getKey(), 0L)) return false;
            }
            return required.keySet().containsAll(allocated.keySet());
        }
    }

    private static long affordable(Stock stock, long limit, Map<Pool, BigInteger> balances) {
        if (limit <= 0L) return 0L;
        if (stock.cost().signum() == 0) return limit;
        BigInteger balance = balances.get(stock.pool());
        if (balance == null || balance.signum() <= 0) return 0L;
        return Math.min(limit, balance.divide(stock.cost()).min(LONG_MAX).longValue());
    }

    public static final class Budget {
        private record Debit(Stock stock, long count) {}
        private final StockSnapshot snapshot;
        private final Map<Pool, BigInteger> balances;
        private final Map<Stock, Long> used = new HashMap<>();
        private final List<Debit> debits = new ArrayList<>();

        private Budget(StockSnapshot snapshot) {
            this.snapshot = snapshot;
            this.balances = new HashMap<>(snapshot.balances);
        }

        public int mark() { return debits.size(); }

        public void rollback(int mark) {
            while (debits.size() > mark) {
                Debit debit = debits.remove(debits.size() - 1);
                used.merge(debit.stock(), -debit.count(), Long::sum);
                adjustBalance(debit.stock(), debit.count());
            }
        }

        public List<Share> take(StackKey key, long needed) {
            List<Share> shares = new ArrayList<>();
            for (Stock stock : snapshot.offers.getOrDefault(key, List.of())) {
                long take = Math.min(needed, available(stock));
                if (take <= 0) continue;
                debit(stock, take);
                shares.add(new Share(stock.source(), key, take));
                needed -= take;
                if (needed == 0) break;
            }
            return shares;
        }

        /** 区分额度不足与变体供料上限。只用于只读草稿，不增加可用量。 */
        public boolean lacksBalance(StackKey key, long count) {
            for (var stock : snapshot.offers.getOrDefault(key, List.of())) {
                if (stock.limit() - used.getOrDefault(stock, 0L) >= count && available(stock) < count) return true;
            }
            return false;
        }

        public boolean retain(Share share) {
            for (Stock stock : snapshot.offers.getOrDefault(share.key(), List.of())) {
                if (!stock.source().equals(share.source()) || available(stock) < share.count()) continue;
                debit(stock, share.count());
                return true;
            }
            return false;
        }

        private void debit(Stock stock, long count) {
            used.merge(stock, count, Long::sum);
            adjustBalance(stock, -count);
            debits.add(new Debit(stock, count));
        }

        private long available(Stock stock) {
            long limit = stock.limit() - used.getOrDefault(stock, 0L);
            return affordable(stock, limit, balances);
        }

        private void adjustBalance(Stock stock, long count) {
            if (stock.cost().signum() == 0) return;
            balances.merge(stock.pool(), stock.cost().multiply(BigInteger.valueOf(count)), BigInteger::add);
        }
    }
}
