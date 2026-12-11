package com.huanghuang.rsintegration.mods.eidolon;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** 跟踪周边仪式槽的实物归属；只有确认取出的原件才交给账本结算。 */
final class EidolonRitualInputs {
    private final List<ItemStack> pending = new ArrayList<>();
    private final List<Placement> placements = new ArrayList<>();

    private record Placement(Object provider, boolean focus, ItemStack original) {}

    private record Slot(ItemStack visible, ItemStack stored) {
        boolean empty() { return visible.isEmpty() && stored.isEmpty(); }
        boolean owns(ItemStack original) {
            // provide() 可以返回副本，回收凭据以槽内原件的对象身份为准。
            return stored == original && !original.isEmpty() && ItemStack.matches(visible, original);
        }
    }

    void stage(List<ItemStack> materials) {
        for (ItemStack stack : materials) pending.add(stack.copy());
    }

    void handOffReagent() {
        pending.set(0, ItemStack.EMPTY);
    }

    boolean install(List<?> providers, boolean focus, int materialIndex) {
        ItemStack original = pending.get(materialIndex);
        if (original.isEmpty()) return false;
        for (Object provider : providers) {
            Slot before = read(provider);
            if (before == null || !before.empty()) continue;
            boolean written = write(provider, focus, original);
            Slot after = read(provider);
            if (after != null && after.empty()) {
                warn(provider, "装料后槽位仍为空", null);
                return false;
            }
            // 写入后无法确认状态时留待回收核验，不能把同一份材料当作未装料退回。
            pending.set(materialIndex, ItemStack.EMPTY);
            placements.add(new Placement(provider, focus, original));
            if (after != null && after.owns(original)) return written;
            warn(provider, "装料后无法确认本次输入已入槽", null);
            return false;
        }
        return false;
    }

    List<ItemStack> recover(Predicate<Object> present) {
        List<ItemStack> recovered = new ArrayList<>();
        for (ItemStack stack : pending) {
            if (!stack.isEmpty()) recovered.add(stack);
        }
        List<Placement> placed = List.copyOf(placements);
        clear();
        for (Placement placement : placed) {
            Object provider = placement.provider();
            if (!present.test(provider)) continue;
            Slot before = read(provider);
            if (before == null || !before.owns(placement.original())) continue;
            ItemStack refund = placement.original().copy();
            write(provider, placement.focus(), ItemStack.EMPTY);
            Slot after = read(provider);
            if (after != null && after.empty()) recovered.add(refund);
            else warn(provider, "无法确认已清除仪式输入，不结算退款", null);
        }
        return recovered;
    }

    void clear() {
        pending.clear();
        placements.clear();
    }

    @Nullable
    private static Slot read(Object provider) {
        try {
            Class<?> type = provider.getClass();
            MethodHandle provide = Reflect.methodHandle(type, "provide");
            MethodHandle getStack = Reflect.getterHandle(type, "stack");
            if (provide != null && getStack != null
                    && provide.invoke(provider) instanceof ItemStack visible
                    && getStack.invoke(provider) instanceof ItemStack stored) {
                return new Slot(visible, stored);
            }
            warn(provider, "无法读取仪式槽的物品", null);
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            warn(provider, "读取仪式槽失败", failure);
        }
        return null;
    }

    private static boolean write(Object provider, boolean focus, ItemStack stack) {
        try {
            Class<?> type = provider.getClass();
            MethodHandle setter = Reflect.methodHandle(type, focus ? "replace" : "setStack", ItemStack.class);
            if (setter != null) {
                Object result = setter.invoke(provider, stack);
                if (Boolean.FALSE.equals(result)) {
                    warn(provider, "仪式槽拒绝写入", null);
                    return false;
                }
            } else if (!focus) {
                // 手形祭坛没有公开 setter，保留原有字段写入和同步入口。
                MethodHandle field = Reflect.setterHandle(type, "stack");
                MethodHandle sync = Reflect.methodHandle(type, "sync");
                if (field == null || sync == null) {
                    warn(provider, "找不到仪式槽的写入或同步方法", null);
                    return false;
                }
                field.invoke(provider, stack);
                sync.invoke(provider);
            } else {
                warn(provider, "找不到仪式焦点的写入方法", null);
                return false;
            }
            if (provider instanceof BlockEntity tile) tile.setChanged();
            return true;
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            warn(provider, "写入仪式槽失败", failure);
            return false;
        }
    }

    private static void warn(Object provider, String detail, @Nullable Throwable failure) {
        RsiCore.LOGGER.warn("[RSI-Batch-Eidolon] {}: {}", provider.getClass().getName(), detail, failure);
    }
}
