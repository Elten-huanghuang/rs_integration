package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * FTB 任务的额外材料来源扩展点（例如 Lightman's Currency 钱包中的硬币）。
 *
 * <p>注册在这里的来源会参与两件事：
 * <ul>
 *   <li>计划/预览的可用材料统计（{@link #mergeAvailable}）；</li>
 *   <li>提交前把匹配物品补进玩家主背包，让原有账本预留流程可以正常扣除（{@link #topUpInventory}）。</li>
 * </ul>
 * 具体模组提供者通过 {@link #register} 注册，核心层不按模组做特判。
 */
public final class QuestWalletSources {

    public interface Source {
        /** 返回该来源当前可用的物品统计，不修改玩家库存。 */
        Map<StackKey, Long> available(ServerPlayer player);

        /** 从该来源取出匹配物品放进玩家背包，返回实际移动的数量。 */
        int moveToInventory(ServerPlayer player, Predicate<ItemStack> matcher, int limit);
    }

    private static final List<Source> SOURCES = new CopyOnWriteArrayList<>();

    private QuestWalletSources() {}

    public static void register(Source source) {
        if (source != null && !SOURCES.contains(source)) SOURCES.add(source);
    }

    public static boolean isEmpty() {
        return SOURCES.isEmpty();
    }

    /** 将外部来源的可用数量合并到材料统计中，不修改传入的 map。 */
    public static Map<StackKey, Long> mergeAvailable(ServerPlayer player, Map<StackKey, Long> available) {
        if (SOURCES.isEmpty() || available == null) return available;
        Map<StackKey, Long> merged = new HashMap<>(available);
        for (Source source : SOURCES) {
            try {
                for (Map.Entry<StackKey, Long> entry : source.available(player).entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0L) continue;
                    merged.merge(entry.getKey(), entry.getValue(),
                            (left, right) -> left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right);
                }
            } catch (RuntimeException | LinkageError ignored) {
                // 单个来源出错不影响原有材料统计。
            }
        }
        return merged;
    }

    /**
     * 提交前把外部来源的匹配物品补进玩家主背包，只补足当前背包里还差的数量。
     * 返回实际移入背包的数量（可能为 0）。
     */
    public static int topUpInventory(ServerPlayer player, Predicate<ItemStack> matcher, int wanted) {
        if (SOURCES.isEmpty() || matcher == null || wanted <= 0) return 0;

        int have = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (!stack.isEmpty() && matcher.test(stack)) have += stack.getCount();
        }
        int deficit = wanted - have;
        if (deficit <= 0) return 0;

        int moved = 0;
        for (Source source : SOURCES) {
            if (moved >= deficit) break;
            try {
                moved += source.moveToInventory(player, matcher, deficit - moved);
            } catch (RuntimeException | LinkageError ignored) {
                // 单个来源出错不影响后续来源。
            }
        }
        return moved;
    }
}
