package com.huanghuang.rsintegration.mods.touhoulittlemaid;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Preview;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class TlmRSModule implements IModIntegration {
    public static final TlmRSModule INSTANCE = new TlmRSModule();
    private TlmRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_TOUHOU_LITTLE_MAID; }
    @Override public String modId() { return "touhou_little_maid"; }

    @Override
    public void registerModType() {
        typeJei("touhou_little_maid", s("com.github.tartaricacid.touhoulittlemaid."), s("touhou_little_maid"), s(),
                delegateSupplier("com.huanghuang.rsintegration.mods.touhoulittlemaid.TlmAltarBatchDelegate"),
                null, pairs("com.github.tartaricacid.touhoulittlemaid.", "touhou_little_maid"));
    }

    @Override
    public void registerBindingTargets() {
        BindingEventHandler.registerCustomRootPosResolver((level, pos, block, className) -> {
            if (!"com.github.tartaricacid.touhoulittlemaid.block.BlockAltar".equals(className)) return null;
            if (!(level instanceof ServerLevel serverLevel)) return null;
            var be = level.getBlockEntity(pos);
            if (be == null) return null;
            var resolved = TlmAltarStructure.resolve(serverLevel, be);
            return resolved != null && !resolved.mainPos().equals(pos) ? resolved.mainPos() : null;
        });
        bindIds("touhou_little_maid", "touhou_little_maid", RSIntegrationConfig.ENABLE_TOUHOU_LITTLE_MAID,
                List.of("com.github.tartaricacid.touhoulittlemaid.block.BlockAltar"),
                List.of("touhou_little_maid:altar"), "touhou_little_maid", false);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerPreview((binding, steps) -> Preview.info(
                TlmAltarBatchDelegate.getPlanWarnings(binding.player(), binding.recipe(), binding.dimension(),
                        binding.position(), binding.endpoint())), false, ModIds.TOUHOU_LITTLE_MAID);
        registerHandler(new TlmAltarRecipeHandler());
    }

    @Override
    public void initCommon() {
        RsiCore.LOGGER.debug("Touhou Little Maid RS module common init done.");
    }
}
