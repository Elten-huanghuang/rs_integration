package com.huanghuang.rsintegration.crafting.fluid;

import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandlerItem;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Predicate;

/** 自定义流体容器（如铁魔法墨水瓶/药水瓶）的扩展点。 */
public final class FluidContainerHooks {
    private static final List<Function<ItemStack, IFluidHandlerItem>> HANDLERS = new CopyOnWriteArrayList<>();
    private static final List<Predicate<FluidStack>> BOTTLE_PREDICATES = new CopyOnWriteArrayList<>();

    private FluidContainerHooks() {}

    public static void registerHandler(Function<ItemStack, IFluidHandlerItem> factory) {
        Objects.requireNonNull(factory, "factory");
        if (!HANDLERS.contains(factory)) HANDLERS.add(factory);
    }

    public static void registerBottlePredicate(Predicate<FluidStack> predicate) {
        Objects.requireNonNull(predicate, "predicate");
        if (!BOTTLE_PREDICATES.contains(predicate)) BOTTLE_PREDICATES.add(predicate);
    }

    @Nullable
    public static IFluidHandlerItem createHandler(ItemStack stack) {
        for (int i = 0, n = HANDLERS.size(); i < n; i++) {
            IFluidHandlerItem handler = HANDLERS.get(i).apply(stack);
            if (handler != null) return handler;
        }
        return null;
    }

    public static boolean canBottle(FluidStack fluid) {
        for (int i = 0, n = BOTTLE_PREDICATES.size(); i < n; i++) {
            if (BOTTLE_PREDICATES.get(i).test(fluid)) return true;
        }
        return false;
    }
}
