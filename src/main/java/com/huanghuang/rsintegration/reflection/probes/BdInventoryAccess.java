package com.huanghuang.rsintegration.reflection.probes;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.lang.reflect.Method;
import java.util.Set;

/** 快照与原生变化监听共用的 BD 只读访问。此层不创建会话、订阅或窗口。 */
final class BdInventoryAccess {
    static final String NETWORK = "com.wintercogs.beyonddimensions.api.dimensionnet.DimensionsNet";
    private static final String STACK_KEY = "com.wintercogs.beyonddimensions.api.storage.key.IStackKey";
    private static final ClassValue<Method> READ_ONLY_STACK = noArgs("getReadOnlyStack");
    private static final ClassValue<Method> STACK_CLASS = noArgs("getStackClass");
    private static final ClassValue<Method> AMOUNT = noArgs("amount");
    private static final ClassValue<Method> KEY = noArgs("key");
    private static final ClassValue<Method> STORAGE = noArgs("getUnifiedStorage");
    private static final ClassValue<Method> LOOKUP = new ClassValue<>() {
        @Override protected Method computeValue(Class<?> type) {
            try {
                Class<?> key = Class.forName(STACK_KEY, false, BdInventoryAccess.class.getClassLoader());
                Method lookup = type.getMethod("getStackByKey", key);
                lookup.setAccessible(true);
                return lookup;
            } catch (ReflectiveOperationException unavailable) {
                return null;
            }
        }
    };

    private BdInventoryAccess() {}

    private static ClassValue<Method> noArgs(String name) {
        return new ClassValue<>() {
            @Override protected Method computeValue(Class<?> type) {
                try {
                    Method method = type.getMethod(name);
                    method.setAccessible(true);
                    return method;
                } catch (ReflectiveOperationException unavailable) {
                    return null;
                }
            }
        };
    }

    private static Object read(ClassValue<Method> methods, Object object, String name)
            throws ReflectiveOperationException {
        Method method = methods.get(object.getClass());
        if (method == null) throw new NoSuchMethodException(name);
        return method.invoke(object);
    }

    static boolean isKind(Object key, Class<?> kind) {
        if (key == null) return false;
        try {
            return read(STACK_CLASS, key, "getStackClass") == kind;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    static FluidStack fluidStack(Object key) throws ReflectiveOperationException {
        return ((FluidStack) read(READ_ONLY_STACK, key, "getReadOnlyStack")).copy();
    }

    static ItemStack itemStack(Object key, Set<Item> types) throws ReflectiveOperationException {
        ItemStack stack = (ItemStack) read(READ_ONLY_STACK, key, "getReadOnlyStack");
        // 在只读模板上先筛类型，仅把匹配项的副本交给使用者。
        return types == null || types.contains(stack.getItem()) ? stack.copy() : ItemStack.EMPTY;
    }

    static long amount(Object keyAmount) throws ReflectiveOperationException {
        return ((Number) read(AMOUNT, keyAmount, "amount")).longValue();
    }

    static Object key(Object keyAmount) throws ReflectiveOperationException {
        return read(KEY, keyAmount, "key");
    }

    static long changeAmount(Object storage, Object key) throws ReflectiveOperationException {
        Method lookup = LOOKUP.get(storage.getClass());
        if (lookup == null) throw new NoSuchMethodException("getStackByKey");
        Object found = lookup.invoke(storage, key);
        return found == null ? 0L : Math.max(0L, amount(found));
    }

    static boolean isCurrentNetwork(Object expected, String networkId) {
        try {
            int id = Integer.parseInt(networkId);
            Class<?> type = Class.forName(NETWORK, false, BdInventoryAccess.class.getClassLoader());
            Object current = type.getMethod("getNetFromId", int.class).invoke(null, id);
            return current != null && current == expected;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    static boolean stillBound(Object network, Object storage, String networkId) {
        if (!isCurrentNetwork(network, networkId)) return false;
        try {
            return read(STORAGE, network, "getUnifiedStorage") == storage;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }
}
