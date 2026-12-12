package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;

import javax.annotation.Nullable;

/** 晃晃玩偶专属的右键大笑与联动。 */
public class DollBlock extends DecorativeDollBlock {

    public static final BooleanProperty LAUGHING = DollBlockState.LAUGHING;
    private static final long INTERACT_COOLDOWN_MS = 500L;
    private static final PlayerRateLimiter INTERACT_LIMITER = new PlayerRateLimiter();

    public DollBlock(BlockBehaviour.Properties properties) {
        super(properties);
        registerDefaultState(defaultBlockState().setValue(LAUGHING, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(LAUGHING);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return state.getValue(LAUGHING) ? RenderShape.ENTITYBLOCK_ANIMATED : super.getRenderShape(state);
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        if (hand != InteractionHand.MAIN_HAND) {
            return InteractionResult.PASS;
        }
        if (state.getValue(LAUGHING)) {
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (INTERACT_LIMITER.isRateLimited(player.getUUID(), INTERACT_COOLDOWN_MS)) {
            return InteractionResult.CONSUME;
        }
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity instanceof DollBlockEntity doll) {
            doll.startLaughing(level, pos, state);
        }
        return InteractionResult.CONSUME;
    }

    @Override
    public boolean triggerEvent(BlockState state, Level level, BlockPos pos, int id, int param) {
        BlockEntity blockEntity = level.getBlockEntity(pos);
        return blockEntity != null && blockEntity.triggerEvent(id, param);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            Level level, BlockState state, BlockEntityType<T> type) {
        if (type != DollBlockState.blockEntityType()) {
            return null;
        }
        @SuppressWarnings("unchecked")
        BlockEntityTicker<T> ticker = (BlockEntityTicker<T>) (level.isClientSide
                ? (BlockEntityTicker<DollBlockEntity>) DollBlockEntity::clientTick
                : (BlockEntityTicker<DollBlockEntity>) DollBlockEntity::serverTick);
        return ticker;
    }
}
