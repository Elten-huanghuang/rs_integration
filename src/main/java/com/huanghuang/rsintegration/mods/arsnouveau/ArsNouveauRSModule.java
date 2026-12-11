package com.huanghuang.rsintegration.mods.arsnouveau;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.ModCraftNetworkHandlers;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

/** Ars Nouveau integration module (Imbuement Chamber, Enchanting Apparatus, Scribes' Table). */
public final class ArsNouveauRSModule implements IModIntegration {
    public static final ArsNouveauRSModule INSTANCE = new ArsNouveauRSModule();
    static final List<String> IMBUEMENT_BLOCK_CLASSES = List.of("com.hollingsworth.arsnouveau.common.block.ImbuementBlock");
    static final List<String> IMBUEMENT_BLOCK_IDS = List.of("ars_nouveau:imbuement_chamber");
    static final List<String> APPARATUS_BLOCK_CLASSES = List.of("com.hollingsworth.arsnouveau.common.block.EnchantingApparatusBlock");
    static final List<String> APPARATUS_BLOCK_IDS = List.of("ars_nouveau:enchanting_apparatus");
    static final List<String> SCRIBES_TABLE_BLOCK_CLASSES = List.of("com.hollingsworth.arsnouveau.common.block.ScribesBlock");
    static final List<String> SCRIBES_TABLE_BLOCK_IDS = List.of("ars_nouveau:scribes_table");

    private ArsNouveauRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_ARS_NOUVEAU; }
    @Override public String modId() { return ModIds.ARS_NOUVEAU; }

    @Override
    public void registerModType() {
        String imbue = "com.hollingsworth.arsnouveau.common.crafting.recipes.ImbuementRecipe";
        String ap = "com.hollingsworth.arsnouveau.api.enchanting_apparatus.";
        String glyph = "com.hollingsworth.arsnouveau.common.crafting.recipes.GlyphRecipe";

        typeJei(ModIds.ID_ARS_IMBUEMENT, s(imbue), s("imbuement", "chamber"), s("imbuement"),
                delegateSupplier("com.huanghuang.rsintegration.mods.arsnouveau.ArsImbuementBatchDelegate"),
                pairs("ars_nouveau:imbuement", "imbuement"), pairs(imbue, "imbuement"));

        typeJei(ModIds.ID_ARS_APPARATUS,
                s(ap + "EnchantingApparatusRecipe", ap + "EnchantmentRecipe", ap + "ArmorUpgradeRecipe"),
                s("apparatus", "enchanting"), s("apparatus", "enchanting"),
                delegateSupplier("com.huanghuang.rsintegration.mods.arsnouveau.ArsApparatusBatchDelegate"),
                pairs("ars_nouveau:enchanting_apparatus", "apparatus",
                        "ars_nouveau:enchantment_apparatus", "apparatus",
                        "ars_nouveau:armor_upgrade", "apparatus"),
                pairs(ap + "EnchantingApparatusRecipe", "apparatus",
                        ap + "EnchantmentRecipe", "apparatus",
                        ap + "ArmorUpgradeRecipe", "apparatus"));

        typeJei(ModIds.ID_ARS_SCRIBES_TABLE, s(glyph), s("glyph", "scribes"), s("glyph", "scribes"),
                delegateSupplier("com.huanghuang.rsintegration.mods.arsnouveau.ArsScribesTableBatchDelegate"),
                pairs("ars_nouveau:glyph_recipe", ModIds.ID_ARS_SCRIBES_TABLE,
                        "ars_nouveau:glyph", ModIds.ID_ARS_SCRIBES_TABLE),
                pairs(glyph, ModIds.ID_ARS_SCRIBES_TABLE));
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_ARS_NOUVEAU;
        bindIds(ModIds.ARS_NOUVEAU, ModIds.ID_ARS_IMBUEMENT, flag,
                IMBUEMENT_BLOCK_CLASSES, IMBUEMENT_BLOCK_IDS, "ars_nouveau_imbuement", false);
        bindIds(ModIds.ARS_NOUVEAU, ModIds.ID_ARS_SCRIBES_TABLE, flag,
                SCRIBES_TABLE_BLOCK_CLASSES, SCRIBES_TABLE_BLOCK_IDS, "ars_nouveau_scribes_table", false);
        bindIds(ModIds.ARS_NOUVEAU, ModIds.ID_ARS_APPARATUS, flag,
                APPARATUS_BLOCK_CLASSES, APPARATUS_BLOCK_IDS, "ars_nouveau_apparatus", false);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(ArsPlanWarnings::getPlanWarnings,
                ModIds.ID_ARS_IMBUEMENT, ModIds.ID_ARS_APPARATUS, ModIds.ID_ARS_SCRIBES_TABLE);
        CraftPrerequisiteChecks.SERVER.registerTotals(MagicResourceKind.SOURCE, ArsPlanWarnings::totals);
        registerHandler(new ArsNouveauRecipeHandler());
        ArsDynamicApparatusRecipe.registerTargets();
    }

    @Override public void registerNetworkPackets() { ModCraftNetworkHandlers.registerArsNouveau(); }
    @Override public void initCommon() { RsiCore.LOGGER.debug("Ars Nouveau RS module common init done."); }
}
