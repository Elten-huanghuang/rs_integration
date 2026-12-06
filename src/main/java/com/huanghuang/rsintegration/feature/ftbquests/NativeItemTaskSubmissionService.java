package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.storage.StorageRestockSupport;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.mixin.ftbquests.ItemTaskSequenceAccessor;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.TeamData;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.PacketDistributor;

import javax.annotation.Nullable;
import java.util.List;

public final class NativeItemTaskSubmissionService {
    private NativeItemTaskSubmissionService() {}

    private enum SubmissionStatus {
        NO_MUTATION,
        SETTLED,
        HANDLED
    }

    private record SubmissionResult(SubmissionStatus status, long remaining) {
        private boolean handled() {
            return status != SubmissionStatus.NO_MUTATION;
        }

        private boolean canCraftRemaining() {
            return status == SubmissionStatus.SETTLED;
        }
    }

    /** 返回 true 表示调用方必须取消 FTB 原生提交回调。 */
    public static boolean handleExplicitSubmission(ItemTask task, TeamData data, ServerPlayer player) {
        boolean locked = data == null || data.isLocked();
        boolean completed = data != null && data.isCompleted(task);
        boolean sequenceAllowed = data != null
                && ((ItemTaskSequenceAccessor) task).rsi$checkTaskSequence(data);
        long progress = data == null ? 0L : data.getProgress(task);
        long maxProgress = task.getMaxProgress();
        RSIntegrationMod.LOGGER.info(
                "[RSI-FTBQuests] Submit packet task={} locked={} screenOnly={} onlyFromCrafting={} consumes={} completed={} sequenceAllowed={} progress={}/{}",
                FtbQuestObjectId.getId(task), locked, task.isTaskScreenOnly(), task.isOnlyFromCrafting(),
                task.consumesResources(), completed, sequenceAllowed, progress, maxProgress);
        if (locked || task.isTaskScreenOnly()
                || task.isOnlyFromCrafting() || !task.consumesResources()
                || completed || !sequenceAllowed) {
            RSIntegrationMod.LOGGER.info(
                    "[RSI-FTBQuests] Native fallback task={} reason=eligibility",
                    FtbQuestObjectId.getId(task));
            return false;
        }

        long remaining = Math.max(0L, maxProgress - progress);
        if (remaining <= 0L) {
            RSIntegrationMod.LOGGER.info(
                    "[RSI-FTBQuests] Native fallback task={} reason=no-remaining-progress",
                    FtbQuestObjectId.getId(task));
            return false;
        }
        RSIntegrationMod.LOGGER.debug(
                "[RSI-FTBQuests] Explicit transaction task={} progress={}, remaining={}",
                FtbQuestObjectId.getId(task), data.getProgress(task), remaining);

        ItemStack display = task.getItemStack().copyWithCount(1);
        if (display.isEmpty()) {
            RSIntegrationMod.LOGGER.info(
                    "[RSI-FTBQuests] Native fallback task={} reason=no-display-item",
                    FtbQuestObjectId.getId(task));
            return false;
        }
        if (remaining > Integer.MAX_VALUE) {
            sendMissing(player, display, remaining);
            return true;
        }

        CraftStorageEndpoint endpoint = null;
        try {
            endpoint = StorageRestockSupport.resolve(player).orElse(null);
        } catch (RuntimeException | LinkageError exception) {
            RSIntegrationMod.LOGGER.error(
                    "[RSI-FTBQuests] Storage discovery failed for task {}; using inventory only",
                    FtbQuestObjectId.getId(task), exception);
        }
        RSIntegrationMod.LOGGER.info(
                "[RSI-FTBQuests] Prepared task={} display={} endpoint={}",
                FtbQuestObjectId.getId(task), display.getHoverName().getString(), endpoint == null ? "none"
                        : endpoint.session().reference().backendId());
        INetwork network = endpoint != null && "refinedstorage".equals(
                endpoint.session().reference().backendId().value())
                ? RSIntegrationNetwork.resolveNetworkFromPlayer(player) : null;
        CraftStorageEndpoint transactionEndpoint = endpoint;
        if (endpoint != null && "refinedstorage".equals(
                endpoint.session().reference().backendId().value())
                && (network == null || !canExtract(network, player))) {
            // 提取权限不足时移除 RS 端点，防止账本绕过仅使用玩家物品栏的限制。
            transactionEndpoint = null;
        }
        SubmissionResult direct = submitTransaction(task, data, player, transactionEndpoint,
                (int) remaining, display);
        if (NativeSubmissionRecoveryPolicy.shouldCraftRemainder(
                direct.handled(), direct.canCraftRemaining(), direct.remaining())) {
            return startRecursiveSubmission(task, data, player, transactionEndpoint,
                    display, direct.handled());
        }
        if (direct.remaining() > 0L) {
            sendMissing(player, display, direct.remaining());
        }
        return direct.handled();
    }

