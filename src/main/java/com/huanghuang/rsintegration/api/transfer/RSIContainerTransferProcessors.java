package com.huanghuang.rsintegration.api.transfer;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.ApiStatus;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** 服务端 F 键容器批量转移的预处理入口。 */
public final class RSIContainerTransferProcessors {
    private static final Map<ResourceLocation, Processor> PROCESSORS = new TreeMap<>();

    private RSIContainerTransferProcessors() {}

    /** 在通用初始化阶段注册。重复 ID 返回 false，保留先注册的处理器。 */
    public static synchronized boolean register(ResourceLocation id, Processor processor) {
        return PROCESSORS.putIfAbsent(Objects.requireNonNull(id), Objects.requireNonNull(processor)) == null;
    }

    /** 每批转移读取一次快照，注册顺序不影响处理器优先级。 */
    @ApiStatus.Internal
    public static synchronized List<Map.Entry<ResourceLocation, Processor>> snapshot() {
        return PROCESSORS.entrySet().stream().map(Map.Entry::copyOf).toList();
    }

    public enum Target { REFINED_STORAGE, BEYOND_DIMENSIONS, SOPHISTICATED_BACKPACK }

    public enum Modifier { SHIFT, CONTROL, ALT, SUPER, SPACE }

    /** modifiers 是触发本次转移时按住的修饰键，整个批次共享这份不可变快照。 */
    public record Context(ServerPlayer player, Target target, Set<Modifier> modifiers) {
        public Context {
            modifiers = Set.copyOf(modifiers);
        }

        public Context(ServerPlayer player, Target target) {
            this(player, target, Set.of());
        }
    }

    @FunctionalInterface
    public interface Processor {
        /** 服务端主线程上的只读报价。offered 为独立副本，空结果交给下一处理器。 */
        Optional<Consumption> prepare(Context context, ItemStack offered);
    }

    public interface Consumption {
        /** 计划消费的数量，范围为 1 到报价堆数量。 */
        int count();

        /** 仅在足额扣槽后调用一次。detached 是已扣实物的副本，槽位和余量由 RSI 管理。 */
        CommitResult commit(ItemStack detached);
    }

    public enum CommitResult {
        /** 全部已扣物品的副作用已结算。 */
        CONSUMED,
        /** 无消费或其他副作用，全部已扣物品可继续转移。 */
        DECLINED,
        /** 副作用可能已发生，结束整个批次并保留扣除状态。 */
        INDETERMINATE
    }
}
