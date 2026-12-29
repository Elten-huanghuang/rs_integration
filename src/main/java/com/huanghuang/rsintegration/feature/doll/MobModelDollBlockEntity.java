package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;

/** Persistent storage for a placed Mob Model Doll (only registry ID and optional custom name). */
public final class MobModelDollBlockEntity extends NamedDollBlockEntity {
    @Nullable private ResourceLocation entityId;

    public MobModelDollBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    @Nullable
    public ResourceLocation entityId() {
        return entityId;
    }

    public void setEntityId(@Nullable ResourceLocation entityId) {
        this.entityId = entityId;
        setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        if (entityId != null) {
            tag.putString(MobModelDollData.ENTITY_ID_TAG, entityId.toString());
        }
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        entityId = tag.contains(MobModelDollData.ENTITY_ID_TAG, Tag.TAG_STRING)
                ? ResourceLocation.tryParse(tag.getString(MobModelDollData.ENTITY_ID_TAG))
                : null;
    }

    @Override
    public AABB getRenderBoundingBox() {
        BlockState state = getBlockState();
        if (state.hasProperty(DecorativeDollBlock.STYLE) && state.getValue(DecorativeDollBlock.STYLE) == DollDisplayStyle.BIG) {
            return new AABB(worldPosition).inflate(1.0, 1.5, 1.0);
        }
        return new AABB(worldPosition).inflate(0.25, 0.5, 0.25);
    }
}
