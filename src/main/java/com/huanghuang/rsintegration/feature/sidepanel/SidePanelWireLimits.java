package com.huanghuang.rsintegration.feature.sidepanel;

/** 侧栏协议共享的字节上限，不依赖页表或编解码实现。 */
final class SidePanelWireLimits {
    static final int PAGE_BYTES = 240 * 1024;
    static final int FRAGMENT_BYTES = 64 * 1024;
    static final int MAX_ROW_BYTES = 8 * 1024 * 1024;

    private SidePanelWireLimits() {}
}
