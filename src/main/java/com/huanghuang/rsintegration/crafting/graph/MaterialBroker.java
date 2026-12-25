package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.graph.BrokerAssetLots.InitialRange;
import com.huanghuang.rsintegration.crafting.graph.BrokerAssetLots.Lot;
import com.huanghuang.rsintegration.crafting.graph.BrokerAssetLots.Publication;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Server-thread material arbiter for graph node assets.
 * Reservations are atomic across every request in a node.
 *
 * <p><b>THREAD SAFETY:</b> This class is <b>NOT</b> thread-safe.
 * All methods must be called from the server tick thread only.
 * The internal HashMaps are not synchronized; calling from worker threads
 * or async callbacks will cause data races leading to item duplication or loss.
 *
 * <p>Do not convert to ConcurrentHashMap without also synchronizing
 * multi-step operations (reserve + commit is not atomic).
 */
public final class MaterialBroker {

    public enum ReservationState {
        RESERVED,
        COMMITTED,
        SETTLED,
        RELEASED,
        REFUNDED
    }

    public record Request(MaterialSource source, MaterialKey material, long quantity) {
        public Request {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(material, "material");
            if (quantity <= 0) throw new IllegalArgumentException("request quantity must be positive");
        }
    }

    public record ReservationToken(long value) {
        public ReservationToken {
            if (value < 0) throw new IllegalArgumentException("reservation token must be non-negative");
        }
    }

    public record Fragment(MaterialSource source, MaterialKey material, ItemStack stack) {
        public Fragment {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(material, "material");
            Objects.requireNonNull(stack, "stack");
            if (stack.isEmpty()) throw new IllegalArgumentException("fragment must be non-empty");
            stack = stack.copy();
        }
    }

    public record Checkout(List<Fragment> fragments) {
        public Checkout {
            fragments = List.copyOf(fragments);
        }

        public List<ItemStack> initialStacks() {
            List<ItemStack> stacks = new ArrayList<>();
            for (Fragment fragment : fragments) {
                if (fragment.source() instanceof MaterialSource.InitialPool) {
                    stacks.add(fragment.stack().copy());
                }
            }
            return List.copyOf(stacks);
        }

        public List<ItemStack> producerStacks() {
            List<ItemStack> stacks = new ArrayList<>();
            for (Fragment fragment : fragments) {
                if (fragment.source() instanceof MaterialSource.ProducerOutput) {
                    stacks.add(fragment.stack().copy());
                }
            }
            return List.copyOf(stacks);
        }
    }

    private final BrokerAssetLots lots = new BrokerAssetLots();
    private final Map<MaterialKey, Predicate<ItemStack>> outputMatchers = new HashMap<>();
    // 令牌从零连续发放且不复用。终态（RELEASED/SETTLED/REFUNDED）仅保留位图标记并立即释放 Reservation/Claim/Lot 引用。
    private final Map<ReservationToken, Reservation> reservations = new HashMap<>();
    private final BitSet settledTokens = new BitSet();
    private final BitSet refundedTokens = new BitSet();
    private final Set<MaterialSource> increasedSources = new HashSet<>();
    private final Thread ownerThread = Thread.currentThread();
    private long nextLotId;
    private long nextToken;
    private long availabilityRevision;

    /** 仅在可用材料增加时变化，用于跳过不可能唤醒阻塞节点的复查。 */
    public long availabilityRevision() {
        requireOwnerThread();
        return availabilityRevision;
    }

    /** 只读统计，不把规划时登记的 InitialPool 当成已经从网络提取的实物。 */
    public void visitMonitorMaterials(MonitorMaterialConsumer consumer) {
        requireOwnerThread();
        for (Publication publication : lots.order()) {
            if (publication.source() instanceof MaterialSource.InitialPool) {
                consumer.accept(publication.material(), 0L, publication.toExtract());
            } else if (publication instanceof Lot lot) {
                consumer.accept(MaterialKey.of(lot.stack), lot.toExtract(), 0L);
            }
        }
    }

