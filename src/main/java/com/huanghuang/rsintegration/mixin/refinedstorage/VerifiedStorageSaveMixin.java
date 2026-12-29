package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.storage.rs.VerifiedDataWriter;
import com.huanghuang.rsintegration.storage.rs.PatternVerifiedSave;
import com.refinedmods.refinedstorage.apiimpl.util.RSSavedData;
import net.minecraft.world.level.saveddata.SavedData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.File;

@Mixin(RSSavedData.class)
public abstract class VerifiedStorageSaveMixin implements PatternVerifiedSave {
    @Unique private boolean rsi$lastVerifiedWrite;
    @Unique private boolean rsi$checkpointRequired;

    @Override public void rsi$requirePatternSave() {
        // 正常关闭需要本轮写盘凭据，即使本次只恢复了未变化的库存。
        rsi$checkpointRequired = true;
        rsi$lastVerifiedWrite = false;
        ((SavedData) (Object) this).setDirty();
    }

    @Override public boolean rsi$patternSaveVerified() {
        return rsi$lastVerifiedWrite && !((SavedData) (Object) this).isDirty();
    }
    @Inject(method = "save(Ljava/io/File;)V", at = @At("HEAD"), cancellable = true)
    private void rsi$writeVerifiedStorage(File file, CallbackInfo ci) {
        if (!rsi$checkpointRequired && !RSStorageConfig.enabled(RSStorageConfig.VERIFY_SAVES)) { rsi$lastVerifiedWrite = false; return; }
        ci.cancel();
        SavedData data = (SavedData) (Object) this;
        boolean dirty = data.isDirty();
        VerifiedDataWriter.save(data, file);
        if (dirty) rsi$lastVerifiedWrite = !data.isDirty();
    }
}
