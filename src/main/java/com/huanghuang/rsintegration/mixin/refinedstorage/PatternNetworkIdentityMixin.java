package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import com.huanghuang.rsintegration.storage.rs.PatternNetworkIdentity;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.apiimpl.network.Network;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import javax.annotation.Nullable;
import java.util.UUID;

/** 在实际原生网络 NBT 保存稳定身份，未用样板的普通网络不生成任何标识。 */
@Mixin(value = Network.class, remap = false)
public abstract class PatternNetworkIdentityMixin implements PatternNetworkIdentity {
    @Unique private static final String RSI_PATTERN_NETWORK = "RSI_PatternOwnership";
    @Unique @Nullable private UUID rsi$anchor;
    @Unique @Nullable private UUID rsi$checkpoint;
    @Unique private boolean rsi$damagedAnchor;

    @Override public @Nullable UUID rsi$patternAnchor() { return rsi$anchor; }
    @Override public @Nullable UUID rsi$patternCheckpoint() { return rsi$checkpoint; }
    @Override public @Nullable UUID rsi$ensurePatternAnchor() {
        if (rsi$damagedAnchor) return null;
        if (rsi$anchor == null) {
            rsi$anchor = UUID.randomUUID();
            ((INetwork) (Object) this).markDirty();
        }
        return rsi$anchor;
    }
    @Override public void rsi$setPatternCheckpoint(UUID checkpoint) {
        rsi$checkpoint = checkpoint;
        ((INetwork) (Object) this).markDirty();
    }

    @Inject(method = "readFromNbt", at = @At("RETURN"), require = 1)
    private void rsi$readPatternIdentity(CompoundTag tag, CallbackInfoReturnable<INetwork> cir) {
        rsi$anchor = null;
        rsi$checkpoint = null;
        rsi$damagedAnchor = false;
        if (!tag.contains(RSI_PATTERN_NETWORK)) return;
        CompoundTag ownership = tag.getCompound(RSI_PATTERN_NETWORK);
        if (!ownership.hasUUID("anchor")) {
            rsi$damagedAnchor = true;
            return;
        }
        rsi$anchor = ownership.getUUID("anchor");
        if (ownership.hasUUID("checkpoint")) rsi$checkpoint = ownership.getUUID("checkpoint");
        OwnedPatternTasks.noteLoadedNetwork((INetwork) (Object) this);
    }

    @WrapMethod(method = "writeToNbt", require = 1)
    private CompoundTag rsi$writePatternIdentity(CompoundTag tag, Operation<CompoundTag> original) {
        if (rsi$anchor == null) {
            CompoundTag result = original.call(tag);
            if (rsi$damagedAnchor) result.put(RSI_PATTERN_NETWORK, new CompoundTag());
            return result;
        }
        var network = (INetwork) (Object) this;
        CompoundTag result = OwnedPatternTasks.serializeNetwork(network, () -> original.call(tag));
        CompoundTag ownership = new CompoundTag();
        ownership.putUUID("anchor", rsi$anchor);
        if (rsi$checkpoint != null) ownership.putUUID("checkpoint", rsi$checkpoint);
        result.put(RSI_PATTERN_NETWORK, ownership);
        OwnedPatternTasks.recordNetworkCheckpoint(network, rsi$checkpoint);
        return result;
    }
}
