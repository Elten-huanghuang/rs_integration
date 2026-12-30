package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

import javax.annotation.Nullable;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Create 多机器生命周期协作者：统一管理多台关联机器的区块保活票据、跨族工作站锁以及领地交互权限校验。
 *
 * <p>设计要点：</p>
 * <ul>
 *     <li>弥补 {@code AbstractBatchDelegate#forceMachineChunk} 仅跟踪单个 {@code forcedChunkOwner}
 *     的局限：按 {@code (dimension, ChunkPos)} 维护独立保活票据集合，多台机器（如序列装配的机械手/压机/注液器/锯、
 *     跨区块动力合成器阵列、压机+工作盆/置物台）可同时保活，互不覆盖。</li>
 *     <li>严格只对<b>已加载区块</b>（{@link CreateKineticSupport#isPosLoaded}）申请票据，绝不强加载未加载区块。</li>
 *     <li>与 {@link CreateWorkstationLocks} 协同管理辅助锁，在准备失败、完成、取消、异常或停服时一次性幂等释放。</li>
 *     <li>统一封装 {@link ProtectionChecker#canInteract}，供全部 Create 子包在绑定、准备和关键投料/容器交互前校验权限。</li>
 * </ul>
 */
public final class CreateMultiMachineLifecycle {

    /** 区块票据底层适配接口，默认桥接 {@link ForcedChunkTicketManager}，便于单测注入桩实现。 */
    public interface ChunkTicketBackend {
        boolean retain(ServerLevel level, BlockPos owner);

        boolean release(ServerLevel level, BlockPos owner);
    }

    /** 权限校验底层适配接口，默认桥接 {@link ProtectionChecker#canInteract}，便于单测验证拒绝与重校验路径。 */
    public interface InteractionPolicy {
        boolean canInteract(ServerPlayer player, ServerLevel level, BlockPos pos);
    }

    private static final ChunkTicketBackend DEFAULT_TICKET_BACKEND = new ChunkTicketBackend() {
        @Override
        public boolean retain(ServerLevel level, BlockPos owner) {
            return ForcedChunkTicketManager.retain(level, owner);
        }

        @Override
        public boolean release(ServerLevel level, BlockPos owner) {
            return ForcedChunkTicketManager.release(level, owner);
        }
    };

    private static final InteractionPolicy DEFAULT_INTERACTION_POLICY = ProtectionChecker::canInteract;

    /** 全局活跃生命周期注册表，确保停服时能兜底清空一切残留票据与工作站锁。 */
    private static final Set<CreateMultiMachineLifecycle> ACTIVE_INSTANCES =
            Collections.newSetFromMap(new ConcurrentHashMap<>());

    public record ChunkKey(ResourceLocation dimension, ChunkPos chunkPos) {
        public ChunkKey {
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(chunkPos, "chunkPos");
        }

        public static ChunkKey of(ServerLevel level, BlockPos pos) {
            return new ChunkKey(level.dimension().location(), new ChunkPos(pos));
        }
    }

    private record HeldTicket(ServerLevel level, BlockPos ownerPos) {}

    private final Object lockOwnerToken;
    private final ChunkTicketBackend ticketBackend;
    private final InteractionPolicy interactionPolicy;
    private final Map<ChunkKey, HeldTicket> heldTickets = new LinkedHashMap<>();
    private final Set<CreateWorkstationLocks.LockKey> heldLocks = new LinkedHashSet<>();

    public CreateMultiMachineLifecycle() {
        this(new Object(), DEFAULT_TICKET_BACKEND, DEFAULT_INTERACTION_POLICY);
    }

    public CreateMultiMachineLifecycle(Object lockOwnerToken) {
        this(lockOwnerToken, DEFAULT_TICKET_BACKEND, DEFAULT_INTERACTION_POLICY);
    }

    CreateMultiMachineLifecycle(
            Object lockOwnerToken,
            ChunkTicketBackend ticketBackend,
            InteractionPolicy interactionPolicy) {
        this.lockOwnerToken = Objects.requireNonNull(lockOwnerToken, "lockOwnerToken");
        this.ticketBackend = Objects.requireNonNull(ticketBackend, "ticketBackend");
        this.interactionPolicy = Objects.requireNonNull(interactionPolicy, "interactionPolicy");
    }

    // -------------------------------------------------------------------------
    // 统一领地 / 交互权限校验
    // -------------------------------------------------------------------------

    /**
     * 静态便捷入口：校验玩家是否具备指定坐标的方块交互权限。
     * 玩家为空、已断开或坐标为空时 fail-closed 返回 {@code false}。
     */
    public static boolean canPlayerInteract(
            @Nullable ServerPlayer player,
            @Nullable ServerLevel level,
            @Nullable BlockPos pos) {
        return checkInteraction(DEFAULT_INTERACTION_POLICY, player, level, pos);
    }

    /** 静态便捷入口：校验玩家对一组关联坐标是否全部具备交互权限。 */
    public static boolean canPlayerInteractAll(
            @Nullable ServerPlayer player,
            @Nullable ServerLevel level,
            @Nullable Collection<BlockPos> positions) {
        if (positions == null || positions.isEmpty()) {
            return player != null && !player.hasDisconnected() && level != null;
        }
        for (BlockPos pos : positions) {
            if (!canPlayerInteract(player, level, pos)) return false;
        }
        return true;
    }

    /** 实例方法：使用当前生命周期绑定的权限策略校验单个坐标。 */
    public boolean checkPlayerInteract(
            @Nullable ServerPlayer player,
            @Nullable ServerLevel level,
            @Nullable BlockPos pos) {
        return checkInteraction(interactionPolicy, player, level, pos);
    }

    /** 实例方法：使用当前生命周期绑定的权限策略校验一组坐标。 */
    public boolean checkPlayerInteractAll(
            @Nullable ServerPlayer player,
            @Nullable ServerLevel level,
            @Nullable Collection<BlockPos> positions) {
        if (positions == null || positions.isEmpty()) {
            return player != null && !player.hasDisconnected() && level != null;
        }
        for (BlockPos pos : positions) {
            if (!checkPlayerInteract(player, level, pos)) return false;
        }
        return true;
    }

    private static boolean checkInteraction(
            InteractionPolicy policy,
            @Nullable ServerPlayer player,
            @Nullable ServerLevel level,
            @Nullable BlockPos pos) {
        if (player == null || player.hasDisconnected() || level == null || pos == null) {
            return false;
        }
        return policy.canInteract(player, level, pos);
    }

    // -------------------------------------------------------------------------
    // 多机器区块保活票据管理（绝不强加载未加载区块）
    // -------------------------------------------------------------------------

    /**
     * 为指定已加载机器坐标申请区块保活票据；同一 {@code (dimension, ChunkPos)} 内多次调用幂等，
     * 不同区块独立保活、互不覆盖。若坐标所在区块尚未加载，直接返回 {@code false}。
     */
    public synchronized boolean retainChunk(@Nullable ServerLevel level, @Nullable BlockPos pos) {
        if (!CreateKineticSupport.isPosLoaded(level, pos)) {
            return false;
        }
        BlockPos immutablePos = pos.immutable();
        ChunkKey key = ChunkKey.of(level, immutablePos);
        if (heldTickets.containsKey(key)) {
            return true;
        }
        if (!ticketBackend.retain(level, immutablePos)) {
            return false;
        }
        heldTickets.put(key, new HeldTicket(level, immutablePos));
        ACTIVE_INSTANCES.add(this);
        return true;
    }

    /**
     * 批量为同一维度内的多个已加载机器坐标申请保活票据；若任一坐标未加载或申请失败，
     * 自动回滚本次新申请的票据（保留此前已持有的票据），返回 {@code false}。
     */
    public synchronized boolean retainChunks(
            @Nullable ServerLevel level, @Nullable Collection<BlockPos> positions) {
        if (level == null) return false;
        if (positions == null || positions.isEmpty()) return true;
        Set<ChunkKey> newlyAdded = new LinkedHashSet<>();
        for (BlockPos pos : positions) {
            if (pos == null) continue;
            if (!CreateKineticSupport.isPosLoaded(level, pos)) {
                rollbackNewTickets(newlyAdded);
                return false;
            }
            BlockPos immutablePos = pos.immutable();
            ChunkKey key = ChunkKey.of(level, immutablePos);
            if (heldTickets.containsKey(key)) continue;
            if (!ticketBackend.retain(level, immutablePos)) {
                rollbackNewTickets(newlyAdded);
                return false;
            }
            heldTickets.put(key, new HeldTicket(level, immutablePos));
            newlyAdded.add(key);
        }
        if (!newlyAdded.isEmpty()) {
            ACTIVE_INSTANCES.add(this);
        }
        return true;
    }

    private void rollbackNewTickets(Set<ChunkKey> newlyAdded) {
        for (ChunkKey key : newlyAdded) {
            HeldTicket ticket = heldTickets.remove(key);
            if (ticket != null) {
                ticketBackend.release(ticket.level(), ticket.ownerPos());
            }
        }
        if (heldTickets.isEmpty() && heldLocks.isEmpty()) {
            ACTIVE_INSTANCES.remove(this);
        }
    }

    /** 释放当前生命周期持有的全部区块保活票据（幂等）。 */
    public synchronized void releaseAllChunks() {
        if (heldTickets.isEmpty()) return;
        var iterator = heldTickets.entrySet().iterator();
        while (iterator.hasNext()) {
            HeldTicket ticket = iterator.next().getValue();
            if (ticketBackend.release(ticket.level(), ticket.ownerPos())) {
                iterator.remove();
            }
        }
        if (heldTickets.isEmpty() && heldLocks.isEmpty()) {
            ACTIVE_INSTANCES.remove(this);
        }
    }

    public synchronized int retainedChunkCount() {
        return heldTickets.size();
    }

    public synchronized boolean isChunkRetained(@Nullable ServerLevel level, @Nullable BlockPos pos) {
        if (level == null || pos == null) return false;
        return heldTickets.containsKey(ChunkKey.of(level, pos));
    }

    // -------------------------------------------------------------------------
    // 跨 ModType 关联工作站锁管理
    // -------------------------------------------------------------------------

    public synchronized boolean acquireLock(ResourceLocation dim, BlockPos pos) {
        Objects.requireNonNull(dim, "dim");
        Objects.requireNonNull(pos, "pos");
        if (!CreateWorkstationLocks.tryAcquire(dim, pos, lockOwnerToken)) {
            return false;
        }
        heldLocks.add(new CreateWorkstationLocks.LockKey(dim, pos));
        ACTIVE_INSTANCES.add(this);
        return true;
    }

    public synchronized boolean acquireLocks(ResourceLocation dim, Collection<BlockPos> positions) {
        Objects.requireNonNull(dim, "dim");
        if (positions == null || positions.isEmpty()) return true;
        if (!CreateWorkstationLocks.tryAcquireAll(dim, positions, lockOwnerToken)) {
            return false;
        }
        for (BlockPos pos : positions) {
            if (pos != null) heldLocks.add(new CreateWorkstationLocks.LockKey(dim, pos));
        }
        if (!heldLocks.isEmpty()) {
            ACTIVE_INSTANCES.add(this);
        }
        return true;
    }

    public synchronized void releaseAllLocks() {
        heldLocks.clear();
        CreateWorkstationLocks.releaseAllByOwner(lockOwnerToken);
        if (heldTickets.isEmpty()) {
            ACTIVE_INSTANCES.remove(this);
        }
    }

    public synchronized boolean holdsLock(@Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        if (dim == null || pos == null) return false;
        return Objects.equals(lockOwnerToken, CreateWorkstationLocks.ownerOf(dim, pos));
    }

    public synchronized int heldLockCount() {
        return heldLocks.size();
    }

    public Object lockOwnerToken() {
        return lockOwnerToken;
    }

    // -------------------------------------------------------------------------
    // 一次性全量释放与停服全局清理
    // -------------------------------------------------------------------------

    /** 一次性幂等释放本生命周期持有的全部区块保活票据与工作站锁。 */
    public synchronized void releaseAll() {
        releaseAllLocks();
        releaseAllChunks();
        ACTIVE_INSTANCES.remove(this);
    }

    /** 服务端停止时清空全部活跃多机器生命周期实例残留的票据与工作站锁。 */
    public static void clearAllOnServerStop() {
        for (CreateMultiMachineLifecycle instance : Set.copyOf(ACTIVE_INSTANCES)) {
            instance.releaseAll();
        }
        ACTIVE_INSTANCES.clear();
        CreateWorkstationLocks.clearAll();
    }
}