    @FunctionalInterface
    public interface MonitorMaterialConsumer {
        void accept(MaterialKey material, long available, long toExtract);
    }

    /** 只消费可用量增加的来源通知，不修改材料数量、预留或缺料信息。 */
    public void drainIncreasedSources(Consumer<MaterialSource> consumer) {
        requireOwnerThread();
        Objects.requireNonNull(consumer, "consumer");
        for (MaterialSource source : increasedSources) consumer.accept(source);
        increasedSources.clear();
    }

    private void markAvailabilityIncreased(MaterialSource source) {
        availabilityRevision++;
        increasedSources.add(source);
    }

    public long publish(MaterialSource source, MaterialKey material, long quantity) {
        requireOwnerThread();
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(material, "material");
        if (quantity <= 0) throw new IllegalArgumentException("published quantity must be positive");
        boolean initial = source instanceof MaterialSource.InitialPool pool && pool.key().equals(material);
        if (source instanceof MaterialSource.InitialPool && !initial) {
            throw new IllegalArgumentException("initial pool does not match material key");
        }
        if (quantity > Integer.MAX_VALUE && source instanceof MaterialSource.InitialPool pool
                && pool.extensionId() == null && material.tag() == null && material.item().getClass() == Item.class) {
            ItemStack stack = material.toStack(Integer.MAX_VALUE);
            if (stack.isEmpty()) throw new IllegalArgumentException("published stack must be non-empty");
            if (!stack.hasTag() && !stack.isDamageableItem()) {
                return register(new InitialRange(pool, material, quantity));
            }
        }
        long firstLot = -1L;
        long remaining = quantity;
        while (remaining > 0L) {
            int chunk = (int) Math.min(Integer.MAX_VALUE, remaining);
            ItemStack template = material.toStack(chunk);
            if (template.isEmpty()) throw new IllegalArgumentException("published stack must be non-empty");
            // 初始库存只登记计划数量，重建的模板可能被物品补写默认 NBT。
            long lotId = initial ? addLot(source, material, template)
                    : publishActual(source, material, template);
            if (firstLot < 0L) firstLot = lotId;
            remaining -= chunk;
        }
        return firstLot;
    }

