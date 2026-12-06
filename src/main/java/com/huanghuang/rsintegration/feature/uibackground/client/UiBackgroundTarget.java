package com.huanghuang.rsintegration.feature.uibackground.client;

/**
 * 界面背景的独立绑定目标：递归合成独立配置，控制中心三页（计划列表、运行监控、绑定机器）共用一套配置。
 */
public enum UiBackgroundTarget {
    PLAN("rsi.bg.target.plan"),
    CONTROL_CENTER("rsi.bg.target.control_center");

    private final String translationKey;

    UiBackgroundTarget(String translationKey) {
        this.translationKey = translationKey;
    }

    public String translationKey() {
        return translationKey;
    }
}
