package com.huanghuang.rsintegration.storage.rs;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Items;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.nio.file.Files;

import static com.huanghuang.rsintegration.storage.rs.PatternRestartFixture.*;

/** 第一进程，保留真实世界直到服务器正常关闭。 */
@GameTestHolder("rs_integration_pattern_stage4_restart_write")
@PrefixGameTestTemplate(false)
public final class PatternRestartWriteGameTest {
    @GameTest(template = "infinite_water", timeoutTicks = 600)
    public static void writeOwnedNativeAndActualEscrow(GameTestHelper test) {
        var original = install(test, POSITIVE, true);
        var oldNetwork = install(test, REPLACEMENT, false);
        var unified = installUnified(test, UNIFIED_OK);
        var failed = installUnified(test, UNIFIED_FAILED);
        final Running[] active = {null}, escrow = {null}, replacement = {null},
                unifiedActive = {null}, failedActive = {null};
        test.startSequence().thenIdle(80)
                .thenWaitUntil(() -> { original.ready(test); oldNetwork.ready(test);
                    unifiedReady(test, unified); unifiedReady(test, failed); })
                .thenExecute(() -> {
                    add(test, original, Items.RAW_IRON, 2);
                    add(test, original, Items.COAL, 2);
                    active[0] = begin(test, original, ACTIVE, Items.IRON_INGOT, 2);
                    active[0].claim().parentSettled(); // 只留下原生结算责任，不保留父图，不请求继续。
                    test.assertTrue(count(original, Items.RAW_IRON) == 0 && count(original, Items.COAL) == 0,
                            "原生任务应同时提取两种外料");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    add(test, original, Items.OAK_LOG, 3);
                    escrow[0] = begin(test, original, ESCROW, Items.OAK_PLANKS, 12);
                    escrow[0].claim().requestCancel();
                    escrow[0].claim().parentSettled();
                    add(test, original, Items.DIRT, ItemStorageType.ONE_K.getCapacity() - 2);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    add(test, oldNetwork, Items.OAK_LOG, 3);
                    replacement[0] = begin(test, oldNetwork, OLD_NETWORK, Items.OAK_PLANKS, 12);
                    replacement[0].claim().requestCancel();
                    replacement[0].claim().parentSettled();
                    add(test, oldNetwork, Items.DIRT, ItemStorageType.ONE_K.getCapacity() - 2);
                })
                .thenWaitUntil(() -> test.assertTrue(escrow[0].claim().cancelled() && replacement[0].claim().cancelled()
                        && !escrow[0].claim().unknown() && !replacement[0].claim().unknown(), "等待真实取消与实际余量"))
                .thenExecute(() -> {
                    test.assertTrue(active[0].claim().isRegistered()
                            && original.network().getCraftingManager().getTask(active[0].task().getId()) == active[0].task(),
                            "原生待加工任务必须仍真实登记并持料");
                    test.assertTrue(count(original, Items.OAK_LOG) == 2 && count(oldNetwork, Items.OAK_LOG) == 2
                            && count(original, Items.RAW_IRON) == 0 && count(original, Items.COAL) == 0,
                            "两个网络各实际只退两根原木、余一根托管，两种加工外料仍归原生任务");
                    test.assertTrue(count(original, Items.IRON_INGOT) == 0 && count(original, Items.OAK_PLANKS) == 0,
                            "不得提前完成或重新生产");
                })
                .thenExecute(() -> {
                    seedUnified(test, unified); seedUnified(test, failed);
                    unifiedActive[0] = beginUnified(test, unified, UNIFIED_POSITIVE);
                    failedActive[0] = beginUnified(test, failed, UNIFIED_UNCERTAIN);
                    unifiedActive[0].claim().parentSettled(); failedActive[0].claim().parentSettled();
                    for (var fixture : new Fixture[]{unified, failed}) {
                        test.assertTrue(count(fixture, Items.RAW_IRON) == 594 && count(fixture, Items.COAL) == 594,
                                "每个真实归墟盘必须正好被取六件两种初料");
                    }
                    // 在下一次磁盘保存之前制造持久真实 I/O 故障；不阻止 RS 原生任务存档。
                    var previous = unifiedDirectory(test, failed).resolve("manifest.previous.bin");
                    try {
                        Files.move(previous, previous.resolveSibling("manifest-test-held.bin"));
                        Files.createDirectory(previous);
                        Files.writeString(previous.resolve("block-replace"), "isolated-test");
                    } catch (IOException failure) { throw new IllegalStateException("测试盘保存故障未能建立", failure); }
                })
                .thenWaitUntil(() -> {
                    for (var running : new Running[]{unifiedActive[0], failedActive[0]}) {
                        test.assertTrue(running.claim().isRegistered() && !running.claim().unknown()
                                && held(running.task(), Items.RAW_IRON) == 6 && held(running.task(), Items.COAL) == 6,
                                "原生两种实际私盘各保管六件，尚未生成归属结果");
                    }
                }).thenSucceed();
    }
}
