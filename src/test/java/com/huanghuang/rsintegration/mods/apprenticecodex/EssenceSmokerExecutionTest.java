package com.huanghuang.rsintegration.mods.apprenticecodex;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class EssenceSmokerExecutionTest extends BootstrapTest {
    @Test
    void batchSizingRespectsEnabledInputBufferLimit() {
        var spec = RSIntegrationConfig.SERVER_SPEC;
        var config = CommentedConfig.inMemory();
        spec.setConfig(config);
        try {
            RSIntegrationConfig.ENABLE_APPRENTICE_CODEX_INPUT_BUFFER.set(true);
            RSIntegrationConfig.APPRENTICE_CODEX_INPUT_BUFFER_LIMIT.set(4);
            var delegate = new ApprenticeCodexEssenceSmokerBatchDelegate();

            assertEquals(4, delegate.prepareFlatBatch(16));
            assertEquals(4, delegate.preferredParallelBatchSize(16, 2));
            assertEquals(2, delegate.preferredParallelBatchSize(4, 2));

            RSIntegrationConfig.ENABLE_APPRENTICE_CODEX_INPUT_BUFFER.set(false);
            assertEquals(8, delegate.prepareFlatBatch(16));
            assertEquals(8, delegate.preferredParallelBatchSize(16, 2));
        } finally {
            spec.setConfig(null);
        }
    }

    @Test
    void roundsCatalystsByPhysicalFurnaceLoads() {
        assertEquals(1, ApprenticeCodexRecipeHandler.requiredCatalystCount(8));
        assertEquals(2, ApprenticeCodexRecipeHandler.requiredCatalystCount(9));
        assertEquals(2, ApprenticeCodexRecipeHandler.requiredCatalystCountLong(16));
        assertEquals(3, ApprenticeCodexRecipeHandler.requiredCatalystCountLong(17));
    }

    @Test
    void startRejectionBeforeLoadingLeavesTheOccupiedChamberUntouched() {
        var catalyst = new ItemStack(Items.AMETHYST_SHARD);
        var result = EssenceSmokerLoad.start(catalyst, List.of(new ItemStack(Items.IRON_INGOT)),
                () -> false, stack -> fail("拒绝后不能继续装料"),
                () -> fail("拒绝后不能点火"), () -> fail("不能回收机器原有物品"),
                () -> fail("不能回收机器原有催化剂"));
        assertFalse(result.started());
        assertTrue(result.completeRecovery());
        assertTrue(result.recovered().isEmpty());
    }

    @Test
    void partialLoadingFailureRecoversExactStacksOnce() {
        var catalyst = tagged(new ItemStack(Items.AMETHYST_SHARD), 1);
        var first = tagged(new ItemStack(Items.IRON_INGOT), 7);
        var second = tagged(new ItemStack(Items.IRON_INGOT), 11);
        var physical = new ArrayDeque<ItemStack>();
        var result = EssenceSmokerLoad.start(catalyst, List.of(first, second),
                () -> { physical.add(catalyst.copy()); return true; },
                stack -> {
                    if (physical.size() > 1) return false;
                    physical.add(stack);
                    return true;
                }, () -> fail("装料失败后不能点火"), physical::removeLast, physical::removeLast);
        assertFalse(result.started());
        assertTrue(result.completeRecovery());
        assertTrue(physical.isEmpty());
        assertEquals(3, result.recovered().size());
        assertTrue(ItemStack.matches(second, result.recovered().get(0)));
        assertTrue(ItemStack.matches(first, result.recovered().get(1)));
        assertTrue(ItemStack.matches(catalyst, result.recovered().get(2)));
    }

    @Test
    void missingPhysicalInputCannotBeClaimedAsRecovered() {
        var catalyst = new ItemStack(Items.AMETHYST_SHARD);
        var input = new ItemStack(Items.IRON_INGOT);
        var result = EssenceSmokerLoad.start(catalyst, List.of(input), () -> true,
                stack -> true, () -> false, () -> ItemStack.EMPTY, catalyst::copy);
        assertFalse(result.started());
        assertFalse(result.completeRecovery());
        assertEquals(1, result.recovered().size());
        assertTrue(ItemStack.matches(catalyst, result.recovered().get(0)));
    }

    private static ItemStack tagged(ItemStack stack, int identity) {
        stack.getOrCreateTag().putInt("test_identity", identity);
        return stack;
    }
}
