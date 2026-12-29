package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.feature.pattern.guard.PatternNativeAdmission;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraftforge.common.util.FakePlayer;

import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 隔离 FakePlayer 也通过真实在线玩家表及全局原生准入队列；不手工开启计算槽。 */
final class NativePatternGameTestAdmission {
    private final GameTestHelper test;
    private final FakePlayer player;
    private final EmbeddedChannel channel;

    NativePatternGameTestAdmission(GameTestHelper test, FakePlayer player) {
        this.test = test;
        this.player = player;
        var connection = new Connection(PacketFlow.SERVERBOUND);
        this.channel = new EmbeddedChannel(connection);
        PatternTestCleanup.trackPlayer(test, player, channel);
        connection.setProtocol(ConnectionProtocol.PLAY);
        player.server.getPlayerList().placeNewPlayer(connection, player);
    }

    <T> void append(GameTestSequence sequence, Supplier<T> operation, Consumer<T> verify) {
        final class Pending {
            T result;
            Throwable failure;
            boolean done;
        }
        var pending = new Pending();
        sequence.thenExecute(() -> {
            var handle = PatternNativeAdmission.enqueue(player.getUUID(), UUID.randomUUID(), () -> {
                try {
                    pending.result = operation.get();
                } catch (RuntimeException | LinkageError | AssertionError failure) {
                    pending.failure = failure;
                } finally {
                    pending.done = true;
                }
            }, () -> {
                pending.failure = new AssertionError("全局真实原生准入被丢弃");
                pending.done = true;
            });
            test.assertTrue(handle != null, "全局真实原生准入入队失败");
            if (handle != null) PatternTestCleanup.after(test, handle::cancel);
        }).thenWaitUntil(() -> test.assertTrue(pending.done, "等待全局实际原生计算名额"))
                .thenExecute(() -> {
                    if (pending.failure instanceof RuntimeException ex) throw ex;
                    if (pending.failure instanceof Error ex) throw ex;
                    test.assertTrue(pending.failure == null, "实际原生计算失败");
                    verify.accept(pending.result);
                });
    }

    /** 原生普通订单/只读对照不走 RSI adapter；夹具仍使用同一全局真实计算名额。 */
    <T> void appendOracle(GameTestSequence sequence, Supplier<T> operation, Consumer<T> verify) {
        append(sequence, () -> {
            if (!PatternNativeAdmission.consume()) throw new IllegalStateException("无真实原生准入");
            long started = System.nanoTime();
            try {
                return operation.get();
            } finally {
                PatternNativeAdmission.recordCalculation(System.nanoTime() - started);
            }
        }, verify);
    }


}
