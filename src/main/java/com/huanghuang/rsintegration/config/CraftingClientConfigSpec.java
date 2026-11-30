package com.huanghuang.rsintegration.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.file.FileConfig;
import com.electronwill.nightconfig.core.utils.UnmodifiableConfigWrapper;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.config.IConfigSpec;

/** 在 Forge 首次加载和文件监听器校正配置之前处理旧主题。 */
public final class CraftingClientConfigSpec extends UnmodifiableConfigWrapper<ForgeConfigSpec>
        implements IConfigSpec<CraftingClientConfigSpec> {

    CraftingClientConfigSpec(ForgeConfigSpec spec) {
        super(spec);
    }

    public static boolean matches(IConfigSpec<?> actual, ForgeConfigSpec expected) {
        return actual == expected || actual instanceof CraftingClientConfigSpec client && client.config == expected;
    }

    @Override
    public void acceptConfig(CommentedConfig data) {
        boolean migrated = data != null && CraftingUiTheme.migrateLegacyTheme(data);
        config.acceptConfig(data);
        if (migrated && data instanceof FileConfig file) file.save();
    }

    @Override
    public boolean isCorrecting() { return config.isCorrecting(); }

    @Override
    public boolean isCorrect(CommentedConfig data) { return config.isCorrect(data); }

    @Override
    public int correct(CommentedConfig data) {
        boolean migrated = CraftingUiTheme.migrateLegacyTheme(data);
        return config.correct(data) + (migrated ? 1 : 0);
    }

    @Override
    public void afterReload() { config.afterReload(); }
}