    /** 原生提交只消耗现有物品；不足时沿用玩家主动提交的意图，先尝试递归合成再提示缺料。 */
    private static boolean startRecursiveSubmission(
            ItemTask task, TeamData data, ServerPlayer player,
            @Nullable CraftStorageEndpoint endpoint,
            ItemStack display, boolean handledBeforePlanning) {
        QuestItemRequirement requirement = new QuestItemRequirement(
                FtbQuestObjectId.getId(task), display.copyWithCount(1), List.of(display.copyWithCount(1)),
                task.getMaxProgress(), data.getProgress(task), true,
                false, false, false);
        Quest quest = task.getQuest();
        long questId = FtbQuestObjectId.getId(quest);
        QuestSubmissionSnapshot snapshot = new QuestSubmissionSnapshot(
                questId, FtbQuestSubmissionScanner.resolveTitle(quest, questId, display),
                display.copyWithCount(1), false, false,
                QuestSubmissionEligibility.ELIGIBLE, List.of(requirement),
                List.of(), 0, false);

        QuestSubmissionPlan plan;
        try {
            plan = FtbQuestSubmissionPlanner.plan(player, snapshot, endpoint);
        } catch (CraftingPlanningTimeoutException timeout) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.plan.failure.planning_timeout");
            return true;
        } catch (RuntimeException | LinkageError failure) {
            RSIntegrationMod.LOGGER.error(
                    "[RSI-FTBQuests] Recursive submit planning failed task={}",
                    FtbQuestObjectId.getId(task), failure);
            if (handledBeforePlanning) {
                sendMissing(player, display,
                        Math.max(0L, task.getMaxProgress() - data.getProgress(task)));
            }
            return handledBeforePlanning;
        }
        if (!plan.feasible() || plan.graph().nodes().isEmpty()) {
            if (handledBeforePlanning) {
                sendMissing(player, display,
                        Math.max(0L, task.getMaxProgress() - data.getProgress(task)));
            }
            return handledBeforePlanning;
        }

