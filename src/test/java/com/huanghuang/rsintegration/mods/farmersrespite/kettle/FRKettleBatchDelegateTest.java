package com.huanghuang.rsintegration.mods.farmersrespite.kettle;

import com.huanghuang.rsintegration.crafting.MaterialAccountView;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.mods.farmersrespite.kettle.FRKettleRecipeSupport.Bottling;
import com.huanghuang.rsintegration.mods.farmersrespite.kettle.FRKettleRecipeSupport.Brewing;
import com.huanghuang.rsintegration.reflection.probes.FRReflection;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.mockEnv;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class FRKettleBatchDelegateTest extends BootstrapTest {
    public interface Heated {
        boolean isHeated();
    }

    @Test
    void occupiedKettleReturnsInputsToTaskExactlyOnceWithoutInsertingIntoPublicStorage() {
        var machine = mock(BlockEntity.class, withSettings().extraInterfaces(Heated.class));
        when(((Heated) machine).isHeated()).thenReturn(true);
        var slots = new ItemStackHandler(5);
        slots.setStackInSlot(0, new ItemStack(Items.CARROT));
        when(machine.getCapability(ForgeCapabilities.ITEM_HANDLER)).thenReturn(LazyOptional.of(() -> slots));
        when(machine.getCapability(ForgeCapabilities.FLUID_HANDLER)).thenReturn(LazyOptional.of(() -> mock(IFluidHandler.class)));
        var env = mockEnv().withBlockEntity(BlockPos.ZERO, machine);
        var id = ResourceLocation.parse("test:tea");
        var recipe = mock(Recipe.class);
        when(recipe.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.SUGAR)));
        doReturn(Optional.of(recipe)).when(env.recipes()).byKey(id);
        var output = new Bottling(new ItemStack(Items.GLASS_BOTTLE), new ItemStack(Items.HONEY_BOTTLE));
        var brewing = new Brewing(FluidStack.EMPTY, FluidStack.EMPTY, null, output);
        var account = mock(MaterialAccountView.class);
        var endpoint = mock(CraftStorageEndpoint.class);
        when(account.belongsTo(env.player())).thenReturn(true);
        when(account.usesEndpoint(endpoint)).thenReturn(true);
        when(account.usable()).thenReturn(true);
        when(account.heldMaterials()).thenReturn(Map.of(StackKey.plain(Items.SUGAR), 1L,
                StackKey.plain(Items.GLASS_BOTTLE), 1L));
        when(account.take(any(), eq(1))).thenAnswer(call -> StorageOperationResult.extracted(
                StorageOperationMode.PERFORM, 1, List.of(call.<ItemStack>getArgument(0))));
        when(endpoint.insert(eq(env.player()), any(), eq(false))).thenAnswer(call -> StorageOperationResult.inserted(
                StorageOperationMode.PERFORM, call.getArgument(1), ItemStack.EMPTY));

        var oldMachine = FRReflection.kettleBEClass;
        var oldRecipe = FRReflection.kettleRecipeClass;
        try (var tickets = mockStatic(ForcedChunkTicketManager.class);
             var plans = mockStatic(FRKettleRecipeSupport.class)) {
            FRReflection.kettleBEClass = Heated.class;
            FRReflection.kettleRecipeClass = Recipe.class;
            plans.when(() -> FRKettleRecipeSupport.brewing(recipe, env.recipes())).thenReturn(brewing);
            var kettle = new FRKettleBatchDelegate();
            assertTrue(kettle.validateAndInit(env.player(), id, null, BlockPos.ZERO));
            kettle.setStorageEndpoint(endpoint);
            kettle.setMaterialAccess(new MaterialAccess(account));
            assertFalse(kettle.startSingleOperation(env.player()));
            kettle.cleanup(env.player());
            assertTrue(ItemStack.matches(new ItemStack(Items.CARROT), slots.getStackInSlot(0)));
            var refunds = ArgumentCaptor.forClass(ItemStack.class);
            verify(account, times(2)).add(refunds.capture());
            assertEquals(List.of(Items.SUGAR, Items.GLASS_BOTTLE),
                    refunds.getAllValues().stream().map(ItemStack::getItem).toList());
            verify(endpoint, never()).insert(eq(env.player()), any(), eq(false));
        } finally {
            FRReflection.kettleBEClass = oldMachine;
            FRReflection.kettleRecipeClass = oldRecipe;
        }
    }
}
