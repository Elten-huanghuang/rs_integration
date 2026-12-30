package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * 工作盆物品与流体物理 IO、容量切分、产物/容器残余回收与未消耗材料回滚协作者。
 *
 * <p>严格遵守 Create 6.0.8 工作盆容器契约：</p>
 * <ul>
 *     <li>物品输入槽（9 槽 × 64）一律走 {@link ItemHandlerHelper#insertItemStacked}，满足
 *     {@code BasinInventory} 同类禁止跨槽与新物品写入首空槽约束；</li>
 *     <li>流体输入罐（2 种 × 1000 mB，{@code enforceVariety = true}）先完成全量容量检查与
 *     {@code SIMULATE} 模拟注入后再执行写入（依赖工作盆已通过 {@code inputsIdle()} 空盆检查）；</li>
 *     <li>中途任一步分投料失败立即原子回滚已放入的物品与流体，绝不遗留半套材料；</li>
 *     <li>产出回收与取消回滚只提取工作盆内真实存在的实物/流体，绝不按配方模板伪造产物。</li>
 * </ul>
 */
final class CreateBasinInventoryIO {
    private CreateBasinInventoryIO() {}

    record IndexedItem(int index, ItemStack stack) {}

    record IndexedFluid(int index, FluidStack fluid) {}

    record PartitionedInputs(
            List<IndexedItem> itemInputs,
            List<IndexedFluid> fluidInputs,
            List<ItemStack> rawItems,
            List<FluidStack> rawFluids) {}

    /**
     * 将待投入材料列表拆分为普通物品与流体凭据（{@link FluidTokenItem}），并校验工作盆
     * 9 槽物品堆叠容量与 2 种 × 1000 mB 流体容量。若任一流体凭据无效或超容量则返回 {@code null}。
     */
    @Nullable
    static PartitionedInputs validateAndPartitionInputs(List<ItemStack> materials) {
        if (materials == null || materials.isEmpty()) return null;
        List<IndexedItem> itemInputs = new ArrayList<>();
        List<IndexedFluid> fluidInputs = new ArrayList<>();
        List<ItemStack> rawItems = new ArrayList<>();
        List<FluidStack> rawFluids = new ArrayList<>();

        for (int i = 0; i < materials.size(); i++) {
            ItemStack stack = materials.get(i);
            if (stack == null || stack.isEmpty()) continue;
            if (CreateFluidIngredients.isFluidToken(stack)) {
                FluidStack fluid = CreateFluidIngredients.fluidFromToken(stack);
                if (fluid.isEmpty()) return null;
                fluidInputs.add(new IndexedFluid(i, fluid));
                rawFluids.add(fluid);
            } else {
                itemInputs.add(new IndexedItem(i, stack.copy()));
                rawItems.add(stack.copy());
            }
        }
        if (itemInputs.isEmpty() && fluidInputs.isEmpty()) return null;
        if (!CreateBasinRecipes.validateBasinItemInputCapacity(rawItems)
                || !CreateBasinRecipes.validateBasinFluidInputCapacity(rawFluids)) {
            return null;
        }
        return new PartitionedInputs(
                List.copyOf(itemInputs),
                List.copyOf(fluidInputs),
                List.copyOf(rawItems),
                List.copyOf(rawFluids));
    }

    /**
     * 执行工作盆物品与流体物理投料：先校验流体模拟注入，再逐项写入物品与流体；
     * 若任一步未能完整放入，立即抽出本次已放入的部分并写回 {@code remaining} 后返回 {@code false}。
     */
    static boolean placeIntoBasin(
            BasinBlockEntity basin,
            PartitionedInputs partitioned,
            List<ItemStack> placedItems,
            List<FluidStack> placedFluids,
            List<ItemStack> remaining,
            BiConsumer<Integer, Integer> markPlacedPartial,
            @Nullable Item testFluidTokenItem) {
        IFluidHandler inputFluidHandler = partitioned.fluidInputs().isEmpty()
                ? null
                : basin.getTanks().getFirst().getCapability().orElse(null);
        if (!partitioned.fluidInputs().isEmpty() && inputFluidHandler == null) {
            return false;
        }

        // 前提：工作盆已通过 inputsIdle() 空盆校验（2 槽全空），且 partitioned 已验证 <= 2 种且各自 <= 1000 mB。
        if (!partitioned.fluidInputs().isEmpty()) {
            for (FluidStack merged : mergeIdenticalFluids(partitioned.rawFluids())) {
                int simFilled = inputFluidHandler.fill(merged.copy(), IFluidHandler.FluidAction.SIMULATE);
                if (simFilled != merged.getAmount()) {
                    return false;
                }
            }
        }

        placedItems.clear();
        placedFluids.clear();

        IItemHandler inputItemHandler = basin.getInputInventory();
        for (IndexedItem entry : partitioned.itemInputs()) {
            ItemStack toInsert = entry.stack().copy();
            ItemStack leftover = ItemHandlerHelper.insertItemStacked(inputItemHandler, toInsert, false);
            int inserted = entry.stack().getCount() - leftover.getCount();
            if (inserted > 0) {
                placedItems.add(entry.stack().copyWithCount(inserted));
                markPlacedPartial.accept(entry.index(), inserted);
            }
            if (!leftover.isEmpty()) {
                rollbackPartialPlacement(
                        basin, inputItemHandler, inputFluidHandler,
                        placedItems, placedFluids, remaining, testFluidTokenItem);
                return false;
            }
        }

        for (IndexedFluid entry : partitioned.fluidInputs()) {
            int filled = inputFluidHandler.fill(entry.fluid().copy(), IFluidHandler.FluidAction.EXECUTE);
            if (filled > 0) {
                FluidStack placedCopy = entry.fluid().copy();
                placedCopy.setAmount(filled);
                placedFluids.add(placedCopy);
                markPlacedPartial.accept(entry.index(), filled);
            }
            if (filled != entry.fluid().getAmount()) {
                rollbackPartialPlacement(
                        basin, inputItemHandler, inputFluidHandler,
                        placedItems, placedFluids, remaining, testFluidTokenItem);
                return false;
            }
        }
        return true;
    }

    /** 部分投料失败时，立即从工作盆物理抽回已放入的物品与流体，并归还到未投料 {@code remaining}。 */
    static void rollbackPartialPlacement(
            BasinBlockEntity basin,
            @Nullable IItemHandler inputItemHandler,
            @Nullable IFluidHandler inputFluidHandler,
            List<ItemStack> placedItems,
            List<FluidStack> placedFluids,
            List<ItemStack> remaining,
            @Nullable Item testFluidTokenItem) {
        List<ItemStack> pulledItems = extractPlacedItems(inputItemHandler, placedItems);
        List<ItemStack> pulledFluids = drainPlacedFluids(inputFluidHandler, placedFluids, testFluidTokenItem);
        placedItems.clear();
        placedFluids.clear();
        for (ItemStack pulled : pulledItems) {
            if (!pulled.isEmpty()) remaining.add(pulled);
        }
        for (ItemStack pulled : pulledFluids) {
            if (!pulled.isEmpty()) remaining.add(pulled);
        }
        basin.notifyChangeOfContents();
        basin.sendData();
    }

    static boolean basinInputsEmpty(@Nullable BasinBlockEntity targetBasin) {
        if (targetBasin == null) return true;
        return targetBasin.getInputInventory().isEmpty()
                && targetBasin.getTanks().getFirst().isEmpty();
    }

    static boolean basinHasAnyOutput(@Nullable BasinBlockEntity targetBasin) {
        if (targetBasin == null) return false;
        return !targetBasin.getOutputInventory().isEmpty()
                || !targetBasin.getTanks().getSecond().isEmpty();
    }

    /**
     * 从 {@code outputInventory}（9 槽）与 {@code outputTank}（2 槽）回收全部真实主副产物、
     * 容器剩余物与产物流体（流体包装为 {@link FluidTokenItem}），绝不凭空虚构产物。
     */
    static List<ItemStack> collectBasinOutputs(
            @Nullable IItemHandler outputInv,
            @Nullable IFluidHandler outputTank,
            @Nullable Item testFluidTokenItem) {
        List<ItemStack> collected = new ArrayList<>();
        if (outputInv != null) {
            int slots = outputInv.getSlots();
            for (int slot = 0; slot < slots; slot++) {
                ItemStack inSlot = outputInv.getStackInSlot(slot);
                if (inSlot.isEmpty()) continue;
                ItemStack extracted = outputInv.extractItem(slot, inSlot.getCount(), false);
                if (!extracted.isEmpty()) {
                    collected.add(extracted);
                }
            }
        }
        if (outputTank != null) {
            int tanks = outputTank.getTanks();
            for (int tank = 0; tank < tanks; tank++) {
                FluidStack stored = outputTank.getFluidInTank(tank);
                if (stored.isEmpty()) continue;
                FluidStack drained = outputTank.drain(stored.copy(), IFluidHandler.FluidAction.EXECUTE);
                if (!drained.isEmpty()) {
                    ItemStack token = testFluidTokenItem != null
                            ? CreateFluidIngredients.tokenFromFluid(drained, testFluidTokenItem)
                            : CreateFluidIngredients.tokenFromFluid(drained);
                    if (!token.isEmpty()) {
                        collected.add(token);
                    }
                }
            }
        }
        return collected;
    }

    /**
     * 按本次实际投入记录 {@code placed} 从 {@code inputInv} 精确抽回未消耗物品
     * （兼容多个同种原料堆叠在同一槽位的情况），绝不超抽也不虚构缺失物品。
     */
    static List<ItemStack> extractPlacedItems(
            @Nullable IItemHandler inputInv, List<ItemStack> placed) {
        if (inputInv == null || placed == null || placed.isEmpty()) return List.of();
        List<ItemStack> recovered = new ArrayList<>();
        int slots = inputInv.getSlots();
        for (ItemStack expected : placed) {
            if (expected == null || expected.isEmpty()) continue;
            int needed = expected.getCount();
            for (int slot = 0; slot < slots && needed > 0; slot++) {
                ItemStack present = inputInv.getStackInSlot(slot);
                if (present.isEmpty() || !ItemStack.isSameItemSameTags(present, expected)) continue;
                int take = Math.min(needed, present.getCount());
                ItemStack extracted = inputInv.extractItem(slot, take, false);
                if (!extracted.isEmpty()) {
                    recovered.add(extracted);
                    needed -= extracted.getCount();
                }
            }
        }
        return recovered;
    }

    /**
     * 按本次实际投入记录 {@code placed} 从 {@code inputTank} 精确抽回未消耗流体，
     * 包装为 {@link FluidTokenItem} 交由上层账本与 {@code CraftFluidRecovery} 安全退款。
     */
    static List<ItemStack> drainPlacedFluids(
            @Nullable IFluidHandler inputTank,
            List<FluidStack> placed,
            @Nullable Item testFluidTokenItem) {
        if (inputTank == null || placed == null || placed.isEmpty()) return List.of();
        List<ItemStack> recovered = new ArrayList<>();
        for (FluidStack expected : placed) {
            if (expected == null || expected.isEmpty()) continue;
            FluidStack drained = inputTank.drain(expected.copy(), IFluidHandler.FluidAction.EXECUTE);
            if (!drained.isEmpty()) {
                ItemStack token = testFluidTokenItem != null
                        ? CreateFluidIngredients.tokenFromFluid(drained, testFluidTokenItem)
                        : CreateFluidIngredients.tokenFromFluid(drained);
                if (!token.isEmpty()) {
                    recovered.add(token);
                }
            }
        }
        return recovered;
    }

    static List<FluidStack> mergeIdenticalFluids(List<FluidStack> fluids) {
        List<FluidStack> merged = new ArrayList<>(fluids.size());
        for (FluidStack fluid : fluids) {
            if (fluid == null || fluid.isEmpty()) continue;
            boolean combined = false;
            for (FluidStack existing : merged) {
                if (existing.isFluidEqual(fluid)) {
                    existing.grow(fluid.getAmount());
                    combined = true;
                    break;
                }
            }
            if (!combined) merged.add(fluid.copy());
        }
        return merged;
    }

    /** 当配方所有原料都只有唯一明确代表物时，提取名义输入用于准备阶段提前发现选方冲突。 */
    static boolean extractUnambiguousNominalInputs(
            List<IngredientSpec> specs, List<ItemStack> outItems, List<FluidStack> outFluids) {
        for (IngredientSpec spec : specs) {
            if (spec == null || spec.isEmpty()) continue;
            ItemStack[] choices = spec.ingredient().getItems();
            if (choices == null || choices.length != 1 || choices[0].isEmpty()) {
                return false;
            }
            ItemStack sample = choices[0].copyWithCount(spec.count());
            if (CreateFluidIngredients.isFluidToken(sample)) {
                FluidStack fluid = CreateFluidIngredients.fluidFromToken(sample);
                if (fluid.isEmpty()) return false;
                outFluids.add(fluid);
            } else {
                outItems.add(sample);
            }
        }
        return true;
    }
}
