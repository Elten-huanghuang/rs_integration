package com.huanghuang.rsintegration.mods.youkaishomecoming.cooking;

import com.electronwill.nightconfig.toml.TomlParser;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.reflection.probes.YHKReflection;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Optional;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.mockEnv;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class CookingPotDrainTest extends BootstrapTest {
    @ParameterizedTest
    @CsvSource({"true, 64", "false, 1"})
    void obsoleteBufferOptionsAreRemovedWithoutChangingOtherSettings(boolean enabled, int limit) {
        var config = new TomlParser().parse("""
                [integrations]
                enableYoukaisHomecomingCookingPotInputBuffer = %b
                youkaisHomecomingCookingPotInputBufferLimit = %d
                enableYoukaisHomecomingSteamerInputBuffer = false
                youkaisHomecomingSteamerInputBufferLimit = 17
                """.formatted(enabled, limit));

        RSIntegrationConfig.SERVER_SPEC.correct(config);

        assertTrue(RSIntegrationConfig.SERVER_SPEC.isCorrect(config));
        assertFalse(config.contains("integrations.enableYoukaisHomecomingCookingPotInputBuffer"));
        assertFalse(config.contains("integrations.youkaisHomecomingCookingPotInputBufferLimit"));
        assertFalse(config.<Boolean>get("integrations.enableYoukaisHomecomingSteamerInputBuffer"));
        assertEquals(17, config.<Integer>get("integrations.youkaisHomecomingSteamerInputBufferLimit").intValue());
        assertFalse(new SmallPotBatchDelegate().supportsInputBuffer());
        assertFalse(new ShortPotBatchDelegate().supportsInputBuffer());
        assertFalse(new LargePotBatchDelegate().supportsInputBuffer());
    }

    @ParameterizedTest
    @CsvSource({"2, 0, 2, false", "2, 1, 1, false", "0, 0, 0, true", "2, 2, 0, true"})
    void capabilityFallbackRequiresAnEmptyPot(
            int oldOutput, int extractionLimit, int oldRemaining, boolean starts) {
        var pot = new CapabilityPot(extractionLimit);
        pot.inventory.setStackInSlot(1, new ItemStack(Items.APPLE, oldOutput));
        var env = mockEnv().withBlockEntity(BlockPos.ZERO, pot);
        when(env.level().getBlockState(BlockPos.ZERO)).thenReturn(Blocks.FURNACE.defaultBlockState());
        var id = ResourceLocation.parse("test:cooking_pot");
        Recipe<?> recipe = mock(Recipe.class);
        doReturn(Optional.of(recipe)).when(env.recipes()).byKey(id);
        var delegate = new CookingPotBatchDelegate() {
            @Override protected void refundToStorageOrPlayer(ItemStack stack) {}
        };
        delegate.setStorageEndpoint(mock(CraftStorageEndpoint.class));
        ModList mods = mock(ModList.class);
        try (var loading = mockStatic(ModList.class);
             var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            loading.when(ModList::get).thenReturn(mods);
            Class<?> previousPot = YHKReflection.cookingBEClass;
            Class<?> previousRecipe = YHKReflection.potCookingRecipeClass;
            try {
                YHKReflection.cookingBEClass = CapabilityPot.class;
                YHKReflection.potCookingRecipeClass = Recipe.class;
                assertTrue(delegate.validateAndInit(env.player(), id, null, BlockPos.ZERO));
                assertEquals(starts, delegate.startPreparedOperation(
                        env.player(), List.of(new ItemStack(Items.CARROT)), null));
                assertEquals(oldRemaining, pot.inventory.getStackInSlot(1).getCount());
                assertEquals(starts ? 1 : 0, pot.inventory.getStackInSlot(0).getCount());
            } finally {
                YHKReflection.cookingBEClass = previousPot;
                YHKReflection.potCookingRecipeClass = previousRecipe;
            }
        }
    }

    private static final class CapabilityPot extends BlockEntity {
        final ItemStackHandler inventory;

        CapabilityPot(int extractionLimit) {
            super(BlockEntityType.FURNACE, BlockPos.ZERO, Blocks.FURNACE.defaultBlockState());
            inventory = new ItemStackHandler(2) {
                @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
                    return super.extractItem(slot, Math.min(amount, extractionLimit), simulate);
                }
            };
        }

        @Override public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction side) {
            return ForgeCapabilities.ITEM_HANDLER == cap ? LazyOptional.of(() -> inventory).cast()
                    : super.getCapability(cap, side);
        }

        public boolean isHeated(Level level, BlockPos pos) { return true; }

        public boolean tryAddItem(ItemStack stack, boolean simulate) {
            return inventory.insertItem(0, stack, simulate).isEmpty();
        }
    }
}
