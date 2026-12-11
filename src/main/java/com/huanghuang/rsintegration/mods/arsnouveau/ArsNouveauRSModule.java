package com.huanghuang.rsintegration.mods.arsnouveau;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.ModCraftNetworkHandlers;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

/**
 * Ars Nouveau integration module for RS.
 *
 * <p>Registers three independent {@link ModType}s:</p>
 * <ul>
 *   <li>{@code ars_nouveau_imbuement} — Imbuement Chamber (single block + optional pedestals)</li>
 *   <li>{@code ars_nouveau_apparatus} — Enchanting Apparatus (single block + radius-3 pedestals)</li>
 *   <li>{@code ars_nouveau_scribes_table} — Scribes' Table (two-block table)</li>
 * </ul>
 *
 * <p>The Imbuement Chamber and Enchanting Apparatus consume Source during crafting.
 * The Scribes' Table consumes player experience. Source is
 * a per-tile integer resource, NOT an item ingredient, and is handled by the
 * delegates as a soft throughput limiter.</p>
 */
public final class ArsNouveauRSModule implements IModIntegration {

    public static final ArsNouveauRSModule INSTANCE = new ArsNouveauRSModule();
    static final List<String> IMBUEMENT_BLOCK_CLASSES = List.of(
            "com.hollingsworth.arsnouveau.common.block.ImbuementBlock");
    static final List<String> IMBUEMENT_BLOCK_IDS = List.of(
            "ars_nouveau:imbuement_chamber");
    static final List<String> APPARATUS_BLOCK_CLASSES = List.of(
            "com.hollingsworth.arsnouveau.common.block.EnchantingApparatusBlock");
    static final List<String> APPARATUS_BLOCK_IDS = List.of(
            "ars_nouveau:enchanting_apparatus");
    static final List<String> SCRIBES_TABLE_BLOCK_CLASSES = List.of(
            "com.hollingsworth.arsnouveau.common.block.ScribesBlock");
    static final List<String> SCRIBES_TABLE_BLOCK_IDS = List.of(
            "ars_nouveau:scribes_table");

    private ArsNouveauRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_ARS_NOUVEAU;
    }

    @Override
    public String modId() {
        return ModIds.ARS_NOUVEAU;
    }

    @Override
    public void registerModType() {
        // Imbuement Chamber
        BatchDelegateRegistry.register(
                ModIds.ID_ARS_IMBUEMENT,
                new String[]{"com.hollingsworth.arsnouveau.common.crafting.recipes.ImbuementRecipe"},
                new String[]{"imbuement", "chamber"},
                new String[]{"imbuement"},
                BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.arsnouveau.ArsImbuementBatchDelegate")
        );

        ModType.configureJei(
                ModIds.ID_ARS_IMBUEMENT,
                new String[][]{{"ars_nouveau:imbuement", "imbuement"}},
                new String[][]{{"com.hollingsworth.arsnouveau.common.crafting.recipes.ImbuementRecipe", "imbuement"}}
        );

        // Enchanting Apparatus
        BatchDelegateRegistry.register(
                ModIds.ID_ARS_APPARATUS,
                new String[]{
                        "com.hollingsworth.arsnouveau.api.enchanting_apparatus.EnchantingApparatusRecipe",
                        "com.hollingsworth.arsnouveau.api.enchanting_apparatus.EnchantmentRecipe",
                        "com.hollingsworth.arsnouveau.api.enchanting_apparatus.ArmorUpgradeRecipe"
                },
                new String[]{"apparatus", "enchanting"},
                new String[]{"apparatus", "enchanting"},
                BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.arsnouveau.ArsApparatusBatchDelegate")
        );

        ModType.configureJei(
                ModIds.ID_ARS_APPARATUS,
                new String[][]{
                        {"ars_nouveau:enchanting_apparatus", "apparatus"},
                        {"ars_nouveau:enchantment_apparatus", "apparatus"},
                        {"ars_nouveau:armor_upgrade", "apparatus"}
                },
                new String[][]{
                        {"com.hollingsworth.arsnouveau.api.enchanting_apparatus.EnchantingApparatusRecipe", "apparatus"},
                        {"com.hollingsworth.arsnouveau.api.enchanting_apparatus.EnchantmentRecipe", "apparatus"},
                        {"com.hollingsworth.arsnouveau.api.enchanting_apparatus.ArmorUpgradeRecipe", "apparatus"}
                }
        );

        // Scribes' Table glyph crafting
        BatchDelegateRegistry.register(
                ModIds.ID_ARS_SCRIBES_TABLE,
                new String[]{"com.hollingsworth.arsnouveau.common.crafting.recipes.GlyphRecipe"},
                new String[]{"glyph", "scribes"},
                new String[]{"glyph", "scribes"},
                BatchDelegateRegistry.delegateSupplier(
                        "com.huanghuang.rsintegration.mods.arsnouveau.ArsScribesTableBatchDelegate")
        );

        ModType.configureJei(
                ModIds.ID_ARS_SCRIBES_TABLE,
                new String[][]{
                        // Ars Nouveau 4.12.x exposes this JEI category as
                        // glyph_recipe; older releases used glyph.
                        {"ars_nouveau:glyph_recipe", ModIds.ID_ARS_SCRIBES_TABLE},
                        {"ars_nouveau:glyph", ModIds.ID_ARS_SCRIBES_TABLE}
                },
                new String[][]{{
                        "com.hollingsworth.arsnouveau.common.crafting.recipes.GlyphRecipe",
                        ModIds.ID_ARS_SCRIBES_TABLE}}
        );
    }

    @Override
    public void registerBindingTargets() {
        // Imbuement Chamber
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                ModIds.ARS_NOUVEAU,
                ModType.byId(ModIds.ID_ARS_IMBUEMENT),
                RSIntegrationConfig.ENABLE_ARS_NOUVEAU,
                IMBUEMENT_BLOCK_CLASSES,
                IMBUEMENT_BLOCK_IDS,
                "ars_nouveau_imbuement",
                false
        ));

        // Both physical halves are ScribesBlock instances. BindingEventHandler
        // canonicalizes either click to the native logic tile.
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                ModIds.ARS_NOUVEAU,
                ModType.byId(ModIds.ID_ARS_SCRIBES_TABLE),
                RSIntegrationConfig.ENABLE_ARS_NOUVEAU,
                SCRIBES_TABLE_BLOCK_CLASSES,
                SCRIBES_TABLE_BLOCK_IDS,
                "ars_nouveau_scribes_table",
                false
        ));

        // Enchanting Apparatus
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                ModIds.ARS_NOUVEAU,
                ModType.byId(ModIds.ID_ARS_APPARATUS),
                RSIntegrationConfig.ENABLE_ARS_NOUVEAU,
                APPARATUS_BLOCK_CLASSES,
                APPARATUS_BLOCK_IDS,
                "ars_nouveau_apparatus",
                false
        ));
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(ArsPlanWarnings::getPlanWarnings, ModIds.ID_ARS_IMBUEMENT,
                ModIds.ID_ARS_APPARATUS, ModIds.ID_ARS_SCRIBES_TABLE);
        CraftPrerequisiteChecks.SERVER.registerTotals(MagicResourceKind.SOURCE, ArsPlanWarnings::totals);
        ModRecipeHandlers.register(new ArsNouveauRecipeHandler());
        ArsDynamicApparatusRecipe.registerTargets();
    }

    @Override
    public void registerNetworkPackets() {
        ModCraftNetworkHandlers.registerArsNouveau();
    }

    @Override
    public void initCommon() {
        RsiCore.LOGGER.debug("Ars Nouveau RS module common init done.");
    }
}
