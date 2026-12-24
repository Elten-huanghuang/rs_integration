package com.huanghuang.rsintegration.feature.resonance.magic;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ResonantSourceTransferMathTest extends BootstrapTest {
    @Test
    void longTargetSpaceRemainsAvailableAfterIntValueSaturates() {
        assertEquals(Integer.MAX_VALUE, ResonantSourceTransferMath.transferRate(
                Integer.MAX_VALUE, Integer.MAX_VALUE, 21_000_000_000L,
                Long.MAX_VALUE, Integer.MAX_VALUE));
    }

    @Test
    void requestedAmountCapsTheNativeTransferRate() {
        assertEquals(250, ResonantSourceTransferMath.transferRate(
                Integer.MAX_VALUE, Integer.MAX_VALUE, 21_000_000_000L,
                Long.MAX_VALUE, 250));
    }

    @Nested
    class SelfDrop {
        @Test
        void staticLootTablesForOptionalMagicBlocksAreRemoved() {
            ClassLoader cl = ResonantSourceTransferMathTest.class.getClassLoader();
            assertNull(cl.getResourceAsStream("data/rs_integration/loot_tables/blocks/resonant_mana_pool.json"));
            assertNull(cl.getResourceAsStream("data/rs_integration/loot_tables/blocks/resonant_source_tank.json"));
        }

        @Test
        void normalMiningDropsBlockItemAndExplosionUsesSurvivesExplosionRule() {
            Block block = mock(Block.class);
            when(block.asItem()).thenReturn(Items.DIAMOND_BLOCK);
            BlockState state = mock(BlockState.class);
            when(state.getBlock()).thenReturn(block);
            ServerLevel level = mock(ServerLevel.class);
            RandomSource random = mock(RandomSource.class);
            when(level.getRandom()).thenReturn(random);

            List<ItemStack> mined = ResonantMagicBlockMarker.selfDrop(state, new LootParams.Builder(level));
            assertEquals(1, mined.size());
            assertTrue(mined.get(0).is(Items.DIAMOND_BLOCK));

            when(random.nextFloat()).thenReturn(0.2F, 0.5F);
            LootParams.Builder exploded = new LootParams.Builder(level)
                    .withOptionalParameter(LootContextParams.EXPLOSION_RADIUS, 4.0F);
            assertEquals(1, ResonantMagicBlockMarker.selfDrop(state, exploded).size());
            assertTrue(ResonantMagicBlockMarker.selfDrop(state, exploded).isEmpty());
        }

        @Test
        void airBlockItemDropsNothing() {
            Block block = mock(Block.class);
            when(block.asItem()).thenReturn(Items.AIR);
            BlockState state = mock(BlockState.class);
            when(state.getBlock()).thenReturn(block);
            ServerLevel level = mock(ServerLevel.class);

            assertTrue(ResonantMagicBlockMarker.selfDrop(state, new LootParams.Builder(level)).isEmpty());
        }
    }
}
