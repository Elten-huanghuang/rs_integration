package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternConfigRevision;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraftforge.common.util.FakePlayer;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Map;

/** 只用于隔离 GameTest。多个场景可并行运行，最后一项结束才恢复配置。 */
public final class PatternTestCleanup implements GameTestListener {
    private static final Map<GameTestHelper, PatternTestCleanup> ACTIVE = new IdentityHashMap<>();
    private static int configUsers;
    private static boolean previousPreview;
    private static boolean previousCrafting;

    private final GameTestHelper test;
    private final ArrayDeque<Runnable> actions = new ArrayDeque<>();

    private PatternTestCleanup(GameTestHelper test) {
        this.test = test;
        // 1.20.1 的 Helper 未公开本次测试的完成监听器，按类型取得测试实例，避免依赖混淆字段名。
        for (var field : GameTestHelper.class.getDeclaredFields()) {
            if (field.getType() != GameTestInfo.class) continue;
            try {
                field.setAccessible(true);
                ((GameTestInfo) field.get(test)).addListener(this);
                return;
            } catch (IllegalAccessException failure) {
                throw new IllegalStateException(failure);
            }
        }
        throw new IllegalStateException("缺少 GameTestInfo");
    }

    public static void after(GameTestHelper test, Runnable action) {
        ACTIVE.computeIfAbsent(test, PatternTestCleanup::new).actions.push(action);
    }

    public static void trackPlayer(GameTestHelper test, FakePlayer player, EmbeddedChannel channel) {
        after(test, channel::finishAndReleaseAll);
        after(test, () -> {
            var players = player.server.getPlayerList();
            if (players.getPlayer(player.getUUID()) == player) players.remove(player);
        });
    }

    public static void enable(GameTestHelper test) {
        after(test, () -> {
            if (--configUsers == 0) {
                RSIntegrationConfig.ENABLE_AUTO_CRAFTING.set(previousCrafting);
                preview(previousPreview);
            }
        });
        if (configUsers++ == 0) {
            previousPreview = RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.get();
            previousCrafting = RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get();
            preview(true);
            RSIntegrationConfig.ENABLE_AUTO_CRAFTING.set(true);
        }
    }

    private static void preview(boolean enabled) {
        if (RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.get() == enabled) return;
        RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.set(enabled);
        PatternConfigRevision.configChanged();
    }

    @Override public void testStructureLoaded(GameTestInfo info) {}
    @Override public void testPassed(GameTestInfo info) { finish(); }
    @Override public void testFailed(GameTestInfo info) { finish(); }

    private void finish() {
        ACTIVE.remove(test);
        RuntimeException errors = null;
        while (!actions.isEmpty()) {
            try {
                actions.pop().run();
            } catch (RuntimeException | AssertionError failure) {
                if (errors == null) errors = new IllegalStateException("样板测试资源清理失败");
                errors.addSuppressed(failure);
            }
        }
        if (errors != null) throw errors;
    }
}