    /** Publish the exact runtime fragment owned by this source. */
    public long publishActual(MaterialSource source, MaterialKey material, ItemStack stack) {
        requireOwnerThread();
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty() || stack.getCount() <= 0) {
            throw new IllegalArgumentException("published stack must be non-empty");
        }
        boolean matches = source instanceof MaterialSource.ProducerOutput
                ? outputMatchers.computeIfAbsent(material, MaterialMatcher::outputMatcher).test(stack)
                : MaterialMatcher.matchesExact(material, stack);
        if (!matches) {
            throw new IllegalArgumentException("published stack does not match material key");
        }
        return addLot(source, material, stack);
    }

    /**
     * 催化剂返还口沿用规划时的逻辑身份，实物必须保留配方实际扣费后的 NBT。
     * 仅供已经按输入槽核实真实返还物的执行器使用；普通产物仍走严格发布入口。
     */
    public long publishCatalystReturn(MaterialSource.ProducerOutput source,
                                      MaterialKey material, ItemStack stack) {
        requireOwnerThread();
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty() || stack.getItem() != material.item()) {
            throw new IllegalArgumentException("catalyst return must retain its item type");
        }
        return addLot(source, material, stack);
    }

    private long addLot(MaterialSource source, MaterialKey material, ItemStack stack) {
        return register(new Lot(source, material, stack));
    }

    private long register(Publication publication) {
        long firstLot = nextLotId;
        nextLotId += publication.count();
        lots.add(publication);
        availabilityRevision += publication.count();
        increasedSources.add(publication.source());
        return firstLot;
    }

    public boolean canReserve(List<Request> requests) {
        requireOwnerThread();
        Objects.requireNonNull(requests, "requests");
        return canAllocate(requests);
    }

    /**
     * 返回当前资产池尚不能满足的请求。调用方必须只补发这些差额，
     * 不能把完整请求再次发布成资产。
     */
    public List<Request> shortages(List<Request> requests) {
        requireOwnerThread();
        Objects.requireNonNull(requests, "requests");
        List<Request> shortages = new ArrayList<>();
        for (int i = 0, n = requests.size(); i < n; i++) {
            Request request = requests.get(i);
            long avail = lots.availableTotal(request.source(), request.material());
            long remaining = Math.max(0L, request.quantity() - avail);
            if (remaining > 0L) {
                shortages.add(new Request(request.source(), request.material(), remaining));
            }
        }
        return List.copyOf(shortages);
    }

    /** 只读监控采样：同一批可用材料不能在多个输入请求里重复抵扣，也不创建预留。 */
    public List<Request> monitorShortages(List<Request> requests, int maximum) {
        requireOwnerThread();
        if (maximum <= 0) return List.of();
        Map<Publication, Long> used = new HashMap<>();
        List<Request> missing = new ArrayList<>();
        for (Request request : requests) {
            long remaining = unmetQuantity(request, used);
            if (remaining > 0) {
                missing.add(new Request(request.source(), request.material(), remaining));
                if (missing.size() >= maximum) break;
            }
        }
        return List.copyOf(missing);
    }

    private boolean canAllocate(List<Request> requests) {
        int n = requests.size();
        if (n == 0) return true;
        if (n == 1) {
            Request req = requests.get(0);
            return lots.availableTotal(req.source(), req.material()) >= req.quantity();
        }
        // 多请求先用桶可用总量零分配快速检测；仅存在重复 (source, material) 桶时合并计数。
        Map<BrokerAssetLots.Bucket, Long> usedByBucket = null;
        for (int i = 0; i < n; i++) {
            Request req = requests.get(i);
            BrokerAssetLots.Bucket bucket = lots.bucket(req.source(), req.material());
            if (bucket == null || bucket.availableTotal < req.quantity()) return false;
            if (usedByBucket != null) {
                long prev = usedByBucket.getOrDefault(bucket, 0L);
                if (bucket.availableTotal - prev < req.quantity()) return false;
                usedByBucket.put(bucket, prev + req.quantity());
            } else if (i > 0) {
                // 检查是否与先前某个请求共享同一个桶；大多数节点每口来源独立，零哈希分配。
                boolean dup = false;
                for (int j = 0; j < i; j++) {
                    Request earlier = requests.get(j);
                    if (lots.bucket(earlier.source(), earlier.material()) == bucket) {
                        dup = true;
                        break;
                    }
                }
                if (dup) {
                    usedByBucket = new HashMap<>(n * 2);
                    for (int j = 0; j <= i; j++) {
                        Request r = requests.get(j);
                        BrokerAssetLots.Bucket b = lots.bucket(r.source(), r.material());
                        long prev = usedByBucket.getOrDefault(b, 0L);
                        if (b.availableTotal - prev < r.quantity()) return false;
                        usedByBucket.put(b, prev + r.quantity());
                    }
                }
            }
        }
        return true;
    }

    private long unmetQuantity(Request request, Map<Publication, Long> used) {
        long remaining = request.quantity();
        for (Publication publication : lots.matching(request.source(), request.material())) {
            long available = publication.available();
            if (used != null) available -= used.getOrDefault(publication, 0L);
            long taken = Math.min(remaining, available);
            if (used != null && taken > 0L) used.merge(publication, taken, Long::sum);
            remaining -= taken;
            if (remaining == 0L) break;
        }
        return remaining;
    }

    public ReservationToken reserve(NodeId owner, List<Request> requests) {
        requireOwnerThread();
        Objects.requireNonNull(owner, "owner");
        List<Request> immutableRequests = List.copyOf(requests);
        // 先确认区间份额齐备，失败的准入不会展开未触及的初始批次。
        if (lots.hasRanges() && !canAllocate(immutableRequests)) return null;
        List<Claim> claims = plan(immutableRequests);
        if (claims == null) return null;
        ReservationToken token = new ReservationToken(nextToken);
        for (Claim claim : claims) {
            Lot lot = claim.lot;
            long qty = claim.quantity;
            lot.changeAvailable(-qty);
            lot.reserved += qty;
            if (lot.available == 0L && lot.bucket != null) lot.bucket.advanceExhausted();
        }
        reservations.put(token, new Reservation(owner, claims, ReservationState.RESERVED));
        nextToken++;
        return token;
    }

    public void commit(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.RESERVED);
        for (Claim claim : reservation.claims) {
            Lot lot = claim.lot;
            lot.reserved -= claim.quantity;
            lot.committed += claim.quantity;
        }
        reservation.state = ReservationState.COMMITTED;
    }

    public void release(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.RESERVED);
        for (Claim claim : reservation.claims) {
            Lot lot = claim.lot;
            lot.reserved -= claim.quantity;
            lot.changeAvailable(claim.quantity);
            if (claim.quantity > 0L) markAvailabilityIncreased(lot.source);
        }
        reservations.remove(token);
    }

    public void settle(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.COMMITTED);
        for (Claim claim : reservation.claims) {
            Lot lot = claim.lot;
            lot.committed -= claim.quantity;
            lot.settled += claim.quantity;
        }
        reservations.remove(token);
        recordTerminalToken(settledTokens, token);
    }

    /** 将已提交的指定实物移交给其他所有者；后续结算或退款不能再次处理它们。 */
    public Checkout transferCommitted(ReservationToken token, Predicate<ItemStack> selector) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.COMMITTED);
        List<Claim> selected = reservation.claims.stream()
                .filter(claim -> claim.quantity > 0 && selector.test(claim.lot.stack.copy()))
                .toList();
        List<Fragment> transferred = new ArrayList<>();
        for (Claim claim : selected) {
            Lot lot = claim.lot;
            transferred.add(new Fragment(lot.source, lot.material,
                    lot.stack.copyWithCount(Math.toIntExact(claim.quantity))));
        }
        for (Claim claim : selected) {
            Lot lot = claim.lot;
            lot.committed -= claim.quantity;
            lot.settled += claim.quantity;
            reservation.claims.remove(claim);
        }
        return new Checkout(transferred);
    }

    public void refund(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.COMMITTED);
        for (Claim claim : reservation.claims) {
            Lot lot = claim.lot;
            lot.committed -= claim.quantity;
            lot.changeAvailable(claim.quantity);
            if (claim.quantity > 0L) markAvailabilityIncreased(lot.source);
        }
        reservations.remove(token);
        recordTerminalToken(refundedTokens, token);
    }

    private static void recordTerminalToken(BitSet set, ReservationToken token) {
        long id = token.value();
        if (id >= 0L && id <= Integer.MAX_VALUE) set.set((int) id);
    }

    @Nullable
    private ReservationState terminalState(ReservationToken token) {
        if (!issued(token)) return null;
        long id = token.value();
        if (id >= 0L && id <= Integer.MAX_VALUE) {
            int bit = (int) id;
            if (settledTokens.get(bit)) return ReservationState.SETTLED;
            if (refundedTokens.get(bit)) return ReservationState.REFUNDED;
        }
        return ReservationState.RELEASED;
    }

    /**
     * 机器实时状态可能让规划时需要的材料在启动前不再需要，例如机器里
     * 已装入正确催化剂。释放这些尚未提交的预留，避免整套节点被误判失败。
     */
    public void releaseUnusedReservedFragments(ReservationToken token,
                                               List<ItemStack> initialFragments,
                                               List<ItemStack> producerFragments) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.RESERVED);
        releaseUnusedReservedFragments(reservation, initialFragments, true);
        releaseUnusedReservedFragments(reservation, producerFragments, false);
        reservation.claims.removeIf(claim -> claim.quantity <= 0L);
    }

    private void releaseUnusedReservedFragments(Reservation reservation,
                                                List<ItemStack> fragments,
                                                boolean initialPool) {
        List<ItemStack> remaining = new ArrayList<>();
        if (fragments != null) {
            for (ItemStack stack : fragments) {
                if (stack != null && !stack.isEmpty()) remaining.add(stack.copy());
            }
        }
        for (Claim claim : reservation.claims) {
            Lot lot = claim.lot;
            if (initialPool != (lot.source instanceof MaterialSource.InitialPool)
                    || claim.quantity <= 0L) continue;
            long refundable = claim.quantity;
            for (ItemStack stack : remaining) {
                if (refundable <= 0L) break;
                if (stack.isEmpty() || !MaterialMatcher.sameRuntimeFragment(lot.stack, stack)) {
                    continue;
                }
                int giveBack = (int) Math.min(refundable, stack.getCount());
                stack.shrink(giveBack);
                lot.reserved -= giveBack;
                lot.changeAvailable(giveBack);
                markAvailabilityIncreased(lot.source);
                claim.quantity -= giveBack;
                refundable -= giveBack;
            }
        }
        remaining.removeIf(ItemStack::isEmpty);
        if (!remaining.isEmpty()) {
            throw new IllegalArgumentException(
                    "unused fragments exceed reserved broker claims");
        }
    }

    /**
     * Return exact producer fragments for operations that never reached a machine.
     * Remaining committed claims stay owned by in-flight/consumed operations.
     */
    public void refundCommittedProducerFragments(ReservationToken token, List<ItemStack> fragments) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.COMMITTED);
        List<ItemStack> remaining = new ArrayList<>();
        for (ItemStack stack : fragments) {
            if (stack != null && !stack.isEmpty()) remaining.add(stack.copy());
        }
        for (Claim claim : reservation.claims) {
            Lot lot = claim.lot;
            if (!(lot.source instanceof MaterialSource.ProducerOutput) || lot.committed <= 0) continue;
            long refundable = Math.min(claim.quantity, lot.committed);
            for (ItemStack stack : remaining) {
                if (refundable <= 0) break;
                if (stack.isEmpty() || !MaterialMatcher.sameRuntimeFragment(lot.stack, stack)) continue;
                int giveBack = (int) Math.min(refundable, stack.getCount());
                stack.shrink(giveBack);
                lot.committed -= giveBack;
                lot.changeAvailable(giveBack);
                markAvailabilityIncreased(lot.source);
                claim.quantity -= giveBack;
                refundable -= giveBack;
            }
        }
        remaining.removeIf(ItemStack::isEmpty);
        if (!remaining.isEmpty()) {
            throw new IllegalArgumentException("recovered fragments exceed committed producer claims");
        }
    }

    /** Return only recovered producer fragments; unrelated recovered inputs are ignored. */
    public void refundRecoveredProducerFragments(ReservationToken token, List<ItemStack> fragments) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.COMMITTED);
        List<ItemStack> remaining = new ArrayList<>();
        for (ItemStack stack : fragments) {
            if (stack != null && !stack.isEmpty()) remaining.add(stack.copy());
        }
        for (Claim claim : reservation.claims) {
            Lot lot = claim.lot;
            if (!(lot.source instanceof MaterialSource.ProducerOutput) || lot.committed <= 0) continue;
            long refundable = Math.min(claim.quantity, lot.committed);
            for (ItemStack stack : remaining) {
                if (refundable <= 0) break;
                if (stack.isEmpty() || !MaterialMatcher.sameRuntimeFragment(lot.stack, stack)) continue;
                int giveBack = (int) Math.min(refundable, stack.getCount());
                stack.shrink(giveBack);
                lot.committed -= giveBack;
                lot.changeAvailable(giveBack);
                markAvailabilityIncreased(lot.source);
                claim.quantity -= giveBack;
                refundable -= giveBack;
            }
        }
    }

    /** 返回独占的可变明细，全部可用后才由 reserve 统一扣账。 */
    private List<Claim> plan(List<Request> requests) {
        // 缺料复查通常没有任何可分配批次，等首次分配时再创建计划表。
        Map<Lot, Long> planned = null;
        for (int i = 0, n = requests.size(); i < n; i++) {
            Request request = requests.get(i);
            long remaining = request.quantity();
            BrokerAssetLots.Bucket bucket = lots.bucket(request.source(), request.material());
            if (bucket == null || bucket.availableTotal < remaining) return null;
            List<Publication> pubs = bucket.publications;
            for (int p = bucket.firstAvailableIndex, pn = pubs.size(); p < pn && remaining > 0; p++) {
                Publication publication = pubs.get(p);
                if (publication.available() <= 0L) continue;
                for (long chunk = 0; chunk < publication.count() && remaining > 0; chunk++) {
                    Lot lot = publication.materialize(chunk);
                    long available = lot.available;
                    if (planned != null) available -= planned.getOrDefault(lot, 0L);
                    if (available <= 0) continue;
                    long take = Math.min(available, remaining);
                    if (planned == null && requests.size() == 1 && take == remaining) {
                        List<Claim> claims = new ArrayList<>(1);
                        claims.add(new Claim(lot, take));
                        return claims;
                    }
                    if (planned == null) planned = new LinkedHashMap<>();
                    planned.merge(lot, take, Long::sum);
                    remaining -= take;
                }
            }
            if (remaining > 0) return null;
        }
        if (planned == null) return new ArrayList<>(0);
        List<Claim> claims = new ArrayList<>(planned.size());
        for (var entry : planned.entrySet()) claims.add(new Claim(entry.getKey(), entry.getValue()));
        return claims;
    }

    public Checkout checkout(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = requireRecord(token);
        if (reservation.state != ReservationState.RESERVED
                && reservation.state != ReservationState.COMMITTED) {
            throw new IllegalStateException("reservation " + token.value() + " is " + reservation.state);
        }
        List<Fragment> fragments = new ArrayList<>();
        for (Claim claim : reservation.claims) {
            Lot lot = claim.lot;
            fragments.add(new Fragment(lot.source, lot.material,
                    lot.stack.copyWithCount(Math.toIntExact(claim.quantity))));
        }
        return new Checkout(fragments);
    }

    public ReservationState state(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = reservations.get(token);
        if (reservation != null) return reservation.state;
        return terminalState(token);
    }

    public long available(MaterialSource source, MaterialKey material) {
        requireOwnerThread();
        return lots.availableTotal(source, material);
    }

    /** 已发布但尚未物理结算的资产，包括可用、预留和已提交。 */
    public long outstanding(MaterialSource source, MaterialKey material) {
        requireOwnerThread();
        long total = 0L;
        for (Publication publication : lots.matching(source, material)) {
            total = saturatingAdd(total, publication.outstanding());
        }
        return total;
    }

    public Map<MaterialKey, Long> outstandingInitialMaterials() {
        requireOwnerThread();
        Map<MaterialKey, Long> amounts = new HashMap<>();
        for (Publication publication : lots.order()) {
            if (!(publication.source() instanceof MaterialSource.InitialPool)) continue;
            amounts.merge(publication.material(), publication.outstanding(), MaterialBroker::saturatingAdd);
        }
        return amounts;
    }

    public long heldBy(NodeId owner) {
        requireOwnerThread();
        long total = 0L;
        for (Reservation reservation : reservations.values()) {
            if (!reservation.owner.equals(owner)) continue;
            if (reservation.state == ReservationState.RESERVED
                    || reservation.state == ReservationState.COMMITTED) {
                for (Claim claim : reservation.claims) {
                    total = saturatingAdd(total, claim.quantity);
                }
            }
        }
        return total;
    }

    /**
     * Remove currently unclaimed units from a source. Reserved, committed, and
     * settled units are never returned, so downstream-owned producer output
     * cannot also be delivered as surplus.
     */
    public long takeAvailable(MaterialSource source, MaterialKey material, long quantity) {
        return count(drainAvailable(source, material, quantity));
    }

    /**
     * Return exact available fragments for delivery. Reserved, committed and
     * settled units are excluded by construction.
     */
    public List<ItemStack> drainAvailable(MaterialSource source, MaterialKey material, long quantity) {
        requireOwnerThread();
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(material, "material");
        if (quantity <= 0) throw new IllegalArgumentException("take quantity must be positive");
        long remaining = quantity;
        List<ItemStack> drained = new ArrayList<>();
        BrokerAssetLots.Bucket bucket = lots.bucket(source, material);
        if (bucket != null && bucket.availableTotal > 0L) {
            List<Publication> pubs = bucket.publications;
            for (int p = bucket.firstAvailableIndex, pn = pubs.size(); p < pn && remaining > 0; p++) {
                Publication publication = pubs.get(p);
                if (publication.available() <= 0L) continue;
                for (long chunk = 0; chunk < publication.count() && remaining > 0; chunk++) {
                    Lot lot = publication.materialize(chunk);
                    int take = (int) Math.min(lot.available, remaining);
                    if (take <= 0) continue;
                    drained.add(lot.stack.copyWithCount(take));
                    lot.changeAvailable(-take);
                    lot.delivered += take;
                    remaining -= take;
                }
            }
            bucket.advanceExhausted();
        }
        return List.copyOf(drained);
    }

    /** Exact producer fragments owned by a reservation. */
    public List<ItemStack> producerFragments(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = requireRecord(token);
        if (reservation.state != ReservationState.RESERVED
                && reservation.state != ReservationState.COMMITTED) {
            throw new IllegalStateException("reservation " + token.value() + " is " + reservation.state);
        }
        List<ItemStack> fragments = new ArrayList<>();
        for (Claim claim : reservation.claims) {
            Lot lot = claim.lot;
            if (lot.source instanceof MaterialSource.ProducerOutput) {
                fragments.add(lot.stack.copyWithCount(Math.toIntExact(claim.quantity)));
            }
        }
        return List.copyOf(fragments);
    }

    /** Drain every currently available producer fragment exactly once. */
    public List<ItemStack> drainAvailableProducerAssets() {
        requireOwnerThread();
        List<ItemStack> drained = new ArrayList<>();
        for (Publication publication : lots.order()) {
            if (!(publication instanceof Lot lot)
                    || !(lot.source instanceof MaterialSource.ProducerOutput) || lot.available <= 0) continue;
            long avail = lot.available;
            drained.add(lot.stack.copyWithCount(Math.toIntExact(avail)));
            lot.delivered += avail;
            lot.changeAvailable(-avail);
            if (lot.bucket != null) lot.bucket.advanceExhausted();
        }
        return List.copyOf(drained);
    }

    public long totalAvailable() {
        requireOwnerThread();
        return lots.totalAvailable();
    }

    private static long saturatingAdd(long left, long right) {
        if (right <= 0) return left;
        return right > Long.MAX_VALUE - left ? Long.MAX_VALUE : left + right;
    }

    private void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("MaterialBroker accessed outside its owner server thread");
        }
    }

    private boolean issued(ReservationToken token) {
        return token != null && Long.compareUnsigned(token.value(), nextToken) < 0;
    }

    private Reservation requireRecord(ReservationToken token) {
        Objects.requireNonNull(token, "token");
        Reservation reservation = reservations.get(token);
        if (reservation != null) return reservation;
        ReservationState terminal = terminalState(token);
        if (terminal != null) throw new IllegalStateException("reservation " + token.value() + " is " + terminal);
        throw new IllegalArgumentException("unknown reservation token " + token.value());
    }

    private Reservation require(ReservationToken token, ReservationState expected) {
        Reservation reservation = requireRecord(token);
        if (reservation.state != expected) {
            throw new IllegalStateException("reservation " + token.value() + " is "
                    + reservation.state + ", expected " + expected);
        }
        return reservation;
    }

    private static long count(List<ItemStack> stacks) {
        long total = 0L;
        for (ItemStack stack : stacks) total = saturatingAdd(total, stack.getCount());
        return total;
    }

    private static final class Claim {
        final Lot lot;
        long quantity;

        Claim(Lot lot, long quantity) {
            this.lot = lot;
            this.quantity = quantity;
        }
    }

    private static final class Reservation {
        final NodeId owner;
        final List<Claim> claims;
        ReservationState state;

        Reservation(NodeId owner, List<Claim> claims, ReservationState state) {
            this.owner = owner;
            this.claims = claims;
            this.state = state;
        }
    }
}
