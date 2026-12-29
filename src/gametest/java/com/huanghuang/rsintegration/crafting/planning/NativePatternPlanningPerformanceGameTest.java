package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.feature.pattern.PatternDependencyBoundaries;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageBackend;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.CrafterBlockEntity;
import com.refinedmods.refinedstorage.item.PatternItem;
import com.sun.management.ThreadMXBean;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 真实服务器线程/原版 RS manager，小样板未命中受控配对。与阶段1同一 8×6 普通子树、
 * 单精确目标查询域（U=1）；不是整个预览、库存快照、网络发送或实际制作计时。
 * 仅在专用 GameTest 世界运行，严禁创建、启动任何任务。
 */
@GameTestHolder("rs_integration_pattern_stage4_perf")
@PrefixGameTestTemplate(false)
public final class NativePatternPlanningPerformanceGameTest {
    private static final int PAIRS = 5;
    private static final int WARM = 16;
    private static final int SAMPLES = 31;
    private static final int PER_TICK = 8;
    private static final String[] MODES = {"A", "A2", "B", "C0", "Cmiss"};
    private static volatile PureRecipePlanner.Result sink;

    @GameTest(template = "infinite_water", timeoutTicks = 1600)
    public static void smallNoMatchOnActualServerThread(GameTestHelper test) {
        var occupied = new BlockPos(1, 1, 1);
        var crafterPos = new BlockPos(2, 1, 1);
        var empty = new BlockPos(4, 1, 1);
        test.setBlock(occupied, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        test.setBlock(crafterPos, RSBlocks.CRAFTER.get(DyeColor.WHITE).get());
        test.setBlock(empty, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        var nonemptyController = (ControllerBlockEntity) test.getBlockEntity(occupied);
        var emptyController = (ControllerBlockEntity) test.getBlockEntity(empty);
        var crafter = (CrafterBlockEntity) test.getBlockEntity(crafterPos);
        var sample = new ItemStack(RSItems.PATTERN.get());
        PatternItem.setToCurrentVersion(sample);
        PatternItem.setExact(sample, true);
        for (int slot : new int[]{0, 1, 3, 4}) {
            PatternItem.setInputSlot(sample, slot, new ItemStack(Items.SAND));
        }
        test.assertTrue(crafter.getNode().getPatternInventory().insertItem(0, sample, false).isEmpty(),
                "真实无关样板需成功装入 crafter");
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSIPatternPerf"));
        test.startSequence().thenIdle(80).thenWaitUntil(() -> {
            INetwork nonempty = nonemptyController.getNetwork();
            INetwork emptyNetwork = emptyController.getNetwork();
            test.assertTrue(nonempty != emptyNetwork && nonempty.canRun() && emptyNetwork.canRun()
                            && crafter.getNode().getNetwork() == nonempty
                            && nonempty.getCraftingManager().getPatterns().size() == 1
                            && emptyNetwork.getCraftingManager().getPatterns().isEmpty()
                            && nonempty.getCraftingManager().getPattern(new ItemStack(Items.SANDSTONE)) != null,
                    "两个实际独立 RS 网络及空/非空目录须就绪");
        }).thenExecute(() -> new Benchmark(test, player, emptyController.getNetwork(), nonemptyController.getNetwork()).nextTick());
        // 成功由 Benchmark 各配对块完成后触发；该 sequence 不额外提前 thenSucceed。
    }

    private record Fixture(ImmutableRecipeGraph graph, RecipeNode root, MaterialRef target,
                           Map<MaterialRef, Long> stock) {}
    private static ResourceLocation id(String name) {
        return ResourceLocation.fromNamespaceAndPath("rsi_pattern_perf", name);
    }
    private static MaterialRef material(String name) { return new MaterialRef(id(name), ""); }
    private static IngredientRef input(MaterialRef material) {
        return new IngredientRef(List.of(material), 1, NbtMatchMode.EXACT);
    }

    private static Fixture fixture() {
        var root = material("root");
        var raw = material("raw");
        // 实际注册的有标签铁锭；非空目录只有无关砂岩样板。
        var exact = new MaterialRef(ResourceLocation.fromNamespaceAndPath("minecraft", "iron_ingot"), "{probe:1}");
        var byOutput = new LinkedHashMap<MaterialRef, List<RecipeNode>>();
        var previous = raw;
        for (int i = 0; i < 6; i++) {
            var next = i == 5 ? exact : material("chain_" + i);
            byOutput.put(next, List.of(new RecipeNode(next.itemId(), next, 1, List.of(input(previous)))));
            previous = next;
        }
        var ends = new ArrayList<IngredientRef>();
        for (int i = 0; i < 8; i++) {
            var next = material("branch_" + i);
            byOutput.put(next, List.of(new RecipeNode(next.itemId(), next, 1, List.of(input(exact)))));
            ends.add(input(next));
        }
        var recipe = new RecipeNode(root.itemId(), root, 1, ends);
        byOutput.put(root, List.of(recipe));
        return new Fixture(new ImmutableRecipeGraph(byOutput), recipe, exact, Map.of(raw, 8L));
    }

    private static final class Benchmark {
        private final GameTestHelper test;
        private final FakePlayer player;
        private final INetwork emptyNetwork;
        private final INetwork nonemptyNetwork;
        private final StorageSession emptySession;
        private final StorageSession nonemptySession;
        private final Fixture f = fixture();
        private final PublishedProjectionStore.CompiledIndexes indexes = PublishedProjectionStore.build(f.graph());
        private final PlanningPreferences preferences = PlanningPreferences.empty();
        private final ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        private final long threadId = Thread.currentThread().getId();
        private final long[] captureNanos = new long[SAMPLES];
        private final long[] solverNanos = new long[SAMPLES];
        private final long[] captureBytes = new long[SAMPLES];
        private final long[] solverBytes = new long[SAMPLES];
        private final long[] requestNanos = new long[SAMPLES];
        private final long[] requestBytes = new long[SAMPLES];
        private int pair;
        private int modeOffset;
        private int sample = -WARM - 1;
        private PureRecipePlanner.Result expected;

        Benchmark(GameTestHelper test, FakePlayer player, INetwork emptyNetwork, INetwork nonemptyNetwork) {
            this.test = test;
            this.player = player;
            this.emptyNetwork = emptyNetwork;
            this.nonemptyNetwork = nonemptyNetwork;
            var adapter = new RefinedStorageBackend();
            this.emptySession = adapter.openSession(emptyNetwork);
            this.nonemptySession = adapter.openSession(nonemptyNetwork);
            test.assertTrue(bean.isThreadAllocatedMemorySupported(), "JVM须支持线程分配计数");
            ItemStack target = new ItemStack(Items.IRON_INGOT);
            target.getOrCreateTag().putInt("probe", 1);
            test.assertTrue(nonemptyNetwork.getCraftingManager().getPattern(target) == null,
                    "实际非空目录的精确目标必须未命中");
            test.assertTrue(emptyNetwork.getCraftingManager().getTasks().isEmpty()
                            && nonemptyNetwork.getCraftingManager().getTasks().isEmpty(),
                    "计时前不得存在任务");
        }

        void nextTick() {
            test.assertTrue(player.server.isSameThread() && Thread.currentThread().getId() == threadId,
                    "必须使用同一真实服务端线程");
            // 每个块轮换起点，避免固定条件总是遭遇最冷的 JVM；A/A2为相同旧入口噪声对照。
            int mode = (pair + (pair % 2 == 0 ? modeOffset : MODES.length - 1 - modeOffset)) % MODES.length;
            boolean priorConfig = RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.get();
            boolean priorAllocation = bean.isThreadAllocatedMemoryEnabled();
            var priorIndexes = PublishedProjectionStore.current();
            try {
                if (!priorAllocation) bean.setThreadAllocatedMemoryEnabled(true);
                setEnabled(mode >= 3);
                PublishedProjectionStore.publish(indexes);
                for (int i = 0; i < PER_TICK && sample < SAMPLES; i++) measure(mode, sample++);
            } finally {
                // 测试合成图不进入其他真实请求；每次试验分片结束即恢复全局发布引用与配置。
                if (priorIndexes == null) PublishedProjectionStore.clear();
                else PublishedProjectionStore.publish(priorIndexes);
                setEnabled(priorConfig);
                if (!priorAllocation) bean.setThreadAllocatedMemoryEnabled(false);
            }
            if (sample == SAMPLES) {
                print(mode);
                sample = -WARM - 1;
                if (++modeOffset == MODES.length) {
                    modeOffset = 0;
                    pair++;
                }
            }
            if (pair == PAIRS) {
                test.assertTrue(emptyNetwork.getCraftingManager().getTasks().isEmpty()
                                && nonemptyNetwork.getCraftingManager().getTasks().isEmpty()
                                && emptyNetwork.getCraftingManager().getPatterns().isEmpty()
                                && nonemptyNetwork.getCraftingManager().getPatterns().size() == 1,
                        "只读配对试验不得产生真实任务或改变样板");
                RsiCore.LOGGER.info("PATTERN_STAGE4_PERF_DONE pairs={} samples={} fakeDriver=false P0=0 Pmiss=1 U=1",
                        PAIRS, SAMPLES);
                test.succeed();
            } else test.runAfterDelay(1, this::nextTick);
        }

        private static void setEnabled(boolean enabled) {
            if (RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.get() != enabled) {
                RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.set(enabled);
                PatternRequest.configChanged();
            }
        }

        private void measure(int mode, int index) {
            int[] producerCallbacks = {0};
            int[] targetVisits = {0};
            long startBytes = bean.getThreadAllocatedBytes(threadId);
            long started = System.nanoTime();
            PatternDependencyBoundaries boundaries = null;
            // B完全模拟真实AppService关闭短路；A/A2为同二进制无新分支的旧投影入口。
            if (mode >= 2 && PatternRequest.enabled()) {
                var request = PatternRequest.open(player, mode == 3 ? emptySession : nonemptySession);
                if (request.stamp().mode() != PatternStamp.Mode.AUTHORIZED) throw new IllegalStateException("实际原网权限未知");
                boolean empty = request.isKnownEmpty();
                if (empty != (mode == 3)) throw new IllegalStateException("实际空目录证明不符");
                if (!empty) boundaries = new PatternDependencyBoundaries(request, Map.of(), preferences, Map.of(), id -> Map.of());
            }
            var scoped = boundaries;
            RecipeDependencyCapture.BoundaryResolver resolver = scoped == null ? null
                    : new RecipeDependencyCapture.BoundaryResolver() {
                @Override public void beginSlice() { scoped.beginSlice(); }
                @Override public void endSlice() { scoped.endSlice(); }
                @Override public PatternBoundary resolve(
                        RecipeNode consumer, int port, IngredientRef input) {
                    // 与阶段1固定 U=1 对照一致：合成夹具的其他材料不属于本次精确目标域。
                    if (input.alternatives().size() != 1 || !input.alternatives().get(0).equals(f.target())) return null;
                    targetVisits[0]++;
                    return scoped.resolve(consumer, port, input);
                }
            };
            var captured = ImmutableRecipeGraphProjector.captureRequestDependencies(f.graph(), f.root().recipeId(),
                    id -> { producerCallbacks[0]++; return List.of(); }, resolver);
            var reduced = ImmutableRecipeGraphProjector.restrictToDependencies(captured, f.root().recipeId());
            var root = reduced.recipesById().get(f.root().recipeId());
            long capturedAt = System.nanoTime();
            long afterCaptureBytes = bean.getThreadAllocatedBytes(threadId);
            var result = PureRecipePlanner.resolveConfigured(reduced, f.stock(), root.inputs(),
                    8192, 65536, 2048, Long.MAX_VALUE, Map.of(), preferences);
            long completedAt = System.nanoTime();
            long completedBytes = bean.getThreadAllocatedBytes(threadId);
            sink = result;
            // 断言与日志在计时外；不以耗时比较替代行为差分。
            test.assertTrue(!captured.hasPatternBoundaries() && !reduced.hasPatternBoundaries()
                            && result.feasible() && result.steps().size() == 56 && result.missing().isEmpty(),
                    "无样板/不相关样板须保留56步普通规划结果");
            if (expected == null) expected = result;
            test.assertTrue(expected.steps().equals(result.steps()) && expected.missing().equals(result.missing())
                            && expected.remaining().equals(result.remaining()) && expected.materialFlow().equals(result.materialFlow()),
                    "普通顺序、实物账、缺口和材料流必须与旧入口严格一致");
            test.assertTrue(targetVisits[0] == (mode == 4 ? 8 : 0), "重复目标的消费端数量必须一致");
            if (index == -WARM - 1) {
                RsiCore.LOGGER.info("PATTERN_STAGE4_FIRST pair={} mode={} capture_ns={} solve_ns={} capture_bytes={} solve_bytes={} producer_callbacks={} exact_edge_visits={} identity_graph={}",
                        pair, MODES[mode], capturedAt - started, completedAt - capturedAt,
                        afterCaptureBytes - startBytes, completedBytes - afterCaptureBytes, producerCallbacks[0], targetVisits[0], captured == f.graph());
            }
            if (index < 0) return;
            captureNanos[index] = capturedAt - started;
            solverNanos[index] = completedAt - capturedAt;
            requestNanos[index] = completedAt - started;
            captureBytes[index] = afterCaptureBytes - startBytes;
            solverBytes[index] = completedBytes - afterCaptureBytes;
            requestBytes[index] = completedBytes - startBytes;
        }

        private void print(int mode) {
            RsiCore.LOGGER.info("PATTERN_STAGE4_RAW pair={} mode={} request_ns={} request_bytes={} capture_ns={} capture_bytes={} solve_ns={} solve_bytes={}",
                    pair, MODES[mode], Arrays.toString(requestNanos), Arrays.toString(requestBytes),
                    Arrays.toString(captureNanos), Arrays.toString(captureBytes), Arrays.toString(solverNanos), Arrays.toString(solverBytes));
            RsiCore.LOGGER.info("PATTERN_STAGE4_PAIRED pair={} mode={} p50_ns={} p95_ns={} allocation50={} capture50_ns={} capture50_bytes={} solver50_ns={} solver50_bytes={}",
                    pair, MODES[mode], pct(requestNanos, .50), pct(requestNanos, .95), pct(requestBytes, .50),
                    pct(captureNanos, .50), pct(captureBytes, .50), pct(solverNanos, .50), pct(solverBytes, .50));
        }

        private static long pct(long[] samples, double fraction) {
            var copy = samples.clone();
            Arrays.sort(copy);
            return copy[(int) Math.ceil(fraction * copy.length) - 1];
        }
    }
}
