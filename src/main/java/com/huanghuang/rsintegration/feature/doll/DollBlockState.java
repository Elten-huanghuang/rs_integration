package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;

import java.util.function.Supplier;

/** 玩偶方块状态属性与运行时注册句柄叶节点，打破 DollBlock / DollBlockEntity / DollRegistry 三方环。 */
final class DollBlockState {
    static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    static final BooleanProperty LAUGHING = BooleanProperty.create("laughing");
    static final EnumProperty<DollDisplayStyle> STYLE =
            EnumProperty.create("style", DollDisplayStyle.class);

    private static volatile Supplier<? extends BlockEntityType<?>> blockEntityType = () -> null;
    private static volatile Supplier<SoundEvent> laughSound = () -> null;

    private DollBlockState() {}

    static void bind(Supplier<? extends BlockEntityType<?>> typeSupplier, Supplier<SoundEvent> soundSupplier) {
        blockEntityType = typeSupplier;
        laughSound = soundSupplier;
    }

    @SuppressWarnings("unchecked")
    static <T extends BlockEntity> BlockEntityType<T> blockEntityType() {
        return (BlockEntityType<T>) blockEntityType.get();
    }

    static SoundEvent laughSound() {
        return laughSound.get();
    }
}
