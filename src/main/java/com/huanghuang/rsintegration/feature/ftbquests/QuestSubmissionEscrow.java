package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.ExtractionLedger.ReservationToken;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.InitialMaterialPlan;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import dev.ftb.mods.ftbquests.integration.item_filtering.ItemMatchingSystem;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 在各目标结算前暂存从库存提取的任务物品。 */
public final class QuestSubmissionEscrow implements AutoCloseable {

    record Entry(long taskId, int count, List<ReservationToken> tokens, List<QuestWallet.Part> coins,
                 @Nullable Ingredient sourceIngredient) {}

    private final ExtractionLedger ledger;
    private final List<Entry> entries = new ArrayList<>();
    private final ServerPlayer player;
    private final CraftStorageEndpoint endpoint;
    private final QuestWallet wallet;
    private boolean committed;

    QuestSubmissionEscrow(ServerPlayer player, CraftStorageEndpoint endpoint) {
        this(player, endpoint, null);
    }

    QuestSubmissionEscrow(ServerPlayer player, CraftStorageEndpoint endpoint, @Nullable QuestSubmissionPlan.Direct plan) {
        this.player = player;
        this.endpoint = endpoint;
        this.wallet = QuestWallet.open(player);
        this.ledger = plan == null ? ExtractionLedger.external() : plannedLedger(plan);
        // 钱包需要先单独预留随身库存，不能在这一步设置兜底网络。
        if (plan != null && wallet == null) ledger.setStorageEndpoint(endpoint);
    }

    private static ExtractionLedger plannedLedger(QuestSubmissionPlan.Direct plan) {
        // 过滤器可能匹配展示列表以外的其他物品，不能按已分配的类型缩小搜索范围。
        for (var requirement : plan.snapshot().requirements()) {
            if (ItemMatchingSystem.INSTANCE.isItemFilter(requirement.displayStack())) return ExtractionLedger.external();
        }
        var types = new HashSet<Item>();
        for (var group : plan.allocations()) {
            for (var allocation : group) types.add(allocation.material().item());
        }
        return ExtractionLedger.forAcquisition(types);
    }

    boolean reserve(long taskId, Ingredient ingredient, int count) {
        return reserve(taskId, ingredient, count, true) == count;
    }

    /** 原生单项提交允许部分进度，不从扩展背包扣料。 */
    int reserveNative(long taskId, Ingredient ingredient, int count) {
        return reserve(taskId, ingredient, count, false);
    }

    private int reserve(long taskId, Ingredient ingredient, int count, boolean wholeQuest) {
        int mark = ledger.reservationMark();
        List<QuestWallet.Part> coins = new ArrayList<>();
        int reserved = reservePhysical(ingredient, count, wholeQuest, coins);
        if (reserved <= 0 || (wholeQuest && reserved != count)) {
            ledger.cancelReservationsSince(mark);
            if (!coins.isEmpty()) wallet.restore(coins);
            return 0;
        }
        entries.add(new Entry(taskId, reserved, List.of(ledger.tokenSince(mark)), coins, null));
        return reserved;
    }

    private int reservePhysical(Ingredient ingredient, int count, boolean wholeQuest, List<QuestWallet.Part> coins) {
        // 有钱包时先让账本计算扣除既有预留后的随身库存，再由钱包补足，最后才访问共享网络。
        int reserved = ledger.reserveUpToFromInventoryThenEndpoint(
                ingredient, count, player, wallet == null ? endpoint : null, wholeQuest);
        if (wallet != null && reserved < count) {
            for (var part : wallet.reserve(ingredient, count - reserved)) {
                coins.add(part);
                reserved += part.stack().getCount();
            }
        }
        if (wallet != null && reserved < count && endpoint != null) {
            reserved += ledger.reserveUpToFromInventoryThenEndpoint(
                    ingredient, count - reserved, player, endpoint, wholeQuest);
        }
        return reserved;
    }

