package com.huanghuang.rsintegration.mods.cthulhucreatures;

import com.huanghuang.rsintegration.crafting.MaterialAccountView;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit.MockEnv;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.mockEnv;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.setField;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FleshAltarBatchDelegateTest extends BootstrapTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void privateRecoveryRefundsOnlyRetrievedInputsOnce(boolean partiallyConsumed) {
        var f = new Fixture(true);
        assertTrue(f.delegate.startSingleOperation(f.env.player()));
        assertEquals(3, f.inventory.getItem(0).getCount());
        assertEquals(2, f.inventory.getItem(1).getCount());
        if (partiallyConsumed) {
            f.inventory.removeItem(0, 2);
            f.inventory.removeItem(1, 2);
        }

        f.delegate.recover(f.env.player(), partiallyConsumed ? "failure" : "cancelled");
        f.delegate.recover(f.env.player(), "repeat");

        assertTrue(f.inventory.isEmpty());
        assertTrue(f.delegate.physicalFailureCleanupCompleted());
        assertEquals(partiallyConsumed ? List.of(1) : List.of(3, 2),
                f.delegate.failureRecoveredInputs().stream().map(ItemStack::getCount).toList());
        var refunded = ArgumentCaptor.forClass(ItemStack.class);
        verify(f.account, times(partiallyConsumed ? 1 : 2)).add(refunded.capture());
        assertEquals(partiallyConsumed ? List.of(1) : List.of(3, 2),
                refunded.getAllValues().stream().map(ItemStack::getCount).toList());
        assertEquals(Items.IRON_INGOT, refunded.getAllValues().get(0).getItem());
    }

    @Test
    void rejectedStartRefundsCommittedInputsWithoutLeavingAnythingToRecover() {
        var f = new Fixture(false);
        assertFalse(f.delegate.startSingleOperation(f.env.player()));
        f.delegate.recover(f.env.player(), "rejected");
        assertTrue(f.inventory.isEmpty());
        var refunded = ArgumentCaptor.forClass(ItemStack.class);
        verify(f.account, times(2)).add(refunded.capture());
        assertEquals(List.of(3, 2), refunded.getAllValues().stream().map(ItemStack::getCount).toList());
    }

    private static final class Fixture {
        final BlockEntity machine = mock(BlockEntity.class);
        final SimpleContainer inventory = new SimpleContainer(3);
        final MaterialAccountView account = mock(MaterialAccountView.class);
        final FleshAltarBatchDelegate delegate = new FleshAltarBatchDelegate();
        final MockEnv env = mockEnv().withBlockEntity(BlockPos.ZERO, machine);

        Fixture(boolean recipeMatches) {
            var endpoint = mock(CraftStorageEndpoint.class);
            Recipe<?> recipe = mock(Recipe.class);
            when(recipe.getId()).thenReturn(ResourceLocation.parse("test:flesh_altar"));
            doReturn(RecipeType.CRAFTING).when(recipe).getType();
            doReturn(recipeMatches ? Optional.of(recipe) : Optional.empty()).when(env.recipes())
                    .getRecipeFor(eq(RecipeType.CRAFTING), any(), eq(env.level()));
            when(account.belongsTo(env.player())).thenReturn(true);
            when(account.usesEndpoint(endpoint)).thenReturn(true);
            when(account.usable()).thenReturn(true);
            when(account.heldMaterials()).thenReturn(Map.of(
                    StackKey.plain(Items.IRON_INGOT), 3L,
                    StackKey.plain(Items.GOLD_INGOT), 2L));
            when(account.ensure(any(), any(), eq(env.player()))).thenReturn(true);
            when(account.take(any(), anyInt())).thenAnswer(call -> {
                ItemStack stack = call.getArgument(0);
                int count = call.getArgument(1);
                return StorageOperationResult.extracted(StorageOperationMode.PERFORM, count,
                        List.of(stack.copyWithCount(count)));
            });
            delegate.setStorageEndpoint(endpoint);
            delegate.setMaterialAccess(new MaterialAccess(account));
            // 直接接好委托的准备结果，实际启动、装槽和回收走生产入口。
            setField(delegate, "myLevel", env.level());
            setField(delegate, "myDim", Level.OVERWORLD);
            setField(delegate, "myPos", BlockPos.ZERO);
            setField(delegate, "recipe", recipe);
            setField(delegate, "machine", machine);
            setField(delegate, "inventory", inventory);
            setField(delegate, "specs", List.of(
                    new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 3),
                    new IngredientSpec(Ingredient.of(Items.GOLD_INGOT), 2)));
            setField(delegate, "result", new ItemStack(Items.DIAMOND));
        }
    }
}
