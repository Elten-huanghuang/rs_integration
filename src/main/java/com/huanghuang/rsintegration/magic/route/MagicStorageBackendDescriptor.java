package com.huanghuang.rsintegration.magic.route;

import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.magic.MagicResourceNetworkPool;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.Set;

/**
 * 一个存储后端的声明与工厂。
 *
 * <p>支持范围由 {@link #supportedKinds()} 显式声明，不靠「现在能不能读出来」反推：
 * 暂时读不出的资源会被误判成不支持，进而静默少算。{@link MagicResourceRouter}
 * 只持有描述符，真正访问库存时才用 {@link #instantiate} 生成实例。</p>
 */
public interface MagicStorageBackendDescriptor extends MagicBackendInfo {
    /**
     * 为一次操作生成后端实例。
     *
     * <p>返回值只对当前 {@code scope} 有效；调用方不应长期缓存。</p>
     */
    MagicStorageBackend instantiate(MagicScope scope);
}
