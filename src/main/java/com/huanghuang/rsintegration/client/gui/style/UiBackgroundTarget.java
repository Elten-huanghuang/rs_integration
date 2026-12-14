package com.huanghuang.rsintegration.client.gui.style;

/**
 * 界面背景的独立绑定目标：递归合成、控制中心及各独立弹窗各自持久保存背景绑定。
 */
public enum UiBackgroundTarget {
    PLAN("rsi.bg.target.plan"),
    CONTROL_CENTER("rsi.bg.target.control_center"),
    APOTH_SPAWNER("rsi.bg.target.apoth_spawner"),
    AETHERWORKS_ANVIL("rsi.bg.target.aetherworks_anvil"),
    AUTO_EAT("rsi.bg.target.auto_eat");

    private final String translationKey;

    UiBackgroundTarget(String translationKey) {
        this.translationKey = translationKey;
    }

    public String translationKey() {
        return translationKey;
    }
}
