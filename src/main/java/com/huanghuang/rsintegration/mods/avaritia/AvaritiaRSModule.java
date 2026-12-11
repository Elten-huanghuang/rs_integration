package com.huanghuang.rsintegration.mods.avaritia;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class AvaritiaRSModule implements IModIntegration {
    public static final AvaritiaRSModule INSTANCE = new AvaritiaRSModule();
    private AvaritiaRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_AVARITIA; }
    @Override public String modId() { return "avaritia"; }

    @Override
    public void registerModType() {
        String rp = "committee.nova.mods.avaritia.common.crafting.recipe.";
        typeJei(ModIds.ID_AVARITIA_CRAFTING,
                s(rp + "ShapedTableCraftingRecipe", rp + "ShapelessTableCraftingRecipe",
                        rp + "ShapedExtremeCraftingRecipe", rp + "ShapelessExtremeCraftingRecipe"),
                s("compressed_crafting_table", "double_compressed_crafting_table",
                        "end_crafting_table", "nether_crafting_table",
                        "sculk_crafting_table", "extreme_crafting_table"),
                CraftingTableBatchDelegate::new, null, pairs(rp, ModIds.ID_AVARITIA_CRAFTING));
        typeJei(ModIds.ID_AVARITIA_SMITHING, s(rp + "ExtremeSmithingRecipe"),
                s("extreme_smithing_table"), GenericBatchDelegate::new,
                null, pairs(rp + "ExtremeSmithingRecipe", ModIds.ID_AVARITIA_SMITHING));
        type("avaritia_gui", s(), s(), s(), null);
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_AVARITIA;
        String bp = "committee.nova.mods.avaritia.common.block.";
        bind("avaritia", ModIds.ID_AVARITIA_CRAFTING, flag,
                List.of(bp + "craft.CompressedCraftTableBlock", bp + "craft.DoubleCompressedCraftTableBlock",
                        bp + "craft.TierCraftTableBlock", bp + "extreme.ExtremeCraftingTableBlock"),
                ModIds.ID_AVARITIA_CRAFTING, true);
        bindIds("avaritia", ModIds.ID_AVARITIA_SMITHING, flag,
                List.of(bp + "extreme.ExtremeSmithingTableBlock"),
                List.of("avaritia:extreme_smithing_table"), ModIds.ID_AVARITIA_SMITHING, true);
    }

    @Override public void registerRecipeHandler() { registerHandler(new AvaritiaRecipeHandler()); }
}
