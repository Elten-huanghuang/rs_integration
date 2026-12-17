package com.huanghuang.rsintegration.feature.ftbquests.client;

import com.huanghuang.rsintegration.crafting.ui.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.ui.CraftingPlanPreferences;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionRequestPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;

/** 各配方浏览器首次打开任务时使用与计划页相同的材料来源。 */
public final class QuestSubmissionClient {
    private QuestSubmissionClient() {}

    public static void preview(long questId) {
        var sources = CraftingPlanPreferences.load(ClientPlanningPreferences.preferencesPath()).materialSources();
        NetworkHandler.CHANNEL.sendToServer(new QuestSubmissionRequestPacket(questId, true, 1, sources));
    }
}
