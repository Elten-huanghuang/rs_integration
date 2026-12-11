package com.huanghuang.rsintegration.mods.tacz;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class TaczRSModule implements IModIntegration {
    public static final TaczRSModule INSTANCE = new TaczRSModule();
    private TaczRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_TACZ; }
    @Override public String modId() { return "tacz"; }

    @Override
    public void registerModType() {
        typeJei("tacz", s("com.tacz.guns.crafting.GunSmithTableRecipe"),
                s("gun_smith_table_a", "gun_smith_table_b", "gun_smith_table_c"), s(), TaczBatchDelegate::new,
                null, pairs("com.tacz.guns.crafting.GunSmithTableRecipe", "tacz"));
    }

    @Override
    public void registerBindingTargets() {
        AltarBindingRegistry.registerDisplayRecipeFilter("tacz", TaczWorkbenchCompatibility::accepts);
        bind("tacz", "tacz", RSIntegrationConfig.ENABLE_TACZ, List.of(
                "com.tacz.guns.block.GunSmithTableBlockA",
                "com.tacz.guns.block.GunSmithTableBlockB",
                "com.tacz.guns.block.GunSmithTableBlockC"), "tacz", true);
    }

    @Override public void registerRecipeHandler() { registerHandler(new TaczRecipeHandler()); }
}
