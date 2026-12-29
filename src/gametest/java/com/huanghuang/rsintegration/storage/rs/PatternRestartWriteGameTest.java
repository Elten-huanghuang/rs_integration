package com.huanghuang.rsintegration.storage.rs;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Items;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import static com.huanghuang.rsintegration.storage.rs.PatternRestartFixture.*;

/** 第一进程，保留真实世界直到服务器正常关闭。 */
@GameTestHolder("rs_integration_pattern_stage4_restart_write")
@PrefixGameTestTemplate(false)
public final class PatternRestartWriteGameTest {
    @GameTest(template = "infinite_water", timeoutTicks = 400)
    public static void writeOwnedNativeAndActualEscrow(GameTestHelper test) {
        var original = install(test, POSITIVE, true);
        var oldNetwork = install(test, REPLACEMENT, false);
        final Running[] active = {null}, escrow = {null}, replacement = {null};
        test.startSequence().thenIdle(80)
                .thenWaitUntil(() -> { original.ready(test); oldNetwork.ready(test); })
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
                }).thenSucceed();
    }
}
