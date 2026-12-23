package com.huanghuang.rsintegration.client.ui;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SceneHudPromptTest extends BootstrapTest {
    @Test
    void promptUsesStableVanillaHotbarAnchorAcrossGuiScales() {
        assertEquals(441, SceneHud.promptTop(540, 39));
        assertEquals(861, SceneHud.promptTop(960, 39));
        assertEquals(981, SceneHud.promptTop(1080, 39));
        assertEquals(6, SceneHud.promptTop(80, 74));
    }
}