        try {
            AsyncCraftChain chain = new AsyncCraftChain(
                    player.getUUID(), player.getServer(), endpoint, plan.graph());
            chain.onDone(() -> {
                ServerPlayer current = player.getServer().getPlayerList().getPlayer(player.getUUID());
                if (current == null) return;
                if (chain.state() != AsyncCraftChain.State.COMPLETED) {
                    RsiChatNotifier.sendError(current, RsiChatNotifier.Channel.QUEST,
                            "rsi.ftb_quest.error.crafting_failed", chain.abortReason());
                    return;
                }
                TeamData currentData = TeamData.get(current);
                long currentRemaining = currentData == null ? 0L
                        : Math.max(0L, task.getMaxProgress() - currentData.getProgress(task));
                if (currentData == null || currentRemaining <= 0L) {
                    if (currentRemaining > 0L) sendMissing(current, display, currentRemaining);
                    return;
                }
                SubmissionResult finalSubmission = submitTransaction(
                        task, currentData, current, endpoint,
                        (int) Math.min(Integer.MAX_VALUE, currentRemaining), display);
                if (finalSubmission.remaining() > 0L) {
                    sendMissing(current, display, finalSubmission.remaining());
                }
            });
            boolean completed = AsyncCraftManager.getInstance()
                    .submitAndAdvance(chain, player.getServer());
            if (!completed) {
                RsiChatNotifier.sendInfo(player, RsiChatNotifier.Channel.QUEST,
                        "rsi.ftb_quest.info.crafting_started", plan.graph().nodes().size());
            }
            return true;
        } catch (RuntimeException | LinkageError failure) {
            RSIntegrationMod.LOGGER.error(
                    "[RSI-FTBQuests] Failed to start recursive submit task={}",
                    FtbQuestObjectId.getId(task), failure);
            if (handledBeforePlanning) {
                sendMissing(player, display,
                        Math.max(0L, task.getMaxProgress() - data.getProgress(task)));
            }
            return handledBeforePlanning;
        }
    }

    private static SubmissionResult submitTransaction(
            ItemTask task, TeamData data, ServerPlayer player,
            @Nullable CraftStorageEndpoint endpoint, int count, ItemStack display) {
        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            ledger.setStorageEndpoint(endpoint);
            int mark = ledger.reservationMark();
            var ingredient = new QuestTaskIngredient(task, List.of(display));
            int reserved = ledger.reserveUpToFromMainInventoryThenEndpoint(
                    ingredient, count, player, endpoint);
            if (reserved <= 0) {
                RSIntegrationMod.LOGGER.info(
                        "[RSI-FTBQuests] No ledger match for task={} endpoint={}; trying native inventory submission",
                        FtbQuestObjectId.getId(task), endpoint == null ? "none"
                                : endpoint.session().reference().backendId());
                return new SubmissionResult(SubmissionStatus.NO_MUTATION, count);
            }
            RSIntegrationMod.LOGGER.info(
                    "[RSI-FTBQuests] Reserved task={} requested={} reserved={} endpoint={}",
                    FtbQuestObjectId.getId(task), count, reserved, endpoint == null ? "none"
                            : endpoint.session().reference().backendId());
            ExtractionLedger.ReservationToken token = ledger.tokenSince(mark);
            boolean committed;
            try (QuestInventorySubmissionContext.Scope ignored =
                         QuestInventorySubmissionContext.open()) {
                committed = ledger.commitToEndpoint(endpoint, player);
            }
            if (!committed) {
                RSIntegrationMod.LOGGER.warn(
                        "[RSI-FTBQuests] Ledger commit rejected task={}; trying native inventory submission",
                        FtbQuestObjectId.getId(task));
                return new SubmissionResult(SubmissionStatus.NO_MUTATION,
                        Math.max(0L, task.getMaxProgress() - data.getProgress(task)));
            }

            // 扣料可能同步触发其他 FTB 回调；写入前重新检查任务和实际扣出的物品。
            boolean canSettle;
            try {
                List<ItemStack> extracted = ledger.committedStacks(token);
                canSettle = !data.isLocked() && !data.isCompleted(task)
                        && extracted.stream().mapToLong(ItemStack::getCount).sum() == reserved
                        && extracted.stream().allMatch(ingredient::test);
            } catch (RuntimeException | LinkageError failure) {
                canSettle = false;
                RSIntegrationMod.LOGGER.warn("[RSI-FTBQuests] Could not validate task {} after extraction",
                        FtbQuestObjectId.getId(task), failure);
            }
            if (!canSettle) {
                RSIntegrationMod.LOGGER.warn(
                        "[RSI-FTBQuests] Task {} became locked or rejected extracted materials; refunding {} item(s)",
                        FtbQuestObjectId.getId(task), reserved);
                ledger.refundCommittedToEndpoint(token, endpoint, player);
                return new SubmissionResult(SubmissionStatus.HANDLED,
                        Math.max(0L, task.getMaxProgress() - beforeProgress(data, task)));
            }

            long before = beforeProgress(data, task);
            long expectedAccepted = QuestProgressSettlement.expectedAccepted(
                    before, task.getMaxProgress(), reserved);
            if (expectedAccepted != reserved) {
                RSIntegrationMod.LOGGER.warn(
                        "[RSI-FTBQuests] Reservation exceeds task capacity task={} reserved={} before={} max={}",
                        FtbQuestObjectId.getId(task), reserved, before, task.getMaxProgress());
                ledger.refundCommittedToEndpoint(token, endpoint, player);
                return new SubmissionResult(SubmissionStatus.HANDLED,
                        Math.max(0L, task.getMaxProgress() - before));
            }
            long after;
            boolean reachedCompletion;
            try (QuestSubmissionAutoCompletionContext.Scope ignored =
                         QuestSubmissionAutoCompletionContext.open()) {
                data.addProgress(task, reserved);
                after = data.getProgress(task);
                reachedCompletion = data.isCompleted(task);
            }
            long accepted = Math.max(0L, after - before);
            if (accepted != reserved && !reachedCompletion) {
                RSIntegrationMod.LOGGER.error(
                        "[RSI-FTBQuests] Transaction invariant failed for task {}: reserved={}, accepted={}",
                        FtbQuestObjectId.getId(task), reserved, accepted);
                if (QuestProgressSettlement.shouldRefundRejectedProgress(accepted)) {
                    ledger.refundCommittedToEndpoint(token, endpoint, player);
                    return new SubmissionResult(SubmissionStatus.HANDLED,
                            Math.max(0L, task.getMaxProgress() - after));
                }
                // 任务已接受部分材料，不能整笔退回。
                ledger.settleCommitted(token);
                return new SubmissionResult(SubmissionStatus.HANDLED,
                        Math.max(0L, task.getMaxProgress() - after));
            }
            ledger.settleCommitted(token);
            RSIntegrationMod.LOGGER.info(
                    "[RSI-FTBQuests] Settled task={} progress={} -> {} completed={}",
                    FtbQuestObjectId.getId(task), before, after, reachedCompletion);
            if (reachedCompletion) {
                // 先结算扣料，再让 FTB 自动领奖或重置任务。
                data.checkAutoCompletion(task.getQuest());
            }
            long stillMissing = reachedCompletion
                    ? 0L : Math.max(0L, task.getMaxProgress() - after);
            return new SubmissionResult(SubmissionStatus.SETTLED, stillMissing);
        } catch (RuntimeException exception) {
            RSIntegrationMod.LOGGER.error(
                    "[RSI-FTBQuests] Explicit transaction failed for task {}",
                    FtbQuestObjectId.getId(task), exception);
            return new SubmissionResult(SubmissionStatus.HANDLED,
                    Math.max(0L, task.getMaxProgress() - beforeProgress(data, task)));
        }
    }

    private static long beforeProgress(TeamData data, ItemTask task) {
        return data == null ? 0L : data.getProgress(task);
    }

    private static boolean canExtract(INetwork network, ServerPlayer player) {
        var security = network.getSecurityManager();
        return security == null || security.hasPermission(Permission.EXTRACT, player);
    }

    private static void sendMissing(ServerPlayer player, ItemStack display, long count) {
        if (display.isEmpty() || count <= 0L) return;
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new QuestMissingBookmarkPacket(display, count));
    }

}
