package com.huanghuang.rsintegration.crafting.batch;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.util.function.Supplier;

/** 调度器反复探测机器时暂不发送玩家聊天提示。 */
public final class PreparationMessageScope implements AutoCloseable {
    private static final ThreadLocal<Boolean> SILENT = new ThreadLocal<>();
    private static final PreparationMessageScope OUTER = new PreparationMessageScope();
    private static final PreparationMessageScope NESTED = new PreparationMessageScope();

    private PreparationMessageScope() {}

    public static IBatchDelegate.PreparationResult prepare(
            IBatchDelegate delegate, ServerPlayer player, ResourceLocation recipeId,
            @Nullable ResourceLocation dimension, BlockPos position) {
        try (var ignored = open()) {
            return delegate.prepare(player, recipeId, dimension, position);
        }
    }

    public static boolean isSilent() {
        return SILENT.get() == Boolean.TRUE;
    }

    /** 嵌套探测沿用外层静默状态，只有最外层负责恢复。 */
    public static PreparationMessageScope open() {
        if (isSilent()) return NESTED;
        SILENT.set(true);
        return OUTER;
    }

    @Override
    public void close() {
        if (this == OUTER) SILENT.remove();
    }

    public static <T> T callSilently(Supplier<T> action) {
        try (var ignored = open()) {
            return action.get();
        }
    }
}
