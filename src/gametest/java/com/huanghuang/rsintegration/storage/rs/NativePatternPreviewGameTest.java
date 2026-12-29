package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternTaskAccessor;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.InvalidateCause;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask;
import com.refinedmods.refinedstorage.apiimpl.storage.FluidStorageType;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.CrafterBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import com.refinedmods.refinedstorage.item.PatternItem;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 仅运行于独立阶段2测试世界，所有 create 返回的任务永不启动。 */
@GameTestHolder("rs_integration_pattern_stage2")
@PrefixGameTestTemplate(false)
public final class NativePatternPreviewGameTest {
    @GameTest(template = "infinite_water", timeoutTicks = 200)
    public static void mixedNativePlanFreezesActualExternalItemsAndFluidsWithoutExtracting(GameTestHelper test) {
        Fixture fixture = new Fixture(test);
        var ordinary = new ItemStack(RSItems.PATTERN.get());
        PatternItem.setToCurrentVersion(ordinary);
        PatternItem.setExact(ordinary, true);
        PatternItem.setInputSlot(ordinary, 0, new ItemStack(Items.OAK_LOG));
        fixture.install(0, ordinary);

        ItemStack iron = new ItemStack(Items.IRON_INGOT);
        iron.setTag(new CompoundTag());
        FluidStack water = new FluidStack(Fluids.WATER, 50);
        var processing = processing(new ItemStack(Items.GOLD_INGOT),
                new ItemStack(Items.OAK_PLANKS, 2), iron);
        PatternItem.setFluidInputSlot(processing, 0, water);
        fixture.install(1, processing);
        var secondProcessing = processing(new ItemStack(Items.COPPER_INGOT),
                new ItemStack(Items.OAK_PLANKS, 2), iron);
        PatternItem.setFluidInputSlot(secondProcessing, 0, water);
        fixture.install(2, secondProcessing);

        test.runAfterDelay(60, () -> {
            INetwork network = fixture.network();
            ItemStack log = new ItemStack(Items.OAK_LOG);
            test.assertTrue(network.insertItem(log.copy(), 1, Action.PERFORM).isEmpty(), "隔离测试原木未预置");
            test.assertTrue(network.insertItem(iron.copy(), 2, Action.PERFORM).isEmpty(), "隔离测试带空标签原料未预置");
            test.assertTrue(network.insertFluid(water.copy(), 100, Action.PERFORM).isEmpty(), "隔离测试流体未预置");
            var session = fixture.session(network);
            var itemCache = network.getItemStorageCache();
            var plainIron = new ItemStack(Items.IRON_INGOT);
            long normalizedStamp = session.patternVersion(fixture.player);
            test.assertTrue(normalizedStamp > 0, "原生样板查询权限或代次不可用");
            // RSI 已有 Network.insertItem 会把空标签压平。此处正向保留真实原生失败，而不改生产规范。
            test.assertTrue(itemCache.getList().getCount(iron, IComparer.COMPARE_NBT) == 0
                            && itemCache.getList().getCount(plainIron, IComparer.COMPARE_NBT) == 2,
                    "普通入网入口的既有空标签规范化前提不成立");
            var normalizedMissing = session.previewPattern(fixture.player, new ItemStack(Items.GOLD_INGOT), 2, normalizedStamp);
            test.assertTrue(normalizedMissing.status() == NativePatternPreview.Status.MISSING
                            && normalizedMissing.rows().stream().anyMatch(row -> row.resourceId().toString().equals("minecraft:iron_ingot")
                                    && row.missing() && row.variant().equals("{}")),
                    "压平为空标签以外身份后仍不能冒充原生样板所需原料");
            // 隔离测试中直接预置实际原生1K盘的另一精确变体，再走原生缓存重建；并非伪造缓存或修改生产库存规则。
            test.assertTrue(itemCache.getStorages().size() == 1, "空标签隔离测试必须使用唯一原生物品盘");
            test.assertTrue(itemCache.getStorages().get(0).insert(iron.copy(), 2, Action.PERFORM).isEmpty(),
                    "测试原生盘未保存空标签物料");
            itemCache.invalidate(InvalidateCause.UNKNOWN);
            test.assertTrue(itemCache.getList().getCount(iron, IComparer.COMPARE_NBT) == 2
                            && itemCache.getList().getCount(plainIron, IComparer.COMPARE_NBT) == 2,
                    "原生盘重建后两种真正目标未保持独立");
            long stamp = session.patternVersion(fixture.player);
            test.assertTrue(stamp > 0 && stamp != normalizedStamp, "原生缓存重建必须提升代次");

            var result = session.previewPattern(fixture.player, new ItemStack(Items.GOLD_INGOT), 2, stamp);
            var manager = network.getCraftingManager();
            var nativeRoot = manager.getPattern(new ItemStack(Items.GOLD_INGOT));
            var nativePlanks = manager.getPattern(new ItemStack(Items.OAK_PLANKS));
            test.assertTrue(result.status() == NativePatternPreview.Status.OK,
                    "混合链原生预览未成功: " + result.status() + " rows=" + result.rows()
                            + " rootInputs=" + (nativeRoot == null ? "absent" : nativeRoot.getInputs().stream()
                                    .flatMap(List::stream).map(s -> s.getItem() + ":" + s.getCount() + " tag=" + s.getTag()).toList())
                            + " rootFluid=" + (nativeRoot == null ? "absent" : nativeRoot.getFluidInputs())
                            + " planksPattern=" + (nativePlanks == null ? "absent" : nativePlanks.getInputs().stream()
                                    .flatMap(List::stream).map(s -> s.getItem() + ":" + s.getCount() + " tag=" + s.getTag()).toList())
                            + " logCount=" + network.getItemStorageCache().getList().getCount(log, IComparer.COMPARE_NBT)
                            + " emptyIronCount=" + network.getItemStorageCache().getList().getCount(iron, IComparer.COMPARE_NBT)
                            + " plainIronCount=" + network.getItemStorageCache().getList().getCount(new ItemStack(Items.IRON_INGOT), IComparer.COMPARE_NBT)
                            + " waterCount=" + network.getFluidStorageCache().getList().getCount(water, IComparer.COMPARE_NBT));
            var expected = Map.of(FrozenKey.item(log), 1L, FrozenKey.item(iron), 2L, FrozenKey.fluid(water), 100L);
            test.assertTrue(result.externalVerified(), "真实 Forge 未获得精确初始外料 accessor");
            test.assertTrue(expected.equals(result.external()), "原生外部账不是原木1、空标签铁锭2、水100");
            test.assertTrue(result.rows().stream().anyMatch(row -> row.fluid() && row.available() == 100),
                    "真实流体原生展示未保留");
            test.assertTrue(result.rows().stream().anyMatch(row -> !row.fluid() && row.resourceId().toString().equals("minecraft:gold_ingot")),
                    "根产物原生展示未保留");

            // 验证 Forge 已加载原始 accessor，且 native task 尚未登记。
            var nativeResult = network.getCraftingManager().create(new ItemStack(Items.GOLD_INGOT), 2);
            test.assertTrue(nativeResult.isOk() && nativeResult.getTask() instanceof CraftingTask,
                    "标准 v6 task 未创建");
            var access = (PatternTaskAccessor) nativeResult.getTask();
            test.assertTrue(access.rsi$getToExtractInitial().getStacks().stream().anyMatch(entry ->
                    entry.getStack().getItem() == Items.IRON_INGOT && entry.getStack().getTag() != null
                            && entry.getStack().getTag().isEmpty()), "accessor 原始空标签被丢失");
            test.assertTrue(access.rsi$getToExtractInitialFluids().getCount(water, IComparer.COMPARE_NBT) == 100,
                    "accessor 原始流体数量不正确");
            test.assertTrue(network.getCraftingManager().getTask(nativeResult.getTask().getId()) == null,
                    "只读 task 被意外登记");

            test.assertTrue(expected.equals(session.readPatternStock(fixture.player, expected.keySet(), stamp)),
                    "当前精确库存下界不正确");
            test.assertTrue(expected.equals(session.simulatePatternStock(fixture.player, expected, stamp)),
                    "联合精确可提量模拟不正确");
            // 两个不同最终目标分别预览都足料，但原网无法同时满足两个子订单。
            var other = session.previewPattern(fixture.player, new ItemStack(Items.COPPER_INGOT), 2, stamp);
            test.assertTrue(other.status() == NativePatternPreview.Status.OK && other.externalVerified()
                            && other.external().equals(expected), "第二个真实原生子单应各自足料");
            var patternStamp = new PatternStamp(session.reference(), fixture.player.getUUID(),
                    PatternStamp.Mode.AUTHORIZED, stamp, 0);
            var initial = new PatternInitialUse(patternStamp, new MaterialSourceSelection(false, true, false),
                    Map.of(), PatternInitialUse.Detail.NONE);
            var combined = PatternBatchStock.verify(initial, List.of(result, other),
                    keys -> session.readPatternStock(fixture.player, keys, stamp),
                    ignored -> { throw new AssertionError("纯原生子单不可查询随身货物"); },
                    required -> session.simulatePatternStock(fixture.player, required, stamp));
            test.assertTrue(combined.status() == PatternBatchStock.Status.CONFLICT
                            && combined.deficits().equals(expected), "独立成功的两份原生订单应报告联合真实短缺");

            // 两个不同原始 NBT 的物品拥有相同原生展示哈希；实际物料查询、部分模拟不得串账。
            var aa = new ItemStack(Items.REDSTONE);
            aa.getOrCreateTag().putInt("Aa", 1);
            var bb = new ItemStack(Items.REDSTONE);
            bb.getOrCreateTag().putInt("BB", 1);
            test.assertTrue(API.instance().getItemStackHashCode(aa) == API.instance().getItemStackHashCode(bb)
                            && !ItemStack.isSameItemSameTags(aa, bb), "同哈希不同精确NBT测试前提不成立");
            test.assertTrue(network.insertItem(aa.copy(), 4, Action.PERFORM).isEmpty(), "同哈希第一测试原料未预置");
            test.assertTrue(network.insertItem(bb.copy(), 7, Action.PERFORM).isEmpty(), "同哈希第二测试原料未预置");
            var rawStocks = Map.of(FrozenKey.item(aa), 4L, FrozenKey.item(bb), 7L);
            test.assertTrue(rawStocks.equals(session.readPatternStock(fixture.player, rawStocks.keySet(), stamp)),
                    "真实网络同哈希不同NBT库存被错误合并");
            var partial = session.simulatePatternStock(fixture.player,
                    Map.of(FrozenKey.item(aa), 5L, FrozenKey.item(bb), 6L), stamp);
            test.assertTrue(Map.of(FrozenKey.item(aa), 4L, FrozenKey.item(bb), 6L).equals(partial),
                    "真实部分模拟或同哈希精确识别错误");
            test.assertTrue(rawStocks.equals(session.readPatternStock(fixture.player, rawStocks.keySet(), stamp)),
                    "原生部分模拟改变真实精确库存");
            var missing = session.previewPattern(fixture.player, new ItemStack(Items.GOLD_INGOT), 3, stamp);
            test.assertTrue(missing.status() == NativePatternPreview.Status.MISSING && !missing.externalVerified()
                            && missing.rows().stream().anyMatch(NativePatternPreview.Row::missing),
                    "缺料不能获得可核算原生任务或真实缺料标志丢失");
            test.assertTrue(expected.equals(session.readPatternStock(fixture.player, expected.keySet(), stamp)),
                    "原生预览/模拟改变了隔离测试库存");
            test.assertTrue(itemCache.getList().getCount(plainIron, IComparer.COMPARE_NBT) == 2,
                    "原生预览不能消耗无关无标签铁锭");
            test.assertTrue(network.getCraftingManager().getTasks().isEmpty(), "预览或模拟启动了真实任务");
            test.succeed();
        });
    }

