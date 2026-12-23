package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.EnumMap;

/** Single-box selection and collision shapes per style and facing, matching DecorativeDollBlock's clean wireframe. */
final class GooseDollShapes {
    private static final EnumMap<DollDisplayStyle, EnumMap<Direction, VoxelShape>> SHAPES =
            new EnumMap<>(DollDisplayStyle.class);

    static {
        // Coordinates in model pixels relative to floor center (NORTH facing, within [0, 16]).
        register(DollDisplayStyle.NORMAL, -4.5, 0.0, -6.0, 4.5, 14.0, 6.0);
        register(DollDisplayStyle.UPSIDE_DOWN, -7.0, 0.0, -6.0, 7.5, 15.0, 6.5);
        register(DollDisplayStyle.MINI, -3.0, 0.0, -4.5, 3.0, 4.5, 4.0);
        register(DollDisplayStyle.BIG, -7.0, 0.0, -7.0, 7.0, 16.0, 7.0);
    }

    private GooseDollShapes() {}

    static VoxelShape get(DollDisplayStyle style, Direction facing) {
        return SHAPES.get(style).get(facing);
    }

    private static double clamp(double value) {
        return Math.max(0.0, Math.min(16.0, value));
    }

    private static void register(DollDisplayStyle style, double x0, double y0, double z0,
                                 double x1, double y1, double z1) {
        var rotations = new EnumMap<Direction, VoxelShape>(Direction.class);
        Direction facing = Direction.NORTH;
        double cx0 = x0, cz0 = z0, cx1 = x1, cz1 = z1;
        for (int turn = 0; turn < 4; turn++) {
            rotations.put(facing, Shapes.box(
                    clamp(8.0 + cx0) / 16.0, clamp(y0) / 16.0, clamp(8.0 + cz0) / 16.0,
                    clamp(8.0 + cx1) / 16.0, clamp(y1) / 16.0, clamp(8.0 + cz1) / 16.0));
            double nextX0 = -cz1, nextZ0 = cx0, nextX1 = -cz0, nextZ1 = cx1;
            cx0 = nextX0; cz0 = nextZ0; cx1 = nextX1; cz1 = nextZ1;
            facing = facing.getClockWise();
        }
        SHAPES.put(style, rotations);
    }
}
