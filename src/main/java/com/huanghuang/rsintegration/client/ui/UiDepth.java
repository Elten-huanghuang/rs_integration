package com.huanghuang.rsintegration.client.ui;

/** 相对当前界面的深度偏移。物品模型位于 +150，数量等装饰位于 +200，浮层应高于两者，避免清空宿主深度缓冲。 */
public final class UiDepth {
    private UiDepth() {}

    public static final int ABOVE_ITEMS = 300;
    public static final int DIALOG = 350;
    public static final int PROGRESS = 500;
    public static final int PROGRESS_SETTINGS = PROGRESS + ABOVE_ITEMS;
    // 预览搜索结果和临时消息的深度分别为 +1500 和 +1600。
    public static final int THEME = 1900;
}
