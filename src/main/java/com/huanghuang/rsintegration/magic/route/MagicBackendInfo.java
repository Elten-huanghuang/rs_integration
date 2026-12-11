package com.huanghuang.rsintegration.magic.route;

import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.Set;

/** 魔法存储后端元数据描述契约，位于 MagicStorageBackend 与 MagicStorageBackendDescriptor 之下。 */
public interface MagicBackendInfo {
    ResourceLocation id();

    Set<MagicResourceKind> supportedKinds();

    int priority();

    boolean ownsScope(MagicScope scope);

    Channel channel(MagicResourceKind kind);

    default boolean supports(MagicResourceKind kind) {
        return supportedKinds().contains(kind);
    }

    @Nullable
    default MagicResourceKind unsupportedViolation(MagicResourceKind kind) {
        return supports(kind) ? null : kind;
    }
}
