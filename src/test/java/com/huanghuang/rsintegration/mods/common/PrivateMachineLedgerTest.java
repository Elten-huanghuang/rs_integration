package com.huanghuang.rsintegration.mods.common;

import com.huanghuang.rsintegration.crafting.MaterialAccountView;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.mockEnv;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class PrivateMachineLedgerTest extends BootstrapTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void privateStartCannotTakeUnassignedPublicStock(boolean worldDrop) {
        var player = mockEnv().player();
        var endpoint = mock(CraftStorageEndpoint.class);
        var account = mock(MaterialAccountView.class);
        when(account.belongsTo(player)).thenReturn(true);
        when(account.usesEndpoint(endpoint)).thenReturn(true);
        when(account.usable()).thenReturn(true);
        var key = StackKey.plain(Items.IRON_INGOT);
        when(account.heldMaterials()).thenReturn(Map.of(key, 1L));
        when(account.available(player)).thenReturn(Map.of(key, 64L));
        var specs = List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 2));

        Class<? extends AbstractBatchDelegate> delegateClass = worldDrop
                ? WorldDropRitualDelegate.class : BufferedSlotMachineDelegate.class;
        var delegate = mock(delegateClass, withSettings().useConstructor().defaultAnswer(CALLS_REAL_METHODS));
        delegate.setStorageEndpoint(endpoint);
        delegate.setMaterialAccess(new MaterialAccess(account));
        BiPredicate<ServerPlayer, List<ItemStack>> starter = (p, materials) -> fail("未分配足量材料时不能启动");

        assertFalse(delegate instanceof WorldDropRitualDelegate ritual
                ? ritual.runSingleWithPrivateLedger(player, specs, starter)
                : ((BufferedSlotMachineDelegate) delegate).runSingleWithPrivateLedger(player, specs, starter));
        verify(account, never()).available(any());
        verify(account, never()).ensure(any(), any(), any());
        verify(account, never()).take(any(), anyInt());
    }
}
