package com.huanghuang.rsintegration.mods.youkaishomecoming.steamer;

import com.huanghuang.rsintegration.reflection.probes.YHKReflection;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.mockEnv;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class SteamerBatchDelegateTest extends BootstrapTest {
    private static final BlockPos POT = new BlockPos(4, 65, 7);
    private static final BlockPos LID = POT.above();
    private static final ResourceLocation RECIPE = ResourceLocation.parse("youkaishomecoming:test_steaming");

    @Test
    void startsOnlyWithHeatAtThePotBelowTheBinding() {
        TestPot cold = new HeatPot(pos -> false);
        assertFalse(startFromLid(cold));
        assertTrue(cold.rack.input.isEmpty());

        TestPot hot = new HeatPot(POT::equals);
        assertTrue(startFromLid(hot));
        assertEquals(Items.POTATO, hot.rack.input.getItem());
    }

    @Test
    void missingMethodThrownExceptionAndNonBooleanResultLeaveInputsUntouched() {
        List<TestPot> pots = List.of(new TestPot(), new HeatPot(pos -> {
            throw new IllegalStateException("热源不可用");
        }), new NonBooleanPot());
        for (TestPot pot : pots) {
            assertFalse(startFromLid(pot), pot.getClass().getSimpleName());
            assertTrue(pot.rack.input.isEmpty());
        }
    }

    @Test
    void missingMachineContextRejectsStart() {
        var delegate = new SteamerBatchDelegate();
        assertFalse(delegate.startPreparedOperation(mock(ServerPlayer.class), material(), null));
    }

    private static boolean startFromLid(TestPot pot) {
        var env = mockEnv().withBlockEntity(POT, pot);
        when(env.level().hasChunkAt(LID)).thenReturn(true);
        when(env.level().getBlockState(POT)).thenReturn(Blocks.FURNACE.defaultBlockState());
        when(env.level().getBlockState(LID)).thenReturn(Blocks.STONE.defaultBlockState());
        doReturn(Optional.of(mock(AbstractCookingRecipe.class))).when(env.recipes()).byKey(RECIPE);
        var delegate = spy(new SteamerBatchDelegate());
        doReturn(ResourceLocation.parse("youkaishomecoming:steamer_lid")).when(delegate).blockIdAt(LID);
        doReturn(ResourceLocation.parse("youkaishomecoming:steamer_pot")).when(delegate).blockIdAt(POT);
        ModList mods = mock(ModList.class);
        try (var loading = mockStatic(ModList.class);
             var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            loading.when(ModList::get).thenReturn(mods);
            Class<?> previous = YHKReflection.steamerBEClass;
            try {
                YHKReflection.steamerBEClass = TestPot.class;
                assertTrue(delegate.validateAndInit(env.player(), RECIPE, null, LID));
                return delegate.startPreparedOperation(env.player(), material(), null);
            } finally {
                YHKReflection.steamerBEClass = previous;
            }
        }
    }

    private static List<ItemStack> material() {
        return List.of(new ItemStack(Items.POTATO));
    }

    // 用本地假机器模拟启动时的热源和装料契约，不需要加载可选模组。
    private static class TestPot extends BlockEntity {
        private final TestRack rack = new TestRack();
        @SuppressWarnings("unused")  // 由蒸笼读取机架列表。
        private final List<TestRack> racks = List.of(rack);

        TestPot() {
            super(BlockEntityType.FURNACE, POT, Blocks.FURNACE.defaultBlockState());
        }
    }

    private interface HeatCheck {
        default boolean isHeated(Level level, BlockPos pos) {
            return heat().test(pos);
        }

        Predicate<BlockPos> heat();
    }

    private static final class HeatPot extends TestPot implements HeatCheck {
        private final Predicate<BlockPos> heat;

        HeatPot(Predicate<BlockPos> heat) {
            this.heat = heat;
        }

        @Override
        public Predicate<BlockPos> heat() {
            return heat;
        }
    }

    private static final class NonBooleanPot extends TestPot {
        public String isHeated(Level level, BlockPos pos) {
            return "true";
        }
    }

    private static final class TestRack {
        private ItemStack input = ItemStack.EMPTY;

        public boolean tryAddItem(TestPot pot, Level level, ItemStack stack) {
            input = stack;
            return true;
        }
    }
}
