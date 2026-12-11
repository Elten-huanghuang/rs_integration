package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 任务运行时材料账户的契约接口，打破账本/访问器/流体视图与账户实现之间的双向环。 */
public interface MaterialAccountView {
    record ResonanceSlot(ResonanceStorageView view, int slot) {}

    boolean belongsTo(ServerPlayer player);

    boolean usesEndpoint(@Nullable CraftStorageEndpoint endpoint);

    boolean usable();

    Map<StackKey, Long> available(ServerPlayer player);

    Map<StackKey, Long> heldMaterials();

    Map<TaskFluidKey, Long> heldFluids();

    boolean ensure(Map<MaterialKey, Long> needed, List<Ingredient> preferredResonance, ServerPlayer player);

    StorageOperationResult take(ItemStack template, int amount);

    void add(ItemStack stack);

    List<FluidStack> takeFluid(FluidStack requested, long amount, boolean simulate);

    void addFluid(FluidStack fluid);

    void markTransferUncertain(@Nullable FluidStack fluid, long amount, String reason);

    void markTransfersUncertain(List<FluidStack> fluids, String reason);

    void markTransfersUncertain(UUID transferId, List<FluidStack> fluids, String reason);

    @Nullable
    ResonanceSlot findResonanceSlot(ItemStack stack, Ingredient matcher);
}
