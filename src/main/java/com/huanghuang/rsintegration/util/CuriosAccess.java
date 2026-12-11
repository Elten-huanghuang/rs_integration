package com.huanghuang.rsintegration.util;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.items.IItemHandler;
import java.util.Map;
import java.util.Optional;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Reflective access to Curios' inventory.
 *
 * <p>Curios is an OPTIONAL dependency ({@code mandatory = false}, {@code compileOnly}).
 * Referencing {@code top.theillusivec4.curios.api.CuriosApi} directly compiles a hard
 * {@code invokestatic} into the class, and on a server without Curios that throws
 * {@link NoClassDefFoundError} — an {@link Error}, which a {@code catch (Exception)}
 * does <em>not</em> intercept. Every access therefore goes through this class, which
 * gates on {@link ModList} and reflects, so the containing classes never link
 * Curios types at all.</p>
 */
public final class CuriosAccess {

    private static volatile boolean probed;
    private static volatile Method getCuriosInventory;
    private static final ClassValue<Method> RESOLVE_METHOD = cachedMethod("resolve");
    private static final ClassValue<Method> GET_CURIOS_METHOD = cachedMethod("getCurios");
    private static final ClassValue<Method> GET_STACKS_METHOD = cachedMethod("getStacks");
    private static final ClassValue<Method> GET_EQUIPPED_METHOD = cachedMethod("getEquippedCurios");

    private CuriosAccess() {}

    private static ClassValue<Method> cachedMethod(String name) {
        return new ClassValue<>() {
            @Override
            protected Method computeValue(Class<?> type) {
                try {
                    Method m = type.getMethod(name);
                    m.setAccessible(true);
                    return m;
                } catch (ReflectiveOperationException ignored) {
                    return null;
                }
            }
        };
    }

    /** True when Curios is installed. */
    public static boolean isPresent() {
        return ModList.get() != null && ModList.get().isLoaded(ModIds.CURIOS);
    }

    /**
     * The player's curio slot handlers, or an empty list when Curios is absent
     * or its inventory cannot be resolved.
     */
    public static List<IItemHandler> handlers(LivingEntity player) {
        if (player == null || !isPresent()) return List.of();
        Method accessor = accessor();
        if (accessor == null) return List.of();
        try {
            Object lazy = accessor.invoke(null, player);
            if (lazy == null) return List.of();
            Method resolveMethod = RESOLVE_METHOD.get(lazy.getClass());
            if (resolveMethod == null) return List.of();
            Object resolved = resolveMethod.invoke(lazy);
            if (!(resolved instanceof Optional<?> opt) || opt.isEmpty()) return List.of();

            Object inventory = opt.get();
            Method getCurios = GET_CURIOS_METHOD.get(inventory.getClass());
            if (getCurios == null) return List.of();
            Object curios = getCurios.invoke(inventory);
            if (!(curios instanceof Map<?, ?> map) || map.isEmpty()) return List.of();

            List<IItemHandler> out = new ArrayList<>(map.size());
            for (Object stacksHandler : map.values()) {
                if (stacksHandler == null) continue;
                Method getStacks = GET_STACKS_METHOD.get(stacksHandler.getClass());
                if (getStacks == null) continue;
                Object stacks = getStacks.invoke(stacksHandler);
                if (stacks instanceof IItemHandler handler) out.add(handler);
            }
            return out;
        } catch (ReflectiveOperationException | RuntimeException e) {
            RsiCore.LOGGER.debug("[RSI-Curios] inventory probe failed", e);
            return List.of();
        }
    }

    /** 遍历饰品栏中的所有非空物品堆，避免为每个槽位分配临时列表。 */
    public static void forEachNonEmptyStack(LivingEntity player, Consumer<ItemStack> consumer) {
        if (player == null || !isPresent()) return;
        Method accessor = accessor();
        if (accessor == null) return;
        try {
            Object lazy = accessor.invoke(null, player);
            if (lazy == null) return;
            Method resolveMethod = RESOLVE_METHOD.get(lazy.getClass());
            if (resolveMethod == null) return;
            Object resolved = resolveMethod.invoke(lazy);
            if (!(resolved instanceof Optional<?> opt) || opt.isEmpty()) return;

            Object inventory = opt.get();
            Method getCurios = GET_CURIOS_METHOD.get(inventory.getClass());
            if (getCurios == null) return;
            Object curios = getCurios.invoke(inventory);
            if (!(curios instanceof Map<?, ?> map) || map.isEmpty()) return;

            for (Object stacksHandler : map.values()) {
                if (stacksHandler == null) continue;
                Method getStacks = GET_STACKS_METHOD.get(stacksHandler.getClass());
                if (getStacks == null) continue;
                Object stacks = getStacks.invoke(stacksHandler);
                if (stacks instanceof IItemHandler handler) {
                    int slots = handler.getSlots();
                    for (int slot = 0; slot < slots; slot++) {
                        ItemStack stack = handler.getStackInSlot(slot);
                        if (!stack.isEmpty()) consumer.accept(stack);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            RsiCore.LOGGER.debug("[RSI-Curios] inventory probe failed", e);
        }
    }

    /** Flattened snapshot of every stack in the player's curio slots. */
    public static List<ItemStack> stacks(LivingEntity player) {
        List<IItemHandler> handlers = handlers(player);
        if (handlers.isEmpty()) return List.of();
        List<ItemStack> out = new ArrayList<>();
        for (IItemHandler handler : handlers) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                out.add(handler.getStackInSlot(slot));
            }
        }
        return out;
    }

    /**
     * Stacks in the player's <em>equipped</em> curio slots, as a single handler view.
     * Empty when Curios is absent.
     */
    public static List<ItemStack> equippedStacks(LivingEntity player) {
        if (player == null || !isPresent()) return List.of();
        Method accessor = accessor();
        if (accessor == null) return List.of();
        try {
            Object lazy = accessor.invoke(null, player);
            if (lazy == null) return List.of();
            Method resolveMethod = RESOLVE_METHOD.get(lazy.getClass());
            if (resolveMethod == null) return List.of();
            Object resolved = resolveMethod.invoke(lazy);
            if (!(resolved instanceof Optional<?> opt) || opt.isEmpty()) return List.of();

            Object inventory = opt.get();
            Method getEquipped = GET_EQUIPPED_METHOD.get(inventory.getClass());
            if (getEquipped == null) return List.of();
            Object equipped = getEquipped.invoke(inventory);
            if (!(equipped instanceof IItemHandler handler)) return List.of();

            List<ItemStack> out = new ArrayList<>(handler.getSlots());
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                out.add(handler.getStackInSlot(slot));
            }
            return out;
        } catch (ReflectiveOperationException | RuntimeException e) {
            RsiCore.LOGGER.debug("[RSI-Curios] equipped-curio probe failed", e);
            return List.of();
        }
    }

    private static Method accessor() {
        if (!probed) {
            probed = true;
            try {
                Method m = Class.forName("top.theillusivec4.curios.api.CuriosApi")
                        .getMethod("getCuriosInventory", LivingEntity.class);
                m.setAccessible(true);
                getCuriosInventory = m;
            } catch (ReflectiveOperationException e) {
                RsiCore.LOGGER.debug("[RSI-Curios] CuriosApi unavailable", e);
            }
        }
        return getCuriosInventory;
    }
}
