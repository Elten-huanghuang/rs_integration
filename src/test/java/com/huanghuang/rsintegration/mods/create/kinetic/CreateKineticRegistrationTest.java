package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.recipe.RecipeAliasHooks;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link CreateKineticRegistration} wiring, JEI mappings, deterministic projection
 * audit levels, hints, strict absence of fan processing entrypoints, and package/client/chunk
 * red-line compliance across {@code mods/create/kinetic/**}.
 */
class CreateKineticRegistrationTest extends BootstrapTest {

    @Test
    void registerAllWiresModTypesJeiDelegatesAliasesAndHintsIdempotently() {
        assertDoesNotThrow(CreateKineticRegistration::registerAll);
        // Must remain idempotent on repeated calls.
        assertDoesNotThrow(CreateKineticRegistration::registerAll);

        for (String id : List.of(
                CreateModIds.ID_MILLSTONE,
                CreateModIds.ID_CRUSHING_WHEEL,
                CreateModIds.ID_PRESS,
                CreateModIds.ID_SAW)) {
            ModType type = ModType.findById(id);
            assertNotNull(type, "Missing registered ModType: " + id);
            assertEquals(ModType.PureProjectionAudit.CONDITIONAL, type.pureProjectionAudit(),
                    "Expected allowDeterministicProjection (CONDITIONAL) for " + id);
            assertNotNull(BatchDelegateRegistry.createDelegate(type),
                    "Delegate factory missing for " + id);
            assertFalse(CreateMachineHints.tooltipKeys(id).isEmpty(),
                    "Hints missing for " + id);
        }

        // Verify supported JEI categories map to the exact kinetic ModTypes.
        assertEquals(CreateModIds.ID_MILLSTONE, ModType.filterForJeiUid(CreateModIds.JEI_MILLING));
        assertEquals(CreateModIds.ID_CRUSHING_WHEEL, ModType.filterForJeiUid(CreateModIds.JEI_CRUSHING));
        assertEquals(CreateModIds.ID_PRESS, ModType.filterForJeiUid(CreateModIds.JEI_PRESSING));
        assertEquals(CreateModIds.ID_SAW, ModType.filterForJeiUid(CreateModIds.JEI_SAWING));
        assertEquals(CreateModIds.ID_SAW, ModType.filterForJeiUid(CreateModIds.JEI_BLOCK_CUTTING));

        // Verify ZERO fan processing JEI categories are registered.
        assertNull(ModType.filterForJeiUid(CreateModIds.JEI_FAN_WASHING));
        assertNull(ModType.filterForJeiUid(CreateModIds.JEI_FAN_SMOKING));
        assertNull(ModType.filterForJeiUid(CreateModIds.JEI_FAN_BLASTING));
        assertNull(ModType.filterForJeiUid(CreateModIds.JEI_FAN_HAUNTING));

        // Verify RecipeAliasHooks registered for Milling -> Crushing Wheel and Stonecutting -> Saw.
        Set<String> aliasIds = RecipeAliasHooks.all().stream()
                .map(RecipeAliasHooks.AliasSupport::aliasModTypeId)
                .collect(Collectors.toSet());
        assertTrue(aliasIds.contains(CreateModIds.ID_CRUSHING_WHEEL));
        assertTrue(aliasIds.contains(CreateModIds.ID_SAW));
    }

    @Test
    void kineticMainSourcesRespectZeroFanZeroClientZeroForcedChunkAndPackageBoundaries() throws IOException {
        Path kineticDir = Path.of("src/main/java/com/huanghuang/rsintegration/mods/create/kinetic");
        assertTrue(Files.isDirectory(kineticDir));

        List<Path> files;
        try (var stream = Files.walk(kineticDir)) {
            files = stream.filter(p -> p.toString().endsWith(".java")).toList();
        }
        assertFalse(files.isEmpty());

        List<String> forbiddenSnippets = List.of(
                ".getChunk(",
                "ChunkUtils.loadChunk",
                "net.minecraft.client.",
                "com.mojang.blaze3d.",
                "mezz.jei.",
                "dev.emi.",
                "com.simibubi.create.compat.jei.",
                "mods.create.basin",
                "mods.create.fluid",
                "mods.create.deploy",
                "mods.create.assembly",
                "mods.create.client",
                "mods.create.CreateRSModule",
                "fan_washing",
                "fan_smoking",
                "fan_blasting",
                "fan_haunting",
                "SplashingRecipe",
                "HauntingRecipe",
                "AllFanProcessingTypes"
        );

        Pattern comments = Pattern.compile("//[^\\r\\n]*|/\\*(?s:.*?)\\*/");
        for (Path file : files) {
            String source = comments.matcher(Files.readString(file)).replaceAll(" ");
            for (String forbidden : forbiddenSnippets) {
                assertFalse(source.contains(forbidden),
                        () -> file.getFileName() + " contains forbidden reference: " + forbidden);
            }
        }
    }
}
