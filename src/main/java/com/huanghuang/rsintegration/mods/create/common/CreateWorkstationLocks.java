package com.huanghuang.rsintegration.mods.create.common;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cross-{@code ModType} auxiliary workstation lock table for Create machines.
 *
 * <p>RSI's {@code ParallelCraftGroup} leases support blocks per {@code modType.id()},
 * so two different Create {@code ModType}s sharing the same physical Basin or Depot
 * (for example {@code create_mixer} + {@code create_compacting} over one Basin, or
 * {@code create_press} + {@code create_spout} + {@code create_deployer} over one Depot)
 * coordinate exclusive ownership here.</p>
 */
public final class CreateWorkstationLocks {
    public record LockKey(ResourceLocation dimension, BlockPos pos) {
        public LockKey {
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(pos, "pos");
            pos = pos.immutable();
        }
    }

    private static final Map<LockKey, Object> LOCKS = new ConcurrentHashMap<>();

    private CreateWorkstationLocks() {}

    /**
     * Attempts to acquire an exclusive lock on {@code (dim, auxPos)} for {@code ownerToken}.
     * Re-entrant for the same {@code ownerToken}; returns {@code false} if locked by another owner.
     */
    public static boolean tryAcquire(ResourceLocation dim, BlockPos auxPos, Object ownerToken) {
        Objects.requireNonNull(dim, "dim");
        Objects.requireNonNull(auxPos, "auxPos");
        Objects.requireNonNull(ownerToken, "ownerToken");
        LockKey key = new LockKey(dim, auxPos);
        Object existing = LOCKS.putIfAbsent(key, ownerToken);
        return existing == null || Objects.equals(existing, ownerToken);
    }

    /**
     * Atomically acquires locks on all positions in {@code positions} for {@code ownerToken}.
     * If any position is locked by another owner, every newly acquired lock in this call
     * is rolled back (leaving any locks already held by {@code ownerToken} intact).
     */
    public static boolean tryAcquireAll(
            ResourceLocation dim, Collection<BlockPos> positions, Object ownerToken) {
        Objects.requireNonNull(dim, "dim");
        Objects.requireNonNull(positions, "positions");
        Objects.requireNonNull(ownerToken, "ownerToken");
        if (positions.isEmpty()) return true;

        List<LockKey> newlyAcquired = new ArrayList<>(positions.size());
        for (BlockPos pos : positions) {
            if (pos == null) continue;
            LockKey key = new LockKey(dim, pos);
            Object existing = LOCKS.putIfAbsent(key, ownerToken);
            if (existing == null) {
                newlyAcquired.add(key);
            } else if (!Objects.equals(existing, ownerToken)) {
                for (LockKey acquired : newlyAcquired) {
                    LOCKS.remove(acquired, ownerToken);
                }
                return false;
            }
        }
        return true;
    }

    public static boolean isLockedByOther(ResourceLocation dim, BlockPos auxPos, Object ownerToken) {
        Objects.requireNonNull(dim, "dim");
        Objects.requireNonNull(auxPos, "auxPos");
        Objects.requireNonNull(ownerToken, "ownerToken");
        Object existing = LOCKS.get(new LockKey(dim, auxPos));
        return existing != null && !Objects.equals(existing, ownerToken);
    }

    public static boolean isLocked(ResourceLocation dim, BlockPos auxPos) {
        Objects.requireNonNull(dim, "dim");
        Objects.requireNonNull(auxPos, "auxPos");
        return LOCKS.containsKey(new LockKey(dim, auxPos));
    }

    @Nullable
    public static Object ownerOf(ResourceLocation dim, BlockPos auxPos) {
        Objects.requireNonNull(dim, "dim");
        Objects.requireNonNull(auxPos, "auxPos");
        return LOCKS.get(new LockKey(dim, auxPos));
    }

    /** Releases {@code (dim, auxPos)} only if currently held by {@code ownerToken}. */
    public static void release(ResourceLocation dim, BlockPos auxPos, Object ownerToken) {
        if (dim == null || auxPos == null || ownerToken == null) return;
        LOCKS.remove(new LockKey(dim, auxPos), ownerToken);
    }

    public static void releaseAll(ResourceLocation dim, Collection<BlockPos> positions, Object ownerToken) {
        if (dim == null || positions == null || ownerToken == null) return;
        for (BlockPos pos : positions) {
            if (pos != null) LOCKS.remove(new LockKey(dim, pos), ownerToken);
        }
    }

    /** Releases every lock currently held by {@code ownerToken} across all dimensions. */
    public static void releaseAllByOwner(Object ownerToken) {
        if (ownerToken == null) return;
        LOCKS.entrySet().removeIf(entry -> Objects.equals(entry.getValue(), ownerToken));
    }

    /** Clears all locks (e.g. on server stop or test teardown). */
    public static void clearAll() {
        LOCKS.clear();
    }

    public static int activeLockCount() {
        return LOCKS.size();
    }
}
