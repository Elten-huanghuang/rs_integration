package com.huanghuang.rsintegration.client.recipe;

import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.RecipeManager;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FluidContainerClientCatalogTest extends BootstrapTest {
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
