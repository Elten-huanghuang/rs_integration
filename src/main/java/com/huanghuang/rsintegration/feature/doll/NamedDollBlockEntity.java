package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.Nameable;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;

/** 放置的装饰玩偶和生物模型玩偶共用原有命名存档与方块实体同步。 */
abstract class NamedDollBlockEntity extends BlockEntity implements Nameable {
    private static final String CUSTOM_NAME_TAG = "CustomName";
    @Nullable private Component customName;

    NamedDollBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public void setCustomName(@Nullable Component name) {
        customName = name;
        setChanged();
    }

    @Override public Component getName() {
        return customName != null ? customName : getBlockState().getBlock().getName();
    }

    @Nullable
    @Override public Component getCustomName() { return customName; }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        if (customName != null) tag.putString(CUSTOM_NAME_TAG, Component.Serializer.toJson(customName));
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        customName = tag.contains(CUSTOM_NAME_TAG, Tag.TAG_STRING)
                ? Component.Serializer.fromJson(tag.getString(CUSTOM_NAME_TAG)) : null;
    }

    @Override public CompoundTag getUpdateTag() { return saveWithoutMetadata(); }

    @Nullable
    @Override public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
