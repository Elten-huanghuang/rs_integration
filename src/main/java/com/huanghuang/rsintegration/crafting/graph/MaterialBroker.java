package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.MaterialMatcher;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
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

    private final Map<Long, AssetLot> lots = new LinkedHashMap<>();
    // 只保存原批次的引用，桶内沿用发布顺序；数量和退款仍由原账本维护。
    private final Map<MaterialSource, Map<MaterialKey, List<AssetLot>>> lotsBySource = new HashMap<>();
    private final Map<MaterialKey, Predicate<ItemStack>> outputMatchers = new HashMap<>();
    private final Map<ReservationToken, Reservation> reservations = new HashMap<>();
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
        for (AssetLot lot : lots.values()) {
            if (lot.source instanceof MaterialSource.InitialPool) {
                consumer.accept(lot.material, 0L, saturatingAdd(lot.available, lot.reserved));
            } else {
                consumer.accept(MaterialKey.of(lot.stack), saturatingAdd(lot.available, lot.reserved), 0L);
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
        long lotId = nextLotId++;
        AssetLot lot = new AssetLot(lotId, source, material, stack);
        lots.put(lotId, lot);
        lotsBySource.computeIfAbsent(source, ignored -> new HashMap<>())
                .computeIfAbsent(material, ignored -> new ArrayList<>())
                .add(lot);
        markAvailabilityIncreased(source);
        return lotId;
    }

    public boolean canReserve(List<Request> requests) {
        requireOwnerThread();
        Objects.requireNonNull(requests, "requests");
        List<Request> immutableRequests = List.copyOf(requests);
        // 单项就绪检查只判断数量，不必生成扣料明细；多项仍共用原子分配计划。
        if (immutableRequests.size() == 1) {
            Request request = immutableRequests.get(0);
            long remaining = request.quantity();
            List<AssetLot> candidates = matchingLots(request.source(), request.material());
            for (int i = 0; i < candidates.size(); i++) {
                AssetLot lot = candidates.get(i);
                remaining -= Math.min(remaining, lot.available);
                if (remaining == 0L) return true;
            }
            return false;
        }
        return plan(immutableRequests) != null;
    }

    /**
     * 返回当前资产池尚不能满足的请求。调用方必须只补发这些差额，
     * 不能把完整请求再次发布成资产。
     */
    public List<Request> shortages(List<Request> requests) {
        requireOwnerThread();
        Objects.requireNonNull(requests, "requests");
        List<Request> shortages = new ArrayList<>();
        for (Request request : requests) {
            long remaining = request.quantity();
            for (AssetLot lot : matchingLots(request.source(), request.material())) {
                if (remaining <= 0L) break;
                remaining -= Math.min(remaining, lot.available);
            }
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
        Map<Long, Long> used = new HashMap<>();
        List<Request> missing = new ArrayList<>();
        for (Request request : requests) {
            long remaining = request.quantity();
            for (AssetLot lot : matchingLots(request.source(), request.material())) {
                long available = Math.max(0L, lot.available - used.getOrDefault(lot.id, 0L));
                long taken = Math.min(remaining, available);
                if (taken > 0) used.merge(lot.id, taken, Long::sum);
                remaining -= taken;
                if (remaining == 0) break;
            }
            if (remaining > 0) {
                missing.add(new Request(request.source(), request.material(), remaining));
                if (missing.size() >= maximum) break;
            }
        }
        return List.copyOf(missing);
    }

    public ReservationToken reserve(NodeId owner, List<Request> requests) {
        requireOwnerThread();
        Objects.requireNonNull(owner, "owner");
        List<Request> immutableRequests = List.copyOf(requests);
        if (immutableRequests.isEmpty()) {
            ReservationToken token = new ReservationToken(nextToken++);
            reservations.put(token, new Reservation(owner, List.of(), ReservationState.RESERVED));
            return token;
        }

        Map<Long, Long> planned = plan(immutableRequests);
        if (planned == null) return null;

        List<Claim> claims = new ArrayList<>(planned.size());
        for (Map.Entry<Long, Long> entry : planned.entrySet()) {
            AssetLot lot = lots.get(entry.getKey());
            lot.available -= entry.getValue();
            lot.reserved += entry.getValue();
            claims.add(new Claim(lot.id, entry.getValue()));
        }
        ReservationToken token = new ReservationToken(nextToken++);
        reservations.put(token, new Reservation(owner, List.copyOf(claims), ReservationState.RESERVED));
        return token;
    }

    public void commit(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.RESERVED);
        for (Claim claim : reservation.claims) {
            AssetLot lot = lots.get(claim.lotId);
            lot.reserved -= claim.quantity;
            lot.committed += claim.quantity;
        }
        reservation.state = ReservationState.COMMITTED;
    }

    public void release(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.RESERVED);
        for (Claim claim : reservation.claims) {
            AssetLot lot = lots.get(claim.lotId);
            lot.reserved -= claim.quantity;
            lot.available += claim.quantity;
            if (claim.quantity > 0L) markAvailabilityIncreased(lot.source);
        }
        reservation.state = ReservationState.RELEASED;
    }

    public void settle(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.COMMITTED);
        for (Claim claim : reservation.claims) {
            AssetLot lot = lots.get(claim.lotId);
            lot.committed -= claim.quantity;
            lot.settled += claim.quantity;
        }
        reservation.state = ReservationState.SETTLED;
    }

    /** 将已提交的指定实物移交给其他所有者；后续结算或退款不能再次处理它们。 */
    public Checkout transferCommitted(ReservationToken token, Predicate<ItemStack> selector) {
        requireOwnerThread();
        Reservation reservation = require(token, ReservationState.COMMITTED);
        List<Claim> selected = reservation.claims.stream()
                .filter(claim -> claim.quantity > 0 && selector.test(lots.get(claim.lotId).stack.copy()))
                .toList();
        List<Fragment> transferred = new ArrayList<>();
        for (Claim claim : selected) {
            AssetLot lot = lots.get(claim.lotId);
            transferred.add(new Fragment(lot.source, lot.material,
                    lot.stack.copyWithCount(Math.toIntExact(claim.quantity))));
        }
        for (Claim claim : selected) {
            AssetLot lot = lots.get(claim.lotId);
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
            AssetLot lot = lots.get(claim.lotId);
            lot.committed -= claim.quantity;
            lot.available += claim.quantity;
            if (claim.quantity > 0L) markAvailabilityIncreased(lot.source);
        }
        reservation.state = ReservationState.REFUNDED;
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
            AssetLot lot = lots.get(claim.lotId);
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
                lot.available += giveBack;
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
            AssetLot lot = lots.get(claim.lotId);
            if (!(lot.source instanceof MaterialSource.ProducerOutput) || lot.committed <= 0) continue;
            long refundable = Math.min(claim.quantity, lot.committed);
            for (ItemStack stack : remaining) {
                if (refundable <= 0) break;
                if (stack.isEmpty() || !MaterialMatcher.sameRuntimeFragment(lot.stack, stack)) continue;
                int giveBack = (int) Math.min(refundable, stack.getCount());
                stack.shrink(giveBack);
                lot.committed -= giveBack;
                lot.available += giveBack;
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
            AssetLot lot = lots.get(claim.lotId);
            if (!(lot.source instanceof MaterialSource.ProducerOutput) || lot.committed <= 0) continue;
            long refundable = Math.min(claim.quantity, lot.committed);
            for (ItemStack stack : remaining) {
                if (refundable <= 0) break;
                if (stack.isEmpty() || !MaterialMatcher.sameRuntimeFragment(lot.stack, stack)) continue;
                int giveBack = (int) Math.min(refundable, stack.getCount());
                stack.shrink(giveBack);
                lot.committed -= giveBack;
                lot.available += giveBack;
                markAvailabilityIncreased(lot.source);
                claim.quantity -= giveBack;
                refundable -= giveBack;
            }
        }
    }

    private Map<Long, Long> plan(List<Request> requests) {
        // 缺料复查通常没有任何可分配批次，等首次分配时再创建计划表。
        Map<Long, Long> planned = null;
        for (Request request : requests) {
            long remaining = request.quantity();
            for (AssetLot lot : matchingLots(request.source(), request.material())) {
                if (remaining <= 0) break;
                long available = lot.available;
                if (planned != null) available -= planned.getOrDefault(lot.id, 0L);
                if (available <= 0) continue;
                long take = Math.min(available, remaining);
                if (planned == null) planned = new LinkedHashMap<>();
                planned.merge(lot.id, take, Long::sum);
                remaining -= take;
            }
            if (remaining > 0) return null;
        }
        return planned == null ? Map.of() : planned;
    }

    private List<AssetLot> matchingLots(MaterialSource source, MaterialKey material) {
        Map<MaterialKey, List<AssetLot>> materials = lotsBySource.get(source);
        return materials == null ? List.of() : materials.getOrDefault(material, List.of());
    }

    public Checkout checkout(ReservationToken token) {
        requireOwnerThread();
        Objects.requireNonNull(token, "token");
        Reservation reservation = reservations.get(token);
        if (reservation == null) throw new IllegalArgumentException("unknown reservation token " + token.value());
        if (reservation.state != ReservationState.RESERVED
                && reservation.state != ReservationState.COMMITTED) {
            throw new IllegalStateException("reservation " + token.value() + " is " + reservation.state);
        }
        List<Fragment> fragments = new ArrayList<>();
        for (Claim claim : reservation.claims) {
            AssetLot lot = lots.get(claim.lotId);
            fragments.add(new Fragment(lot.source, lot.material,
                    lot.stack.copyWithCount(Math.toIntExact(claim.quantity))));
        }
        return new Checkout(fragments);
    }

    public ReservationState state(ReservationToken token) {
        requireOwnerThread();
        Reservation reservation = reservations.get(token);
        return reservation == null ? null : reservation.state;
    }

    public long available(MaterialSource source, MaterialKey material) {
        requireOwnerThread();
        long total = 0L;
        for (AssetLot lot : matchingLots(source, material)) {
            total = saturatingAdd(total, lot.available);
        }
        return total;
    }

    /** 已发布但尚未物理结算的资产，包括可用、预留和已提交。 */
    public long outstanding(MaterialSource source, MaterialKey material) {
        requireOwnerThread();
        long total = 0L;
        for (AssetLot lot : matchingLots(source, material)) {
            total = saturatingAdd(total, lot.available);
            total = saturatingAdd(total, lot.reserved);
            total = saturatingAdd(total, lot.committed);
        }
        return total;
    }

    public Map<MaterialKey, Long> outstandingInitialMaterials() {
        requireOwnerThread();
        Map<MaterialKey, Long> amounts = new HashMap<>();
        for (AssetLot lot : lots.values()) {
            if (!(lot.source instanceof MaterialSource.InitialPool)) continue;
            long held = saturatingAdd(lot.available, saturatingAdd(lot.reserved, lot.committed));
            amounts.merge(lot.material, held, MaterialBroker::saturatingAdd);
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
        for (AssetLot lot : matchingLots(source, material)) {
            if (remaining <= 0) break;
            int take = (int) Math.min(lot.available, remaining);
            if (take <= 0) continue;
            drained.add(lot.stack.copyWithCount(take));
            lot.available -= take;
            lot.delivered += take;
            remaining -= take;
        }
        return List.copyOf(drained);
    }

    /** Exact producer fragments owned by a reservation. */
    public List<ItemStack> producerFragments(ReservationToken token) {
        requireOwnerThread();
        Objects.requireNonNull(token, "token");
        Reservation reservation = reservations.get(token);
        if (reservation == null) throw new IllegalArgumentException("unknown reservation token " + token.value());
        if (reservation.state != ReservationState.RESERVED
                && reservation.state != ReservationState.COMMITTED) {
            throw new IllegalStateException("reservation " + token.value() + " is " + reservation.state);
        }
        List<ItemStack> fragments = new ArrayList<>();
        for (Claim claim : reservation.claims) {
            AssetLot lot = lots.get(claim.lotId);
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
        for (AssetLot lot : lots.values()) {
            if (!(lot.source instanceof MaterialSource.ProducerOutput) || lot.available <= 0) continue;
            drained.add(lot.stack.copyWithCount(Math.toIntExact(lot.available)));
            lot.delivered += lot.available;
            lot.available = 0;
        }
        return List.copyOf(drained);
    }

    public long totalAvailable() {
        requireOwnerThread();
        long total = 0L;
        for (AssetLot lot : lots.values()) {
            total = saturatingAdd(total, lot.available);
        }
        return total;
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

    private Reservation require(ReservationToken token, ReservationState expected) {
        Objects.requireNonNull(token, "token");
        Reservation reservation = reservations.get(token);
        if (reservation == null) throw new IllegalArgumentException("unknown reservation token " + token.value());
        if (reservation.state != expected) {
            throw new IllegalStateException("reservation " + token.value() + " is "
                    + reservation.state + ", expected " + expected);
        }
        return reservation;
    }

    private static final class AssetLot {
        final long id;
        final MaterialSource source;
        final MaterialKey material;
        final ItemStack stack;
        long available;
        long reserved;
        long committed;
        long settled;
        long delivered;

        AssetLot(long id, MaterialSource source, MaterialKey material, ItemStack stack) {
            this.id = id;
            this.source = source;
            this.material = material;
            this.stack = stack.copy();
            this.available = stack.getCount();
        }
    }

    private static long count(List<ItemStack> stacks) {
        long total = 0L;
        for (ItemStack stack : stacks) total = saturatingAdd(total, stack.getCount());
        return total;
    }

    private static final class Claim {
        final long lotId;
        long quantity;

        Claim(long lotId, long quantity) {
            this.lotId = lotId;
            this.quantity = quantity;
        }
    }

    private static final class Reservation {
        final NodeId owner;
        final List<Claim> claims;
        ReservationState state;

        Reservation(NodeId owner, List<Claim> claims, ReservationState state) {
            this.owner = owner;
            this.claims = new ArrayList<>(claims);
            this.state = state;
        }
    }
}
