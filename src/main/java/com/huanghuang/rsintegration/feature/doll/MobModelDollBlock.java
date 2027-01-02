package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import javax.annotation.Nullable;
import java.util.function.Supplier;

/** Placeable miniature mob figurine on a sculpted display pedestal. */
public final class MobModelDollBlock extends Block implements EntityBlock {
    public static final DirectionProperty FACING = DecorativeDollBlock.FACING;
    public static final EnumProperty<DollDisplayStyle> STYLE = DecorativeDollBlock.STYLE;
    private final Supplier<BlockEntityType<MobModelDollBlockEntity>> blockEntityType;

    private static final VoxelShape SHAPE_NORMAL = Shapes.box(1.5 / 16.0, 0.0, 1.5 / 16.0, 14.5 / 16.0, 15.5 / 16.0, 14.5 / 16.0);
    private static final VoxelShape SHAPE_MINI = Shapes.box(1.5 / 16.0, 0.0, 1.5 / 16.0, 14.5 / 16.0, 10.0 / 16.0, 14.5 / 16.0);
    private static final VoxelShape SHAPE_BIG = Shapes.box(1.0 / 16.0, 0.0, 1.0 / 16.0, 15.0 / 16.0, 16.0 / 16.0, 15.0 / 16.0);

    public MobModelDollBlock(BlockBehaviour.Properties properties,
                             Supplier<BlockEntityType<MobModelDollBlockEntity>> blockEntityType) {
        super(properties);
        this.blockEntityType = blockEntityType;
        registerDefaultState(stateDefinition.any()
                .setValue(FACING, Direction.NORTH)
                .setValue(STYLE, DollDisplayStyle.NORMAL));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, STYLE);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState()
                .setValue(FACING, context.getHorizontalDirection().getOpposite())
                .setValue(STYLE, DollDisplayStyle.fromStack(context.getItemInHand()));
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state,
                            @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level.getBlockEntity(pos) instanceof MobModelDollBlockEntity doll) {
            doll.setEntityId(MobModelDollItem.rawEntityId(stack));
            if (stack.hasCustomHoverName()) doll.setCustomName(stack.getHoverName());
        }
    }

    @Override
    public ItemStack getCloneItemStack(BlockGetter level, BlockPos pos, BlockState state) {
        ItemStack stack = super.getCloneItemStack(level, pos, state);
        if (level.getBlockEntity(pos) instanceof MobModelDollBlockEntity doll) {
            ResourceLocation entityId = doll.entityId();
            if (entityId != null) {
                MobModelDollData.setEntityId(stack, entityId);
            }
            if (doll.hasCustomName()) stack.setHoverName(doll.getCustomName());
        }
        return stack;
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        // Pedestal renders via static block model; mob figurine renders via BlockEntityRenderer on top.
        return RenderShape.MODEL;
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return switch (state.getValue(STYLE)) {
            case MINI -> SHAPE_MINI;
            case BIG -> SHAPE_BIG;
            default -> SHAPE_NORMAL;
        };
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new MobModelDollBlockEntity(blockEntityType.get(), pos, state);
    }

    @Override
    public BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    public BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }
}
