package com.huanghuang.rsintegration.crafting.support;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.Objects;
import java.util.function.BiPredicate;

/** 服务端配方阶段门禁；没有兼容实现时不拦截。 */
public final class RecipeStageGate {
    private static volatile BiPredicate<Recipe<?>, ServerPlayer> gate = (recipe, player) -> false;

    private RecipeStageGate() {}

    public static void register(BiPredicate<Recipe<?>, ServerPlayer> implementation) {
        gate = Objects.requireNonNull(implementation);
    }

    public static boolean isRecipeLocked(@Nullable Recipe<?> recipe, @Nullable ServerPlayer player) {
        return gate.test(recipe, player);
    }
}
