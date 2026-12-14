package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 记录侧栏渲染热路径的每帧复制与身份键串化成本。
 *
 * <p>只测量 {@link PanelStack#getStack()} + 静态 {@link PanelStack#searchKeyOf} 与
 * {@link PanelStack#getStackView()} + 缓存的 {@link PanelStack#searchKey()} 的差异，
 * 不包含真实 {@code GuiGraphics} 绘制、物品模型渲染和网络。</p>
 */
public final class SidePanelRenderCostProbe extends BootstrapTest {
    private static final int SLOTS = 72;
    private static final int WARMUP_FRAMES = 200;
    private static final int SAMPLE_FRAMES = 50;
    private static final int SAMPLES = 41;
    private static volatile long sink;

    private SidePanelRenderCostProbe() {}

    public static void main(String[] args) throws Exception {
        bootstrapMinecraft();
        Path output = Path.of(args.length == 0
                ? "build/benchmark/sidepanel/render-cost.csv" : args[0]);
        Files.createDirectories(output.toAbsolutePath().getParent());
        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(output, StandardCharsets.UTF_8))) {
            String header = "scenario,slots,samples,old_ns_per_frame,new_ns_per_frame,"
                    + "old_ns_per_slot,new_ns_per_slot,speedup";
            csv.println(header);
            System.out.println(header);
            for (String scenario : new String[]{"plain", "nbt"}) {
                List<PanelStack> stacks = fixture(scenario);
                // 预热并让缓存身份键进入稳态。
                for (int i = 0; i < WARMUP_FRAMES; i++) {
                    sink = frameOld(stacks);
                    sink = frameNew(stacks);
                }
                long[] oldSamples = new long[SAMPLES];
                long[] newSamples = new long[SAMPLES];
                for (int i = 0; i < SAMPLES; i++) {
                    oldSamples[i] = measureOld(stacks);
                    newSamples[i] = measureNew(stacks);
                }
                Arrays.sort(oldSamples);
                Arrays.sort(newSamples);
                long oldMedian = oldSamples[SAMPLES / 2];
                long newMedian = newSamples[SAMPLES / 2];
                double speedup = newMedian == 0 ? 0 : (double) oldMedian / newMedian;
                String line = String.format(Locale.ROOT,
                        "%s,%d,%d,%.0f,%.0f,%.1f,%.1f,%.2f",
                        scenario, SLOTS, SAMPLES,
                        (double) oldMedian / SAMPLE_FRAMES,
                        (double) newMedian / SAMPLE_FRAMES,
                        (double) oldMedian / SAMPLE_FRAMES / SLOTS,
                        (double) newMedian / SAMPLE_FRAMES / SLOTS,
                        speedup);
                csv.println(line);
                System.out.println(line);
            }
        }
    }

    private static long measureOld(List<PanelStack> stacks) {
        long before = System.nanoTime();
        for (int i = 0; i < SAMPLE_FRAMES; i++) sink = frameOld(stacks);
        return System.nanoTime() - before;
    }

    private static long measureNew(List<PanelStack> stacks) {
        long before = System.nanoTime();
        for (int i = 0; i < SAMPLE_FRAMES; i++) sink = frameNew(stacks);
        return System.nanoTime() - before;
    }

    private static long frameOld(List<PanelStack> stacks) {
        long hash = 0;
        for (int i = 0; i < stacks.size(); i++) {
            PanelStack ps = stacks.get(i);
            ItemStack stack = ps.getStack();
            String key = PanelStack.searchKeyOf(stack);
            hash = hash * 31 + stack.getCount() + key.hashCode();
        }
        return hash;
    }

    private static long frameNew(List<PanelStack> stacks) {
        long hash = 0;
        for (int i = 0; i < stacks.size(); i++) {
            PanelStack ps = stacks.get(i);
            ItemStack stack = ps.getStackView();
            String key = ps.searchKey();
            hash = hash * 31 + stack.getCount() + key.hashCode();
        }
        return hash;
    }

    private static List<PanelStack> fixture(String scenario) {
        List<PanelStack> stacks = new ArrayList<>(SLOTS);
        for (int i = 0; i < SLOTS; i++) {
            ItemStack stack = new ItemStack(i % 2 == 0 ? Items.STONE : Items.DIRT, 1 + (i % 64));
            if ("nbt".equals(scenario)) stack.setTag(nbtFixture(i));
            stacks.add(new PanelStack(UUID.randomUUID(), stack, i, false));
        }
        return stacks;
    }

    private static CompoundTag nbtFixture(int seed) {
        CompoundTag tag = new CompoundTag();
        for (int i = 0; i < 16; i++) {
            tag.putString("key_" + i, "value_" + seed + "_" + i);
        }
        CompoundTag nested = new CompoundTag();
        nested.putInt("level", seed);
        nested.putString("name", "bench");
        tag.put("nested", nested);
        ListTag list = new ListTag();
        for (int i = 0; i < 8; i++) list.add(StringTag.valueOf("entry-" + i));
        tag.put("list", list);
        return tag;
    }
}
