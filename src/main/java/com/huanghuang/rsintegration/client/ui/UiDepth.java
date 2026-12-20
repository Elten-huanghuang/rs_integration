package com.huanghuang.rsintegration.client.ui;

/**
 * Relative offsets from the current screen pose. Minecraft draws item models at
 * +150 and their decorations at +200. Leave room above both without clearing
 * the host screen's depth buffer or splitting the batch for every item.
 */
public final class UiDepth {
    private UiDepth() {}

    public static final int ABOVE_ITEMS = 300;
    public static final int DIALOG = 350;
    public static final int PROGRESS = 500;
    public static final int PROGRESS_SETTINGS = PROGRESS + ABOVE_ITEMS;
    // The preview's search results and transient messages use +1500 and +1600.
    public static final int THEME = 1900;
}
