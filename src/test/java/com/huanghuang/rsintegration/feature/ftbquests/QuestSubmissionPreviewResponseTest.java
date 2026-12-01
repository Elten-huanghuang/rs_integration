package com.huanghuang.rsintegration.feature.ftbquests;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuestSubmissionPreviewResponseTest extends BootstrapTest {
    @BeforeEach
    void loadServerConfig() {
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
    }

    @AfterEach
    void unloadServerConfig() {
        RSIntegrationConfig.SERVER_SPEC.setConfig(null);
    }

    @Test
    void rejectedPreviewRetainsItsTargetAndBlocksExecutionAfterPacketRoundTrip() {
        long questId = 0x1234L;
        QuestSubmissionSnapshot snapshot = new QuestSubmissionSnapshot(questId, "测试任务",
                new ItemStack(Items.IRON_INGOT), false, false,
                QuestSubmissionEligibility.QUEST_NOT_STARTABLE, List.of(), List.of(), 0, false);
        Component message = Component.translatable("rsi.ftb_quest.error.not_eligible");
        PlanResponse failure = QuestSubmissionPreviewResponse.failure(questId, 2, snapshot, message);
        PlanResponse decoded = PlanResponsePacket.decodePayload(
                PlanResponsePacket.encodePayload(failure, 0L)).plan();

        assertFalse(decoded.success());
        assertTrue(decoded.executionBlocked());
        assertFalse(decoded.canConfirmExecution());
        assertEquals(questId, QuestSubmissionTargetIds.questId(
                ResourceLocation.tryParse(decoded.recipeId())));
        assertEquals("测试任务", decoded.targetName());
        assertTrue(ItemStack.isSameItemSameTags(snapshot.icon(), decoded.targetResult()));
        assertEquals(message, decoded.modWarnings().get(0));
        assertEquals(2, decoded.repeatCount());
    }

    @ParameterizedTest
    @CsvSource({"10_000, 10_000", "10_000, 10_001", "512, 10_000", "2_147_483_647, 2_147_483_647"})
    void questPreviewAndExecutePacketsUseTheSameLimitAsCrafting(int limit, int requested) {
        RSIntegrationConfig.REPEAT_COUNT_MAX.set(limit);
        int expected = Math.min(limit, requested);
        for (boolean preview : new boolean[] {true, false}) {
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                QuestSubmissionRequestPacket.encode(new QuestSubmissionRequestPacket(7L, preview, requested), buffer);
                QuestSubmissionRequestPacket decoded = QuestSubmissionRequestPacket.decode(buffer);
                buffer.clear();
                QuestSubmissionRequestPacket.encode(decoded, buffer);
                assertEquals(7L, buffer.readLong());
                assertEquals(preview, buffer.readBoolean());
                assertEquals(expected, buffer.readVarInt());
            } finally {
                buffer.release();
            }
        }

        PlanResponse failure = QuestSubmissionPreviewResponse.failure(7L, requested, null,
                Component.translatable("rsi.plan.failure.internal_error"));
        assertEquals(expected, failure.repeatCount());
    }

    @Test
    void unavailableQuestStillReturnsADisplayableFailureWithTheRequestedQuestId() {
        PlanResponse failure = QuestSubmissionPreviewResponse.failure(7L, 1, null,
                Component.translatable("rsi.plan.failure.internal_error"));
        assertTrue(QuestSubmissionTargetIds.isQuestSubmission(
                ResourceLocation.tryParse(failure.recipeId())));
        assertTrue(failure.executionBlocked());
        assertFalse(failure.targetName().isBlank());
        assertFalse(failure.modWarnings().isEmpty());
    }
}
