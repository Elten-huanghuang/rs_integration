package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.sun.management.ThreadMXBean;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 测量计划材料表在库存更新时的重建成本。
 *
 * <p>场景使用真实 {@link PlanMaterialTable#update(PlanResponse, PlanTreeNode)} 与
 * {@link PlanMaterialTable#updateInventory}，以及真实物品/NBT，只替换渲染相关依赖；
 * {@code full-cold} 测量冷重建，{@code craft-nbt} 改动两层生产链末端的叶原料以触发真实
 * {@code missingChild} 传播与生产卡片重排。测量范围不包含求解、网络、界面绘制与字体排版。</p>
 */
public final class PlanMaterialUpdateProbe extends BootstrapTest {
    private static final int WARMUP_FULL = 30;
    private static final int WARMUP_TRANSITION = 40;
    private static final int WARMUP_INCREMENTAL = 3_000;
    private static final int SAMPLES = 21;
    private static final int FULL_UPDATES_PER_SAMPLE = 3;
    private static final int TRANSITION_UPDATES_PER_SAMPLE = 5;
    private static final int INCREMENTAL_UPDATES_PER_SAMPLE = 50;
    private static final int NBT_FIELDS = 8;
    private static final PlanResponse.Availability STOCK_ONE =
            new PlanResponse.Availability(1L, 1L, 0L);
    private static final PlanResponse.Availability STOCK_TWO =
            new PlanResponse.Availability(1L, 2L, 0L);
    private static final PlanResponse.Availability MISSING_ONE =
            new PlanResponse.Availability(1L, 0L, 1L);
    private static final int[] TOUCH_CHANGES = {1, 16, 64};
    private static final int[] TRANSITION_CHANGES = {1, 16};
    private static volatile long blackhole;

    private record Scenario(String name, int materials, boolean nbt, boolean craft) {}

    private record Measurement(String path, int updatesPerSample, int changed,
                               long medianNs, long medianAlloc) {}

    private static final class Fixture {
        final PlanResponse plan;
        final PlanTreeNode root;
        final List<IngredientKey> changeKeys;
        final Map<IngredientKey, List<PlanTreeNode>> nodesByKey;

        Fixture(PlanResponse plan, PlanTreeNode root, List<IngredientKey> changeKeys,
                Map<IngredientKey, List<PlanTreeNode>> nodesByKey) {
            this.plan = plan;
            this.root = root;
            this.changeKeys = changeKeys;
            this.nodesByKey = nodesByKey;
        }
    }

    private PlanMaterialUpdateProbe() {}

    public static void main(String[] args) throws Exception {
        bootstrapMinecraft();
        Path output = Path.of(args.length == 0
                ? "build/benchmark/plan-material/plan-material-update.csv" : args[0]);
        Files.createDirectories(output.toAbsolutePath().getParent());
        List<Scenario> scenarios = List.of(
                new Scenario("stock-plain", 256, false, false),
                new Scenario("stock-nbt", 256, true, false),
                new Scenario("stock-nbt", 1_024, true, false),
                new Scenario("stock-nbt", 4_096, true, false),
                new Scenario("craft-nbt", 1_024, true, true));
        String header = "scenario,materials,samples,updates_per_sample,path,changed,"
                + "median_ns,median_alloc_bytes,ns_per_material";
        System.out.println(header);
        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(output, StandardCharsets.UTF_8))) {
            csv.println(header);
            for (Scenario scenario : scenarios) {
                writeRow(csv, scenario, measureFullCold(scenario));
                for (int changed : TOUCH_CHANGES) {
                    if (changed > scenario.materials()) continue;
                    writeRow(csv, scenario, measureIncremental(scenario, changed, false));
                }
                for (int changed : TRANSITION_CHANGES) {
                    if (changed > scenario.materials()) continue;
                    writeRow(csv, scenario, measureIncremental(scenario, changed, true));
                }
            }
        }
        if (blackhole == Long.MIN_VALUE) System.err.println(blackhole);
    }

    private static Measurement measureFullCold(Scenario scenario) {
        Fixture fixture = fixture(scenario);
        PlanMaterialTable table = table(scenario.craft());
        for (int i = 0; i < WARMUP_FULL; i++) {
            table.update(fixture.plan, fixture.root);
            consume(table);
        }
        long[] times = new long[SAMPLES];
        long[] allocations = new long[SAMPLES];
        for (int sample = 0; sample < SAMPLES; sample++) {
            long elapsed = 0L;
            long allocated = 0L;
            for (int i = 0; i < FULL_UPDATES_PER_SAMPLE; i++) {
                long allocBefore = allocatedBytes();
                long started = System.nanoTime();
                table.update(fixture.plan, fixture.root);
                elapsed += System.nanoTime() - started;
                allocated += Math.max(0L, allocatedBytes() - allocBefore);
                consume(table);
            }
            times[sample] = elapsed / FULL_UPDATES_PER_SAMPLE;
            allocations[sample] = allocated / FULL_UPDATES_PER_SAMPLE;
        }
        return summarize(allocations, times, "full-cold", FULL_UPDATES_PER_SAMPLE, 0);
    }

    private static Measurement measureIncremental(Scenario scenario, int changedCount,
                                                  boolean transition) {
        Fixture fixture = fixture(scenario);
        PlanMaterialTable table = table(scenario.craft());
        // 建立完整索引与名称缓存，之后的库存更新只走增量入口。
        table.update(fixture.plan, fixture.root);
        List<IngredientKey> changed = fixture.changeKeys.subList(0,
                Math.min(changedCount, fixture.changeKeys.size()));
        int warmup = transition ? WARMUP_TRANSITION : WARMUP_INCREMENTAL;
        int updatesPerSample = transition ? TRANSITION_UPDATES_PER_SAMPLE : INCREMENTAL_UPDATES_PER_SAMPLE;
        boolean alternate = false;
        for (int i = 0; i < warmup; i++) {
            setAvailability(fixture, changed, alternate, transition);
            alternate = !alternate;
            table.updateInventory(fixture.plan, fixture.root, changed);
            consume(table);
        }
        long[] times = new long[SAMPLES];
        long[] allocations = new long[SAMPLES];
        for (int sample = 0; sample < SAMPLES; sample++) {
            long elapsed = 0L;
            long allocated = 0L;
            for (int i = 0; i < updatesPerSample; i++) {
                setAvailability(fixture, changed, alternate, transition);
                alternate = !alternate;
                long allocBefore = allocatedBytes();
                long started = System.nanoTime();
                table.updateInventory(fixture.plan, fixture.root, changed);
                elapsed += System.nanoTime() - started;
                allocated += Math.max(0L, allocatedBytes() - allocBefore);
                consume(table);
            }
            times[sample] = elapsed / updatesPerSample;
            allocations[sample] = allocated / updatesPerSample;
        }
        return summarize(allocations, times,
                transition ? "incremental-transition" : "incremental", updatesPerSample, changed.size());
    }

    private static void consume(PlanMaterialTable table) {
        PlanMaterialTableModel model = table.model();
        blackhole += model.missing().size() + model.craft().size() + model.stock().size();
    }

    private static Measurement summarize(long[] allocations, long[] times, String path,
                                         int updatesPerSample, int changed) {
        Arrays.sort(times);
        Arrays.sort(allocations);
        return new Measurement(path, updatesPerSample, changed,
                times[SAMPLES / 2], allocations[SAMPLES / 2]);
    }

    private static void writeRow(PrintWriter csv, Scenario scenario, Measurement measurement) {
        String line = String.format(Locale.ROOT, "%s,%d,%d,%d,%s,%d,%d,%d,%.1f",
                scenario.name(), scenario.materials(), SAMPLES, measurement.updatesPerSample(),
                measurement.path(), measurement.changed(), measurement.medianNs(),
                measurement.medianAlloc(), (double) measurement.medianNs() / scenario.materials());
        System.out.println(line);
        csv.println(line);
    }

    private static void setAvailability(Fixture fixture, List<IngredientKey> keys,
                                        boolean alternate, boolean transition) {
        PlanResponse.Availability value;
        if (transition) value = alternate ? MISSING_ONE : STOCK_ONE;
        else value = alternate ? STOCK_TWO : STOCK_ONE;
        for (IngredientKey key : keys) {
            fixture.plan.materials().put(key, value);
            for (PlanTreeNode node : fixture.nodesByKey.getOrDefault(key, List.of())) {
                node.available = value.available();
                node.needed = value.needed();
                node.missingCount = value.missingCount();
            }
        }
    }

    private static PlanMaterialTable table(boolean craft) {
        PlanMaterialTable table = new PlanMaterialTable(null, key -> { }, (stack, amount) -> { }, () -> { });
        if (craft) {
            RecipePreviewRenderer preview = mock(RecipePreviewRenderer.class);
            when(preview.workstationName(any()))
                    .thenReturn(Optional.of(Component.literal("probe workstation")));
            table.setRecipePreview(preview);
        }
        return table;
    }

    private static long allocatedBytes() {
        return ManagementFactory.getPlatformMXBean(ThreadMXBean.class)
                .getCurrentThreadAllocatedBytes();
    }

    private static Fixture fixture(Scenario scenario) {
        List<Item> items = BuiltInRegistries.ITEM.stream().filter(item -> item != Items.AIR).toList();
        ItemStack[] stacks = stacks(items, scenario);
        Map<IngredientKey, PlanResponse.Availability> materials = new LinkedHashMap<>();
        List<IngredientKey> changeKeys = new ArrayList<>();
        PlanTreeNode root = new PlanTreeNode(
                IngredientKey.of(new ItemStack(Items.BEDROCK)),
                new ItemStack(Items.BEDROCK), 1, 0, null);
        if (scenario.craft()) {
            // 构造 2 层生产链（parentCraft -> childCraft -> leaf）与叶原料，确保变更叶键会向上传播两层并重排生产卡。
            int chains = scenario.materials() / 4;
            for (int i = 0; i < chains; i++) {
                ItemStack parentOut = stacks[i * 4];
                ItemStack childOut = stacks[i * 4 + 1];
                ItemStack leaf = stacks[i * 4 + 2];
                ItemStack extraLeaf = stacks[i * 4 + 3];
                IngredientKey parentKey = IngredientKey.of(parentOut);
                IngredientKey childKey = IngredientKey.of(childOut);
                IngredientKey leafKey = IngredientKey.of(leaf);
                IngredientKey extraKey = IngredientKey.of(extraLeaf);
                materials.put(parentKey, STOCK_ONE);
                materials.put(childKey, STOCK_ONE);
                materials.put(leafKey, STOCK_ONE);
                materials.put(extraKey, STOCK_ONE);
                PlanStep parentStep = new PlanStep(
                        ResourceLocation.fromNamespaceAndPath("probe", "parent_" + i),
                        parentOut, 1L, List.of(childOut));
                PlanStep childStep = new PlanStep(
                        ResourceLocation.fromNamespaceAndPath("probe", "child_" + i),
                        childOut, 1L, List.of(leaf));
                PlanTreeNode parentNode = new PlanTreeNode(parentKey, parentOut, 1L, 1, parentStep);
                PlanTreeNode childNode = new PlanTreeNode(childKey, childOut, 1L, 2, childStep);
                childNode.children.add(new PlanTreeNode(leafKey, leaf, 1L, 3, null));
                parentNode.children.add(childNode);
                root.children.add(parentNode);
                root.children.add(new PlanTreeNode(extraKey, extraLeaf, 1L, 1, null));
                changeKeys.add(leafKey);
            }
        } else {
            for (ItemStack stack : stacks) {
                IngredientKey key = IngredientKey.of(stack);
                materials.put(key, STOCK_ONE);
                root.children.add(new PlanTreeNode(key, stack, 1L, 1, null));
                changeKeys.add(key);
            }
        }
        PlanResponse plan = new PlanResponse(true, "probe", new ItemStack(Items.DIAMOND),
                List.of(), materials, List.of(), "probe:material-table");
        Map<IngredientKey, List<PlanTreeNode>> nodesByKey = new HashMap<>();
        indexNodes(root, nodesByKey);
        for (var entry : materials.entrySet()) {
            for (PlanTreeNode node : nodesByKey.getOrDefault(entry.getKey(), List.of())) {
                node.available = entry.getValue().available();
                node.needed = entry.getValue().needed();
                node.missingCount = entry.getValue().missingCount();
            }
        }
        return new Fixture(plan, root, List.copyOf(changeKeys), nodesByKey);
    }

    private static void indexNodes(PlanTreeNode node, Map<IngredientKey, List<PlanTreeNode>> out) {
        out.computeIfAbsent(node.key, ignored -> new ArrayList<>()).add(node);
        for (PlanTreeNode child : node.children) indexNodes(child, out);
    }

    private static ItemStack[] stacks(List<Item> items, Scenario scenario) {
        ItemStack[] stacks = new ItemStack[scenario.materials()];
        for (int i = 0; i < stacks.length; i++) {
            ItemStack stack = new ItemStack(items.get(i % items.size()), 1);
            if (scenario.nbt() || i >= items.size()) {
                CompoundTag tag = new CompoundTag();
                tag.putInt("probe_variant", i);
                for (int field = 0; field < NBT_FIELDS; field++) {
                    tag.putString("probe_" + field, "value_" + i + "_" + field);
                }
                stack.setTag(tag);
            }
            stacks[i] = stack;
        }
        return stacks;
    }
}
