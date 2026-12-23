package com.huanghuang.rsintegration.feature.doll.mob;

import com.huanghuang.rsintegration.feature.doll.DecorativeDollBlock;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Nameable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;

/** Persistent storage for a placed Mob Model Doll (only registry ID and optional custom name). */
public final class MobModelDollBlockEntity extends BlockEntity implements Nameable {
    private static final String CUSTOM_NAME_TAG = "CustomName";

    @Nullable private ResourceLocation entityId;
    @Nullable private Component customName;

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

    public void setCustomName(@Nullable Component name) {
        this.customName = name;
        setChanged();
    }

    @Override
    public Component getName() {
        return customName != null ? customName : getBlockState().getBlock().getName();
    }

    @Nullable
    @Override
    public Component getCustomName() {
        return customName;
    }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        if (entityId != null) {
            tag.putString(MobModelDollItem.ENTITY_ID_TAG, entityId.toString());
        }
        if (customName != null) {
            tag.putString(CUSTOM_NAME_TAG, Component.Serializer.toJson(customName));
        }
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        entityId = tag.contains(MobModelDollItem.ENTITY_ID_TAG, Tag.TAG_STRING)
                ? ResourceLocation.tryParse(tag.getString(MobModelDollItem.ENTITY_ID_TAG))
                : null;
        customName = tag.contains(CUSTOM_NAME_TAG, Tag.TAG_STRING)
                ? Component.Serializer.fromJson(tag.getString(CUSTOM_NAME_TAG))
                : null;
    }

    @Override
    public CompoundTag getUpdateTag() {
        return saveWithoutMetadata();
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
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
