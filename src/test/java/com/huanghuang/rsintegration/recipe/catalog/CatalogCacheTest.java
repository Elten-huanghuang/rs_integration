package com.huanghuang.rsintegration.recipe.catalog;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class CatalogCacheTest extends BootstrapTest {
    @Test
    void catalogsUseTheModDirectoryEvenWhenAnOldCacheExists(@TempDir Path gameDirectory) throws Exception {
        Path legacy = Files.createDirectories(gameDirectory.resolve("rsi").resolve("cache"));
        Path oldCache = Files.write(legacy.resolve("recipe-catalog.bin"), new byte[]{1});

        Path cache = CatalogCacheFile.directory(gameDirectory);

        assertEquals(gameDirectory.resolve("rs_integration").resolve("cache"), cache);
        assertFalse(Files.exists(cache));
        assertArrayEquals(new byte[]{1}, Files.readAllBytes(oldCache));
    }

    @Test
    void keepsOnlyTheLatestFileAndRejectsCorruptionAndOldGeneration(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("catalog.bin");
        byte[] key = new byte[32];
        for (int reload = 0; reload < 100; reload++) {
            CatalogCacheFile.invalidate();
            key[0] = (byte) reload;
            byte[] payload = {(byte) reload};
            CatalogCacheFile.write(file, 1, key, payload);
            assertArrayEquals(payload, CatalogCacheFile.read(file, 1, key));
        }
        try (var files = Files.list(folder)) {
            assertEquals(List.of(file), files.toList());
        }
        long oldGeneration = CatalogCacheFile.generation();
        CatalogCacheFile.invalidate();
        CatalogCacheFile.write(file, 1, key, new byte[]{1}, oldGeneration);
        CatalogCacheFile.write(file, 1, key, new byte[CatalogCacheFile.MAX_BYTES + 1]);
        assertArrayEquals(new byte[]{99}, CatalogCacheFile.read(file, 1, key));

        Path scratch = folder.resolve("catalog.bin.tmp");
        Files.write(scratch, new byte[]{7});
        byte[] damaged = Files.readAllBytes(file);
        damaged[damaged.length - 1] ^= 1;
        Files.write(file, damaged);
        assertNull(CatalogCacheFile.read(file, 1, key));
        assertFalse(Files.exists(file));
        assertFalse(Files.exists(scratch));
    }

    @Test
    void rebindsRecipeReferencesAndRejectsChangedIngredientsOutputAndEnvironment(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("recipe-catalog.bin");
        byte[] environment = new byte[32];
        var before = recipe(Items.IRON_INGOT, 2);
        var type = ResourceLocation.parse("minecraft:crafting");
        var output = new MaterialRef(ResourceLocation.parse("minecraft:gold_ingot"), "");
        var input = new IngredientRef(
                List.of(new MaterialRef(ResourceLocation.parse("minecraft:iron_ingot"), "")),
                1, NbtMatchMode.ANY, DemandRole.CONSUMED, false, MachineSlotBinding.SHARED_BUFFER);
        var node = new RecipeNode(before.getId(), output, 2, List.of(input), ModType.GENERIC.id(), type);
        var cold = open(file, environment);
        var fingerprint = cold.key(before, RegistryAccess.EMPTY);
        assertNotNull(fingerprint);
        cold.remember(fingerprint,
                List.of(Map.entry(Items.GOLD_INGOT, new RecipeCatalogEntry(before, ModType.GENERIC, type))),
                List.of(node));
        assertEquals(Boolean.TRUE, cold.finish().get(5, TimeUnit.SECONDS));

        var warm = open(file, environment);
        var current = recipe(Items.IRON_INGOT, 2);
        var restored = warm.restore(warm.key(current, RegistryAccess.EMPTY), current);
        assertNotNull(restored);
        assertSame(current, restored.entries().get(0).getValue().recipe());
        assertEquals(List.of(node), restored.nodes());
        var newInput = recipe(Items.COPPER_INGOT, 2);
        assertNull(warm.restore(warm.key(newInput, RegistryAccess.EMPTY), newInput));
        var newOutput = recipe(Items.IRON_INGOT, 3);
        assertNull(warm.restore(warm.key(newOutput, RegistryAccess.EMPTY), newOutput));
        assertEquals(Boolean.FALSE, warm.finish().get(5, TimeUnit.SECONDS));

        byte[] changedEnvironment = environment.clone();
        changedEnvironment[0] = 1;
        var changed = open(file, changedEnvironment);
        assertNull(changed.restore(changed.key(current, RegistryAccess.EMPTY), current));
    }

    private static NativeRecipeCatalogCache open(Path file, byte[] environment) throws Exception {
        var cache = new NativeRecipeCatalogCache(file, () -> environment);
        assertNotNull(cache.loading().get(5, TimeUnit.SECONDS));
        return cache;
    }

    private static ShapelessRecipe recipe(Item input, int outputCount) {
        return new ShapelessRecipe(ResourceLocation.parse("test:same_id"), "", CraftingBookCategory.MISC,
                new ItemStack(Items.GOLD_INGOT, outputCount),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(input)));
    }
}
