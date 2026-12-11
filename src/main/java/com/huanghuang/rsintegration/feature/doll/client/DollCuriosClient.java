package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.core.RsiItems;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import top.theillusivec4.curios.api.client.CuriosRendererRegistry;

/** 仅在 Curios 已加载时通过反射触发的客户端饰品渲染器注册类。 */
@OnlyIn(Dist.CLIENT)
public final class DollCuriosClient {

    private DollCuriosClient() {}

    public static void register() {
        CuriosRendererRegistry.register(RsiItems.HUANG_LOVE_DOLL.get(), DollCurioRenderer::new);
    }
}
