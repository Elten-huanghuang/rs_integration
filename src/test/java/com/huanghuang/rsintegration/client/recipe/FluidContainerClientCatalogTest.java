package com.huanghuang.rsintegration.client.recipe;

import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.RecipeManager;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FluidContainerClientCatalogTest extends BootstrapTest {
    @Test
    void outOfOrderChunksArePublishedInOrderOnlyAfterTheLastBatch() {
        ClientLevel level = clientLevel(new RecipeManager());
        var pending = new FluidContainerClientCatalog.PendingSnapshot(level, UUID.randomUUID(), 17);
        var first = mock(FluidContainerRecipe.class);
        var last = mock(FluidContainerRecipe.class);
        when(first.getId()).thenReturn(ResourceLocation.parse("rs_integration:fluid_container/first"));
        when(last.getId()).thenReturn(ResourceLocation.parse("rs_integration:fluid_container/last"));
        try {
            pending.add(16, List.of(last));
            assertFalse(pending.advance());
            for (int i = 1; i < 16; i++) pending.add(i, List.of());
            pending.add(0, List.of(first));
            assertFalse(pending.advance());
            pending.add(0, List.of(last));
            for (int i = 0; i < 17; i++) {
                assertNull(FluidContainerCatalog.publishedRecipes(level));
                if (pending.advance()) break;
            }
            assertEquals(List.of(first, last), FluidContainerCatalog.publishedRecipes(level));
            assertSame(last, FluidContainerClientCatalog.resolve(level, last.getId()));
        } finally {
            FluidContainerCatalog.invalidateClientRecipes(level);
        }
    }

    @Test
    void coldClientLookupWaitsForServerCatalogWithoutScanningRecipes() {
        RecipeManager manager = mock(RecipeManager.class);
        ClientLevel first = clientLevel(manager);
        var id = new ResourceLocation("rs_integration", "fluid_container/not_yet_available");

        try {
            assertTrue(FluidContainerCatalog.allRecipes(first).isEmpty());
            assertNull(FluidContainerClientCatalog.resolve(first, id));
            assertNull(FluidContainerClientCatalog.requestRecipes(first));
            verifyNoInteractions(manager);
            assertNull(FluidContainerCatalog.publishedRecipes(first));
        } finally {
            FluidContainerCatalog.invalidateClientRecipes(first);
        }
    }

    @Test
    void serverCatalogPublicationMakesClientCatalogReadyWithoutClientWork() {
        ClientLevel level = clientLevel(new RecipeManager());
        try {
            assertNull(FluidContainerClientCatalog.requestRecipes(level));
            FluidContainerCatalog.publishSyncedClientRecipes(level, List.of());

            var ready = FluidContainerClientCatalog.requestRecipes(level);
            assertNotNull(ready);
            assertTrue(ready.isEmpty());
            assertSame(ready, FluidContainerCatalog.publishedRecipes(level));
        } finally {
            FluidContainerCatalog.invalidateClientRecipes(level);
        }
    }

    private static ClientLevel clientLevel(RecipeManager manager) {
        ClientLevel level = mock(ClientLevel.class);
        when(level.getRecipeManager()).thenReturn(manager);
        when(level.isClientSide()).thenReturn(true);
        return level;
    }
}
