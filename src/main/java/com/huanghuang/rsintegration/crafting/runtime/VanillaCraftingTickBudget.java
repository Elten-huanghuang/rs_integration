package com.huanghuang.rsintegration.crafting.runtime;

/** Server-thread budget shared by all vanilla crafting chains during one tick. */
public final class VanillaCraftingTickBudget {
    private final int limit;
    private int used;

    public VanillaCraftingTickBudget(int limit) {
        if (limit <= 0) throw new IllegalArgumentException("limit must be positive");
        this.limit = limit;
    }

    public ChainAllowance allowance(int perChainLimit) {
        return allowance(perChainLimit, 0);
    }

    public ChainAllowance allowance(int perChainLimit, int alreadyUsed) {
        int remaining = Math.max(0, Math.max(0, perChainLimit) - Math.max(0, alreadyUsed));
        return new ChainAllowance(this, remaining);
    }

    public int used() {
        return used;
    }

    public int limit() {
        return limit;
    }

    public int remaining() {
        return Math.max(0, limit - used);
    }

    private int claimUpTo(int requested) {
        int granted = Math.min(Math.max(0, requested), limit - used);
        used += granted;
        return granted;
    }

    public static final class ChainAllowance {
        private final VanillaCraftingTickBudget global;
        private final int limit;
        private int used;

        private ChainAllowance(VanillaCraftingTickBudget global, int limit) {
            this.global = global;
            this.limit = Math.max(0, limit);
        }

        public int remaining() {
            return Math.max(0, Math.min(limit - used, global.limit - global.used));
        }

        public int claimUpTo(int requested) {
            int granted = global.claimUpTo(Math.min(Math.max(0, requested), limit - used));
            used += granted;
            return granted;
        }

        public boolean tryClaimExact(int requested) {
            if (requested <= 0) throw new IllegalArgumentException("requested must be positive");
            if (remaining() < requested) return false;
            return claimUpTo(requested) == requested;
        }

        public int used() {
            return used;
        }
    }
}
