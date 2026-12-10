package com.huanghuang.rsintegration.mods.quark;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.DistExecutor;

import java.util.function.Supplier;

/**
 * 夸克模组垂直切片：只接管台阶转方块这一条逻辑合成。
 *
 * <p>该配方是共享的 {@code CustomRecipe}，没有固定材料列表，既不属于任何机器，
 * 也不应进入通用配方目录的产物索引。模组级识别、映射重建和执行特化都留在这里，
 * 公共 crafting 层只通过 {@code ModRecipeHandler} / {@code DynamicTargetRecipeProvider}
 * 两个既有扩展点接入。</p>
 */
public final class QuarkRSModule implements IModIntegration {
    public static final QuarkRSModule INSTANCE = new QuarkRSModule();

    private QuarkRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_QUARK;
    }

    @Override
    public String modId() {
        return ModIds.QUARK;
    }

    @Override
    public void registerModType() {
        // 台阶转方块按普通工作台逻辑执行，不注册可绑定机器类型。
    }

    @Override
    public void registerBindingTargets() {
        // 无机器绑定目标。
    }

    @Override
    public void registerRecipeHandler() {
        ModRecipeHandlers.register(new QuarkSlabToBlockRecipeHandler());
        SlabToBlockDynamicTarget.register();
    }

    @Override
    public void registerNetworkPackets() {
        // 复用现有通用预览/执行协议。
    }

    @Override
    public void initCommon() {
        RSIntegrationMod.LOGGER.debug("Quark slab-to-block integration initialized.");
    }

    @Override
    public Supplier<DistExecutor.SafeRunnable> clientInitSupplier() {
        return () -> () -> {};
    }
}
