package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.PatternDisk;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.api.util.Action;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;
import java.nio.file.Files;
import java.io.IOException;

import static com.huanghuang.rsintegration.storage.rs.PatternRestartFixture.*;

/** 第二进程读完全相同隔离世界，不重新生成任何测试材料/任务。 */
@GameTestHolder("rs_integration_pattern_stage4_restart_read")
@PrefixGameTestTemplate(false)
public final class PatternRestartReadGameTest {
    private static boolean cancelled(GameTestHelper test, UUID parent) {
        return OwnedPatternTasks.receipts(test.getLevel().getServer(), OWNER, parent).stream()
                .anyMatch(receipt -> receipt.cancelled() && receipt.registered() && !receipt.unknown()
                        && receipt.confirmed() == 0 && receipt.published() == 0);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 600)
    public static void recoverOnlySameOriginalNetworkAndRejectReplacement(GameTestHelper test) {
        PatternTestCleanup.after(test, () -> test.getLevel().setChunkForced(POSITIVE.getX() >> 4, POSITIVE.getZ() >> 4, false));
        PatternTestCleanup.after(test, () -> test.getLevel().setChunkForced(REPLACEMENT.getX() >> 4, REPLACEMENT.getZ() >> 4, false));
        PatternTestCleanup.after(test, () -> test.getLevel().setChunkForced(UNIFIED_OK.getX() >> 4, UNIFIED_OK.getZ() >> 4, false));
        PatternTestCleanup.after(test, () -> test.getLevel().setChunkForced(UNIFIED_FAILED.getX() >> 4, UNIFIED_FAILED.getZ() >> 4, false));
        var original = loaded(test, POSITIVE);
        var prior = loaded(test, REPLACEMENT);
        var unified = loaded(test, UNIFIED_OK);
        var failed = loaded(test, UNIFIED_FAILED);
        final UUID[] priorAnchor = {null};
        final Fixture[] replaced = {null};
        test.startSequence().thenIdle(80)
                .thenWaitUntil(() -> { original.ready(test); prior.ready(test);
                    unifiedReady(test, unified); unifiedReady(test, failed); })
                .thenWaitUntil(() -> test.assertTrue(cancelled(test, ACTIVE) && cancelled(test, ESCROW)
                        && cancelled(test, OLD_NETWORK) && cancelled(test, UNIFIED_POSITIVE), "等待真实正常重启取消/托管关联"))
                .thenExecute(() -> {
                    test.assertTrue(count(original, Items.OAK_LOG) == 2 && count(original, Items.RAW_IRON) == 0
                            && count(original, Items.COAL) == 0
                            && count(prior, Items.OAK_LOG) == 2, "满仓原有余物尚不能写回");
                    test.assertTrue(original.network().getCraftingManager().getTasks().isEmpty(),
                            "同一实际原生任务仅被恢复取消，未重新派单");
                    test.assertTrue(original.network().extractItem(new ItemStack(Items.DIRT), 5, Action.PERFORM).getCount() == 5,
                            "原网实际腾出五份余料空间失败");
                    priorAnchor[0] = ((PatternNetworkIdentity) prior.network()).rsi$patternAnchor();
                    test.assertTrue(priorAnchor[0] != null, "原网络实际anchor未保存");
                    // 旧网满仓且仍有真实拒收物时替换 controller，原盘位置相同也不允许新网领取旧单。
                    test.getLevel().removeBlock(REPLACEMENT, false);
                    test.getLevel().setBlockAndUpdate(REPLACEMENT,
                            RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get().defaultBlockState());
                    replaced[0] = loaded(test, REPLACEMENT);
                })
                .thenWaitUntil(() -> {
                    test.assertTrue(count(original, Items.OAK_LOG) == 3 && count(original, Items.RAW_IRON) == 2
                            && count(original, Items.COAL) == 2,
                            "正常关闭后仅恢复原网真实取消与托管余料");
                    replaced[0].ready(test);
                })
                .thenExecute(() -> {
                    UUID newAnchor = ((PatternNetworkIdentity) replaced[0].network()).rsi$ensurePatternAnchor();
                    test.assertTrue(newAnchor != null && !newAnchor.equals(priorAnchor[0]), "同坐标替换必须获得新原网标识");
                    test.assertTrue(replaced[0].network().extractItem(new ItemStack(Items.DIRT), 1, Action.PERFORM).getCount() == 1,
                            "在新网络真实腾出空间失败");
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    test.assertTrue(count(original, Items.OAK_LOG) == 3 && count(original, Items.RAW_IRON) == 2
                            && count(original, Items.COAL) == 2
                            && count(original, Items.IRON_INGOT) == 0 && count(original, Items.OAK_PLANKS) == 0,
                            "正常重启不能重发、复制或续父图");
                    test.assertTrue(count(replaced[0], Items.OAK_LOG) == 2,
                            "同坐标新网不能领取旧网络真实退款");
                    test.assertTrue(OwnedPatternTasks.receipts(test.getLevel().getServer(), OWNER, OLD_NETWORK)
                            .stream().anyMatch(OwnedPatternTasks.Receipt::unknown), "旧网失联须明确封存待核对");
                    test.assertTrue(count(unified, Items.RAW_IRON) == 600 && count(unified, Items.COAL) == 600
                            && unified.network().getCraftingManager().getTasks().isEmpty(),
                            "独立归墟和 RS 均有真实检查点时才恢复原网取消，六件只退一次");
                    test.assertTrue(count(failed, Items.RAW_IRON) == 600 && count(failed, Items.COAL) == 600,
                            "归墟写失败后独立盘回退至600，绝不能把原生另外六件自动退成606");
                    var server = test.getLevel().getServer();
                    var journal = OwnedPatternJournal.get(server);
                    var okAnchor = ((PatternNetworkIdentity) unified.network()).rsi$patternAnchor();
                    var failedAnchor = ((PatternNetworkIdentity) failed.network()).rsi$patternAnchor();
                    var proof = new PatternDisk(UnifiedDiskManager.existing(server).worldId(), unifiedDiskId(unified));
                    test.assertTrue(journal.acceptedUnifiedCheckpoints(okAnchor).stream()
                                    .anyMatch(checkpoint -> checkpoint.disk().equals(proof)),
                            "真实来源钩子必须自动持久登记正确世界和物理盘，不可仅用RS水位恢复");
                    test.assertTrue(journal.acceptedUnifiedCheckpoints(failedAnchor).isEmpty(),
                            "真实保存失败的归墟盘不得存在已接受的恢复凭据");
                    var receipts = OwnedPatternTasks.receipts(server, OWNER, UNIFIED_UNCERTAIN);
                    test.assertTrue(receipts.size() == 1 && receipts.get(0).unknown() && !receipts.get(0).cancelled(),
                            "缺少归墟水位的旧原生任务必须保留UNKNOWN");
                    boolean recordedRequired = journal.save(new CompoundTag()).getList("entries", Tag.TAG_COMPOUND)
                            .stream().map(tag -> (CompoundTag) tag)
                            .anyMatch(tag -> tag.hasUUID("task") && tag.getUUID("task").equals(receipts.get(0).taskId())
                                    && tag.getBoolean("checkpointUnifiedRequired") && !tag.getBoolean("checkpointReady"));
                    test.assertTrue(recordedRequired, "归墟实际PERFORM钩子应留下关闭失败的盘依赖");
                    var frozen = failed.network().getCraftingManager().getTask(receipts.get(0).taskId());
                    test.assertTrue(frozen != null && held(frozen, Items.RAW_IRON) == 6 && held(frozen, Items.COAL) == 6,
                            "真实原生存档中六件证据仍保留，不能被删除或重发");
                    // 仅清理隔离测试服故障注入文件；不补造失败进程的关闭凭据。
                    var previous = unifiedDirectory(test, failed).resolve("manifest.previous.bin");
                    try {
                        Files.delete(previous.resolve("block-replace")); Files.delete(previous);
                        Files.move(previous.resolveSibling("manifest-test-held.bin"), previous);
                    } catch (IOException failure) { throw new IllegalStateException("测试故障文件清理失败", failure); }
                }).thenSucceed();
    }
}
