package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBlockEntities;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBlockMarker;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import javax.annotation.Nullable;
import java.util.List;

/** 神秘时代跨维度共振 Vis 中继方块。 */
public final class TcResonantVisRelayBlock extends BaseEntityBlock
        implements ResonantMagicBlockMarker {
    private static final VoxelShape SHAPE = Block.box(4.0, 2.0, 4.0, 12.0, 14.0, 12.0);

    public TcResonantVisRelayBlock(BlockBehaviour.Properties properties) {
        super(properties);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos,
                               CollisionContext context) {
        return SHAPE;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new TcResonantVisRelayBlockEntity(
                ResonantMagicBlockEntities.VIS_RELAY.get(), pos, state);
    }

    @Override
    @Nullable
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide || type != ResonantMagicBlockEntities.VIS_RELAY.get()) return null;
        return (tickLevel, pos, tickState, entity) -> {
            if (entity instanceof TcResonantVisRelayBlockEntity relay) relay.serverTick();
        };
    }

    @Override
    public List<ItemStack> getDrops(BlockState state, LootParams.Builder builder) {
        return ResonantMagicBlockMarker.selfDrop(state, builder);
    }
}