    @GameTest(template = "infinite_water", timeoutTicks = 200)
    public static void nativeRecursiveErrorsAndPositiveIntegerWrapNeverStartOrders(GameTestHelper test) {
        Fixture fixture = new Fixture(test);
        fixture.install(0, processing(new ItemStack(Items.COBBLESTONE), new ItemStack(Items.STONE)));
        fixture.install(1, processing(new ItemStack(Items.STONE), new ItemStack(Items.COBBLESTONE)));
        fixture.install(2, processing(new ItemStack(Items.DIAMOND), new ItemStack(Items.COAL, 32)));
        fixture.install(3, processing(new ItemStack(Items.EMERALD), new ItemStack(Items.DIAMOND)));
        test.runAfterDelay(60, () -> {
            INetwork network = fixture.network();
            ItemStack coal = new ItemStack(Items.COAL);
            test.assertTrue(network.insertItem(coal.copy(), 32, Action.PERFORM).isEmpty(), "隔离测试煤炭未预置");
            var session = fixture.session(network);
            long stamp = session.patternVersion(fixture.player);
            test.assertTrue(stamp > 0, "原生样板代次不可用");
            var recursive = session.previewPattern(fixture.player, new ItemStack(Items.COBBLESTONE), 1, stamp);
            test.assertTrue(recursive.status() == NativePatternPreview.Status.RECURSIVE && !recursive.externalVerified(),
                    "原生循环状态未保留: " + recursive.status());
            var absent = session.previewPattern(fixture.player, new ItemStack(Items.QUARTZ), 1, stamp);
            test.assertTrue(absent.status() == NativePatternPreview.Status.NO_PATTERN, "无样板状态未保留");

            var overflow = session.previewPattern(fixture.player, new ItemStack(Items.DIAMOND), 134_217_729L, stamp);
            test.assertTrue(overflow.status() == NativePatternPreview.Status.UNSAFE_QUANTITY,
                    "原生 32 × 134217729 的正数回绕未被拒绝");
            // 根只需每批1钻石，根数量安全；原生内部煤炭×32仍会正数回绕。
            var hidden = session.previewPattern(fixture.player, new ItemStack(Items.EMERALD), 134_217_729L, stamp);
            test.assertTrue(hidden.status() == NativePatternPreview.Status.OK && !hidden.externalVerified(),
                    "原生内层正数回绕必须使OK的精确外料无法核准: " + hidden.status());
            var outside = session.previewPattern(fixture.player, new ItemStack(Items.DIAMOND), Integer.MAX_VALUE + 1L, stamp);
            test.assertTrue(outside.status() == NativePatternPreview.Status.UNSAFE_QUANTITY, "外层 int 边界未被拒绝");
            test.assertTrue(session.simulatePatternStock(fixture.player,
                    Map.of(FrozenKey.item(coal), Integer.MAX_VALUE + 1L), stamp) == null,
                    "超 int 的联合用量不能反复模拟分段");
            test.assertTrue(session.readPatternStock(fixture.player, Set.of(FrozenKey.item(coal)), stamp)
                            .equals(Map.of(FrozenKey.item(coal), 32L)), "拒绝操作仍应保留全部物料");
            test.assertTrue(network.getCraftingManager().getTasks().isEmpty(), "只读负例启动了真实任务");
            test.succeed();
        });
    }

