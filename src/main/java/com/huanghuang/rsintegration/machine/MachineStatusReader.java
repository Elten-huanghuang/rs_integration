package com.huanghuang.rsintegration.machine;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** 读取已绑定快捷熔炉（原版炉与 Iron Furnaces）的实时工作状态。 */
public final class MachineStatusReader {
    private static final int[] FACTORY_LANES = {7, 8, 9, 10, 11, 12};

    private static final Field COOKING_PROGRESS = resolveField("cookingProgress", "f_18769_");
    private static final Field COOKING_TOTAL_TIME = resolveField("cookingTotalTime", "f_18768_");
    private static final Method IS_LIT = resolveIsLit();

    private static final ClassValue<IronFurnaceFields> IRON_FURNACE_FIELDS = new ClassValue<>() {
        @Override
        protected IronFurnaceFields computeValue(Class<?> type) {
            return new IronFurnaceFields(
                    findPublicField(type, "factoryCookTime"),
                    findPublicField(type, "factoryTotalCookTime"),
                    findPublicField(type, "cookTime"),
                    findPublicField(type, "totalCookTime"),
                    findPublicMethod(type, "isBurning"));
        }
    };

    private MachineStatusReader() {}

    private static Method resolveIsLit() {
        String[] names = {"isLit", "m_6050_"};
        for (String name : names) {
            var m = Reflect.findMethod(AbstractFurnaceBlockEntity.class, name, new Class<?>[0]);
            if (m != null) return m;
        }
        RsiCore.LOGGER.debug("[RSI-MachineStatus] isLit method not found (no mapped match)");
        return null;
    }

    private static Field resolveField(String mcp, String srg) {
        var f = Reflect.findField(AbstractFurnaceBlockEntity.class, mcp);
        if (f.isPresent()) return f.get();
        f = Reflect.findField(AbstractFurnaceBlockEntity.class, srg);
        return f.orElse(null);
    }

    /** 读取指定坐标机器的当前状态；不支持或未加载时返回 {@link MachineStatus#UNKNOWN}。 */
    public static MachineStatus read(Level level, BlockPos pos) {
        if (level == null || pos == null) return MachineStatus.UNKNOWN;
        if (!level.isLoaded(pos)) return MachineStatus.UNKNOWN;

        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) return MachineStatus.UNKNOWN;

        if (be instanceof AbstractFurnaceBlockEntity furnace) {
            return readFurnace(furnace);
        }
        if (FurnaceMachineAccess.isIronFurnace(be)) {
            return readIronFurnace(be);
        }

        return MachineStatus.UNKNOWN;
    }

    private static MachineStatus readFurnace(AbstractFurnaceBlockEntity furnace) {
        ItemStack input = furnace.getItem(FurnaceMachineAccess.INPUT_SLOT).copy();
        ItemStack fuel = furnace.getItem(FurnaceMachineAccess.FUEL_SLOT).copy();
        ItemStack output = furnace.getItem(FurnaceMachineAccess.OUTPUT_SLOT).copy();

        int cookProgress = readIntField(furnace, COOKING_PROGRESS);
        int cookTotal = readIntField(furnace, COOKING_TOTAL_TIME);

        boolean lit = false;
        if (IS_LIT != null) {
            try {
                lit = (boolean) IS_LIT.invoke(furnace);
            } catch (Exception e) {
                RsiCore.LOGGER.debug("[RSI-MachineStatus] isLit invocation failed", e);
            }
        }

        MachineState state;
        if (!output.isEmpty()) {
            state = MachineState.HAS_OUTPUT;
        } else if (lit || (!input.isEmpty() && cookProgress > 0)) {
            state = MachineState.WORKING;
        } else {
            state = MachineState.IDLE;
        }

        int displayMax = cookTotal > 0 ? cookTotal : 200;
        return new MachineStatus(state, cookProgress, displayMax, input, output, fuel);
    }

    private static MachineStatus readIronFurnace(BlockEntity be) {
        try {
            IronFurnaceFields fields = IRON_FURNACE_FIELDS.get(be.getClass());
            if (FurnaceMachineAccess.isFactoryIronFurnace(be)) {
                if (fields.factoryCookTime() == null || fields.factoryTotalCookTime() == null) {
                    return MachineStatus.UNKNOWN;
                }
                Container container = (Container) be;
                ItemStack input = ItemStack.EMPTY;
                ItemStack output = ItemStack.EMPTY;
                int progress = 0;
                int total = 0;
                for (int lane : FACTORY_LANES) {
                    ItemStack laneInput = container.getItem(lane);
                    ItemStack laneOutput = container.getItem(lane + 6);
                    if (input.isEmpty() && !laneInput.isEmpty()) input = laneInput.copy();
                    if (output.isEmpty() && !laneOutput.isEmpty()) output = laneOutput.copy();
                }
                int[] cook = (int[]) fields.factoryCookTime().get(be);
                int[] cookTotal = (int[]) fields.factoryTotalCookTime().get(be);
                for (int i = 0; i < cook.length; i++) {
                    progress = Math.max(progress, cook[i]);
                    total = Math.max(total, cookTotal[i]);
                }
                MachineState state = !output.isEmpty() ? MachineState.HAS_OUTPUT
                        : (progress > 0 || !input.isEmpty() ? MachineState.WORKING : MachineState.IDLE);
                return new MachineStatus(state, progress, total > 0 ? total : 200, input, output, ItemStack.EMPTY);
            }
            if (!FurnaceMachineAccess.isOrdinaryIronFurnace(be)) return MachineStatus.UNKNOWN;
            if (fields.cookTime() == null || fields.totalCookTime() == null || fields.isBurning() == null) {
                return MachineStatus.UNKNOWN;
            }
            Container container = (Container) be;
            ItemStack input = container.getItem(FurnaceMachineAccess.INPUT_SLOT).copy();
            ItemStack fuel = container.getItem(FurnaceMachineAccess.FUEL_SLOT).copy();
            ItemStack output = container.getItem(FurnaceMachineAccess.OUTPUT_SLOT).copy();
            int progress = fields.cookTime().getInt(be);
            int total = fields.totalCookTime().getInt(be);
            boolean burning = (boolean) fields.isBurning().invoke(be);
            MachineState state = !output.isEmpty() ? MachineState.HAS_OUTPUT
                    : (burning || progress > 0 ? MachineState.WORKING : MachineState.IDLE);
            return new MachineStatus(state, progress, total > 0 ? total : 200, input, output, fuel);
        } catch (ReflectiveOperationException | ClassCastException exception) {
            return MachineStatus.UNKNOWN;
        }
    }

    private static int readIntField(Object target, Field field) {
        if (field == null || target == null) return 0;
        try {
            return field.getInt(target);
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-MachineStatus] readIntField failed for {}", field, e);
            return 0;
        }
    }

    @Nullable
    private static Field findPublicField(Class<?> type, String name) {
        try {
            return type.getField(name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    @Nullable
    private static Method findPublicMethod(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private record IronFurnaceFields(
            @Nullable Field factoryCookTime,
            @Nullable Field factoryTotalCookTime,
            @Nullable Field cookTime,
            @Nullable Field totalCookTime,
            @Nullable Method isBurning) {}
}