    /** 先按规划分配的精确变体锁定实物，避免宽过滤器占用后续任务的唯一匹配项。 */
    boolean reservePlanned(long taskId, Ingredient ingredient, int count, List<RootAllocation> allocations) {
        int mark = ledger.reservationMark();
        List<QuestWallet.Part> coins = new ArrayList<>();
        long total = 0;
        boolean usesSources = false;
        for (var allocation : allocations) {
            if (!(allocation.source() instanceof MaterialSource.InitialPool pool)) return false;
            MaterialKey key = allocation.material();
            ItemStack template = key.toStack(1);
            if (!ingredient.test(template)) return false;
            total = Math.addExact(total, allocation.quantity());
            if (pool.extensionId() != null) {
                usesSources = true;
                continue;
            }
            var exact = new QuestTaskIngredient(stack -> stack.is(key.item())
                    && key.equals(MaterialKey.of(stack)) && ingredient.test(stack),
                    List.of(template), Set.of(key.item()));
            int amount = Math.toIntExact(allocation.quantity());
            if (reservePhysical(exact, amount, true, coins) != amount) return false;
        }
        if (total != count) return false;
        List<ReservationToken> tokens = new ArrayList<>(usesSources ? 2 : 1);
        if (ledger.reservationMark() > mark) tokens.add(ledger.tokenSince(mark));
        entries.add(new Entry(taskId, count, tokens, coins, usesSources ? ingredient : null));
        return true;
    }

    /** 同种物品可能分属多个目标，全部实物预留完成后才能核对扩展份额。 */
    boolean reserveSources(QuestSubmissionPlan.Direct plan, boolean fromPreview) {
        List<InitialMaterialPlan> groups = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.sourceIngredient() == null) continue;
            // 等其他目标的实物也锁定后，再检查预览以来新增的可替代变体或钱包货币。
            if (fromPreview && reservePhysical(entry.sourceIngredient(), 1, true, entry.coins()) > 0) return false;
            groups.add(InitialMaterialPlan.registeredPortion(plan.allocations().get(i)));
        }
        if (groups.isEmpty()) return true;
        var target = QuestSubmissionTargetIds.of(plan.snapshot().questId());
        var tokens = InitialMaterialPlan.reserveBatch(ledger, player, endpoint, UUID.randomUUID(),
                new RSICraftingMaterialSources.Plan(target, 0L), plan.sourceQuote(), groups);
        if (tokens.isEmpty()) return false;
        var reserved = tokens.get().iterator();
        for (var entry : entries) {
            if (entry.sourceIngredient() != null) entry.tokens().add(reserved.next());
        }
        return true;
    }

    boolean commit() {
        try (QuestInventorySubmissionContext.Scope ignored = QuestInventorySubmissionContext.open()) {
            if (!ledger.commitToEndpoint(endpoint, player)) return false;
            // 扣料回调可能换掉钱包。快照失效时由 close 退回已扣的普通材料。
            committed = entries.stream().allMatch(entry -> entry.coins().isEmpty()) || wallet.commit();
            return committed;
        }
    }

    Entry entry(long taskId) {
        if (!committed) throw new IllegalStateException("escrow is not committed");
        return entries.stream().filter(entry -> entry.taskId() == taskId).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown task " + taskId));
    }

    List<ItemStack> committedStacks(Entry entry) {
        List<ItemStack> stacks = new ArrayList<>();
        for (var token : entry.tokens()) stacks.addAll(ledger.committedStacks(token));
        for (var part : entry.coins()) stacks.add(part.stack().copy());
        return stacks;
    }

    void settle(Entry entry) {
        entry.tokens().forEach(ledger::settleCommitted);
        entries.remove(entry);
    }

    @Override
    public void close() {
        try {
            if (!committed) return;
            committed = false;
            var refunds = entries.stream().flatMap(entry -> entry.coins().stream()).toList();
            if (refunds.isEmpty()) return;
            wallet.restore(refunds);
            if (!wallet.commit()) {
                // 钱包被替换或被其他回调修改，不能用旧快照覆盖新物品。
                var recovery = CraftItemRecovery.get(player.server);
                for (var part : refunds) recovery.retain(player.getUUID(), part.stack());
            }
        } finally {
            if (ledger.isCommitted() && ledger.size() > 0) ledger.refundCommittedToEndpoint(endpoint, player);
            if (ledger.state() == ExtractionLedger.State.RESERVING) ledger.cancelUncommittedReservations();
            ledger.close();
        }
    }
}