    private static ItemStack processing(ItemStack output, ItemStack... inputs) {
        ItemStack pattern = new ItemStack(RSItems.PATTERN.get());
        PatternItem.setToCurrentVersion(pattern);
        PatternItem.setProcessing(pattern, true);
        PatternItem.setExact(pattern, true);
        for (int i = 0; i < inputs.length; i++) PatternItem.setInputSlot(pattern, i, inputs[i]);
        PatternItem.setOutputSlot(pattern, 0, output);
        return pattern;
    }

    private static final class Fixture {
        private final GameTestHelper test;
        private final ControllerBlockEntity controller;
        private final DiskDriveBlockEntity drive;
        private final CrafterBlockEntity crafter;
        private final FakePlayer player;

        Fixture(GameTestHelper test) {
            this.test = test;
            BlockPos controllerPos = new BlockPos(1, 1, 1);
            BlockPos drivePos = new BlockPos(2, 1, 1);
            BlockPos crafterPos = new BlockPos(3, 1, 1);
            test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
            test.setBlock(drivePos, RSBlocks.DISK_DRIVE.get());
            test.setBlock(crafterPos, RSBlocks.CRAFTER.get(DyeColor.WHITE).get());
            controller = (ControllerBlockEntity) test.getBlockEntity(controllerPos);
            drive = (DiskDriveBlockEntity) test.getBlockEntity(drivePos);
            crafter = (CrafterBlockEntity) test.getBlockEntity(crafterPos);
            player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSIPreviewStage2"));
            var itemDisk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
            ItemStack itemStack = new ItemStack(itemDisk);
            itemDisk.inventoryTick(itemStack, test.getLevel(), player, 0, false);
            test.assertTrue(drive.getNode().getDisks().insertItem(0, itemStack, false).isEmpty(), "测试物品盘未装入");
            var fluidDisk = RSItems.FLUID_STORAGE_DISKS.get(FluidStorageType.SIXTY_FOUR_K).get();
            ItemStack fluidStack = new ItemStack(fluidDisk);
            fluidDisk.inventoryTick(fluidStack, test.getLevel(), player, 1, false);
            test.assertTrue(drive.getNode().getDisks().insertItem(1, fluidStack, false).isEmpty(), "测试流体盘未装入");
        }

        void install(int index, ItemStack pattern) {
            test.assertTrue(crafter.getNode().getPatternInventory().insertItem(index, pattern, false).isEmpty(),
                    "测试样板未装入");
        }

        INetwork network() {
            INetwork network = controller.getNetwork();
            test.assertTrue(network.canRun() && drive.getNode().getNetwork() == network
                    && crafter.getNode().getNetwork() == network, "测试网络未连接");
            return network;
        }

        RefinedStorageSession session(INetwork network) {
            return (RefinedStorageSession) new RefinedStorageBackend().openSession(network);
        }
    }
}