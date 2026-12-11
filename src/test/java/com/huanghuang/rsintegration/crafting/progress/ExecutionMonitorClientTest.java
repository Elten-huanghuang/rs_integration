package com.huanghuang.rsintegration.crafting.progress;
import com.huanghuang.rsintegration.crafting.progress.client.ExecutionMonitorClient;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftOutputProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;

import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.batch.CraftStartedPacket;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExecutionMonitorClientTest extends BootstrapTest {
    @BeforeEach @AfterEach void clear() { PlanBackgroundClient.clear(); CraftProgressTracker.clear(); }

    @Test void unsubmittedRsPlanRoutesToItsNativeNetworkWithoutActiveCraft() {
        var plan = mock(PlanResponse.class);
        var reference = new StorageReference(new StorageBackendId("refinedstorage"), "v1|minecraft:overworld@0,64,0");
        when(plan.storageReference()).thenReturn(reference);
        PlanBackgroundClient.remember(12, plan);
        var target = ExecutionMonitorClient.target();
        assertEquals(reference, target.network());
        assertNull(target.craftId());
    }

    @Test void bdPlanKeepsGenericMonitorEvenWhenOlderRsPlanExists() {
        var older = mock(PlanResponse.class);
        when(older.storageReference()).thenReturn(new StorageReference(new StorageBackendId("refinedstorage"), "rs"));
        var latest = mock(PlanResponse.class);
        var network = new StorageReference(new StorageBackendId("beyonddimensions"), "1");
        when(latest.storageReference()).thenReturn(network);
        PlanBackgroundClient.remember(1, older);
        PlanBackgroundClient.remember(2, latest);
        assertEquals(network, ExecutionMonitorClient.target().network());
    }

    @Test void recoveredCraftWithoutCachedPreviewStillRoutesByServerOwnedCraftIdentity() {
        UUID craft = UUID.randomUUID();
        CraftProgressTracker.onStarted(new CraftStartedPacket(craft, 8, true));
        assertEquals(craft, ExecutionMonitorClient.target().craftId());
        assertNull(ExecutionMonitorClient.target().network());
        CraftProgressTracker.onProgress(new CraftProgressSnapshot(craft, 1, CraftProgressSnapshot.Result.SUCCEEDED,
                CraftProgressSnapshot.Reason.NONE, 8, 8, 0, null));
        assertNull(ExecutionMonitorClient.target().craftId());
    }

    @Test void bdTerminalKeepsOnlyItsOwnOrdersAndFailureHistory() {
        var scope = new StorageReference(new StorageBackendId("beyonddimensions"), "4");
        var other = new StorageReference(scope.backendId(), "5");
        var rs = new StorageReference(new StorageBackendId("refinedstorage"), "4");
        UUID own = start(scope), unrelated = start(other), sameName = start(rs), unknown = start(null);
        assertTrue(ExecutionMonitorClient.matchesNetwork(scope, CraftProgressTracker.network(own)));
        for (UUID id : new UUID[]{unrelated, sameName, unknown}) {
            assertFalse(ExecutionMonitorClient.matchesNetwork(scope, CraftProgressTracker.network(id)));
        }
        CraftProgressTracker.onProgress(new CraftProgressSnapshot(own, 1, CraftProgressSnapshot.Result.FAILED,
                CraftProgressSnapshot.Reason.NO_BOUND_MACHINE, 0, 1, 0, null));
        CraftProgressTracker.remove(own);
        assertEquals(scope, CraftProgressTracker.network(own));
        assertTrue(CraftProgressTracker.taskSnapshots().stream().anyMatch(task -> task.craftId().equals(own)));
    }

    @Test void returningKeepsTheOriginalTerminalOnlyWhileItsMenuIsOpen() {
        Screen terminal = mock(Screen.class, withSettings().extraInterfaces(MenuAccess.class));
        var menu = mock(AbstractContainerMenu.class);
        doReturn(menu).when((MenuAccess<?>) terminal).getMenu();
        assertSame(terminal, ExecutionMonitorClient.returnScreen(terminal, menu));
        assertNull(ExecutionMonitorClient.returnScreen(terminal, mock(AbstractContainerMenu.class)));
        assertNull(ExecutionMonitorClient.returnScreen(terminal, null));
        Screen parent = mock(Screen.class);
        assertSame(parent, ExecutionMonitorClient.returnScreen(parent, null));
    }

    private static UUID start(StorageReference reference) {
        UUID craft = UUID.randomUUID();
        CraftProgressTracker.onStarted(new CraftStartedPacket(craft, 1, true,
                ItemStack.EMPTY, CraftOutputProgress.UNKNOWN, 0, reference));
        return craft;
    }
}
