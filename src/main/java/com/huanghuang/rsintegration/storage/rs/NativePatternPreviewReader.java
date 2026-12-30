package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternNativeAdmission;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview.Row;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview.Status;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternTaskAccessor;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.rs.IndexedStackList;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedBoundDisk;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingPattern;
import com.refinedmods.refinedstorage.api.autocrafting.preview.ICraftingPreviewElement;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICalculationResult;
import com.refinedmods.refinedstorage.api.autocrafting.task.CalculationResultType;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.AccessType;
import com.refinedmods.refinedstorage.api.storage.IStorage;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingManager;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.preview.FluidCraftingPreviewElement;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.preview.ItemCraftingPreviewElement;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTaskFactory;
import io.netty.buffer.Unpooled;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.function.Consumer;

/** RS 1.12.4 的只读计算及原始外料投影。原生任务只在本调用栈内存活。 */
final class NativePatternPreviewReader {
    private static final int MAX_DISPLAY_ROWS = 32;
    private static final int MAX_ROW_BYTES = 32 * 1024;
    private static final int MAX_EXTERNAL_KEYS = 4096;
    private static final long MAX_EXTERNAL_BYTES = 1024L * 1024;
    private static final int MAX_VARIANT_CHARS = 96;

    private NativePatternPreviewReader() {}

    record Prepared(@Nullable ICraftingTask task, NativePatternPreview preview) {}
    private record Evidence(Map<FrozenKey, Long> external, NativePatternQuantityProof.Evidence quantity) {}

    static NativePatternPreview calculate(INetwork network, ItemStack target, long amount) {
        return calculate(network, target, amount, false);
    }

    static NativePatternPreview calculate(INetwork network, ItemStack target, long amount, boolean captureRoutes) {
        return calculate(network, target, amount, captureRoutes, null);
    }

    /** 确认时只在本原生层重新创建已证 task；未核准的对象不得进入持有态。 */
    static Prepared prepare(INetwork network, ItemStack target, long amount) {
        ICraftingTask[] task = new ICraftingTask[1];
        NativePatternPreview preview = calculate(network, target, amount, false, accepted -> task[0] = accepted);
        return new Prepared(task[0], preview);
    }

    private static NativePatternPreview calculate(INetwork network, ItemStack target, long amount,
                                                   boolean captureRoutes, @Nullable Consumer<ICraftingTask> prepared) {
        long started = System.nanoTime();
        try {
            if (amount <= 0 || amount > Integer.MAX_VALUE) return failed(Status.UNSAFE_QUANTITY, started);
            if (!capFree(target)) return failed(Status.UNSUPPORTED, started);
            var manager = network.getCraftingManager();
            if (manager == null || manager.getClass() != CraftingManager.class) {
                return failed(Status.UNSUPPORTED, started);
            }
            var selected = manager.getPattern(target);
            if (selected == null) return failed(Status.NO_PATTERN, started);
            if (!selected.isValid() || !CraftingTaskFactory.ID.equals(selected.getCraftingTaskFactoryId())) {
                return failed(Status.UNSUPPORTED, started);
            }
            var factory = API.instance().getCraftingTaskRegistry().get(CraftingTaskFactory.ID);
            if (factory == null || factory.getClass() != CraftingTaskFactory.class) {
                return failed(Status.UNSUPPORTED, started);
            }
            if (!rootQuantitySafe(selected, target, amount)) return failed(Status.UNSAFE_QUANTITY, started);

            var items = network.getItemStorageCache();
            var fluids = network.getFluidStorageCache();
            var itemList = items == null ? null : items.getList();
            var fluidList = fluids == null ? null : fluids.getList();
            if (itemList == null || fluidList == null) return failed(Status.UNSUPPORTED, started);
            // 只在确定最终缺口后调用一次原生同步计算。返回的 task 不启动、不登记、不保存。
            if (!PatternNativeAdmission.consume()) return failed(Status.UNSUPPORTED, started);
            long calculationStarted = System.nanoTime();
            ICalculationResult result;
            try {
                result = manager.create(target, (int) amount);
            } finally {
                PatternNativeAdmission.recordCalculation(System.nanoTime() - calculationStarted);
            }
            if (result == null || result.getType() == null) return failed(Status.FAILED, started);
            if (result.getType() == CalculationResultType.OK
                    && result.getTask() == null) return failed(Status.FAILED, started);
            if (network.getCraftingManager() != manager || network.getItemStorageCache() != items
                    || network.getFluidStorageCache() != fluids || items.getList() != itemList
                    || fluids.getList() != fluidList) return failed(Status.STALE, started);
            Status status = switch (result.getType()) {
                case OK -> Status.OK;
                case MISSING -> Status.MISSING;
                case NO_PATTERN -> Status.NO_PATTERN;
                case RECURSIVE -> Status.RECURSIVE;
                case TOO_COMPLEX -> Status.TOO_COMPLEX;
            };
            List<Row> rows = new ArrayList<>();
            var elements = result.getPreviewElements();
            int totalRows = elements == null ? 0 : elements.size();
            if (elements != null) {
                for (int i = 0; i < Math.min(totalRows, MAX_DISPLAY_ROWS); i++) {
                    Row row = display(elements.get(i));
                    if (row != null) rows.add(row);
                }
            }
            Evidence evidence = status == Status.OK
                    ? initialMaterials(result.getTask(), selected, target, (int) amount, captureRoutes) : null;
            if (evidence != null && !evidence.quantity().fingerprint().isEmpty() && prepared != null) prepared.accept(result.getTask());
            return new NativePatternPreview(status, rows, totalRows - rows.size(),
                    evidence == null ? Map.of() : evidence.external(), evidence != null, System.nanoTime() - started,
                    evidence == null ? "" : evidence.quantity().fingerprint(),
                    evidence == null ? null : evidence.quantity().routes());
        } catch (ArithmeticException overflow) {
            return failed(Status.UNSAFE_QUANTITY, started);
        } catch (RuntimeException | LinkageError failure) {
            return failed(Status.FAILED, started);
        }
    }

    /** 检查所选根样板的已知算术，防止 RS v6 正数回绕；不声称已验证它递归选择的全部内部步骤。 */
    static boolean rootQuantitySafe(ICraftingPattern pattern, ItemStack target, long amount) {
        if (amount <= 0 || amount > Integer.MAX_VALUE) return false;
        try {
            long perCraft = 0;
            for (ItemStack output : pattern.getOutputs()) {
                if (!output.isEmpty() && API.instance().getComparer().isEqualNoQuantity(output, target)) {
                    if (!capFree(output)) return false;
                    perCraft = Math.addExact(perCraft, output.getCount());
                    if (!pattern.isProcessing()) break;
                }
            }
            if (perCraft <= 0 || perCraft > Integer.MAX_VALUE) return false;
            long crafts = (amount - 1) / perCraft + 1;
            long itemInputs = maximumInputs(pattern.getInputs(), ItemStack::getCount);
            long fluidInputs = maximumInputs(pattern.getFluidInputs(), FluidStack::getAmount);
            long itemOutputs = sum(pattern.getOutputs(), ItemStack::getCount);
            if (!pattern.isProcessing()) {
                itemOutputs = Math.addExact(itemOutputs, sum(pattern.getByproducts(), ItemStack::getCount));
            }
            long fluidOutputs = sum(pattern.getFluidOutputs(), FluidStack::getAmount);
            return safeProduct(crafts, itemInputs) && safeProduct(crafts, fluidInputs)
                    && safeProduct(crafts, itemOutputs) && safeProduct(crafts, fluidOutputs);
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private static boolean safeProduct(long crafts, long quantity) {
        return quantity >= 0 && Math.multiplyExact(crafts, quantity) <= Integer.MAX_VALUE;
    }

    private static <T> long maximumInputs(List<? extends List<T>> slots, ToIntFunction<T> amount) {
        long total = 0;
        for (List<T> choices : slots) {
            int maximum = 0;
            for (T choice : choices) maximum = Math.max(maximum, amount.applyAsInt(choice));
            total = Math.addExact(total, maximum);
        }
        return total;
    }

    private static <T> long sum(List<T> values, ToIntFunction<T> amount) {
        long total = 0;
        for (T value : values) total = Math.addExact(total, amount.applyAsInt(value));
        return total;
    }

    /** start 后、首次 native update 之前读取实际两私盘，仅核对已真实收到的来源总量。 */
    @Nullable
    static Map<FrozenKey, Long> initialHolding(PatternTaskAccessor access) {
        try {
            var itemDisk = access.rsi$getInitialHoldingItems();
            var fluidDisk = access.rsi$getInitialHoldingFluids();
            if (itemDisk == null || fluidDisk == null) return null;
            var items = itemDisk.getStacks();
            var fluids = fluidDisk.getStacks();
            if ((long) items.size() + fluids.size() > MAX_EXTERNAL_KEYS) return null;
            Map<FrozenKey, Long> actual = new LinkedHashMap<>();
            long bytes = 0;
            for (ItemStack item : items) {
                if (!capFree(item) || !fitsTagBudget(item.getTag(), bytes)
                        || !add(actual, FrozenKey.queryItem(item), item.getCount())) return null;
                bytes += 128L + 2L * (item.getTag() == null ? 0 : item.getTag().sizeInBytes());
            }
            for (FluidStack fluid : fluids) {
                if (fluid.isEmpty() || !fitsTagBudget(fluid.getTag(), bytes)
                        || !add(actual, FrozenKey.queryFluid(fluid), fluid.getAmount())) return null;
                bytes += 128L + 2L * (fluid.getTag() == null ? 0 : fluid.getTag().sizeInBytes());
            }
            return actual;
        } catch (RuntimeException | LinkageError unknown) {
            return null;
        }
    }
    private static boolean capFree(ItemStack stack) {
        return !stack.isEmpty() && stack.areCapsCompatible((CapabilityDispatcher) null);
    }

    /** 由实际 task.start 使用的两张原始表冻结 material；不能使用会丢空 Tag 的 task NBT 或预览行。 */
    @Nullable
    private static Evidence initialMaterials(@Nullable ICraftingTask task,
                                                  ICraftingPattern selected, ItemStack target, int amount, boolean captureRoutes) {
        if (task == null || task.getClass() != CraftingTask.class || !(task instanceof PatternTaskAccessor access)
                || task.getPattern() != selected || task.getQuantity() != amount || task.getRequested() == null) {
            return null;
        }
        var requested = task.getRequested().getItem();
        if (requested == null || !sameItem(target, requested)) return null;
        var items = access.rsi$getToExtractInitial();
        var fluids = access.rsi$getToExtractInitialFluids();
        if (items == null || fluids == null || (long) items.size() + fluids.size() > MAX_EXTERNAL_KEYS) return null;
        Map<FrozenKey, Long> external = new LinkedHashMap<>();
        long bytes = 0;
        try {
            for (var entry : items.getStacks()) {
                ItemStack raw = entry.getStack();
                if (!capFree(raw) || !fitsTagBudget(raw.getTag(), bytes)) return null;
                FrozenKey key = FrozenKey.item(raw);
                if (!sameItem(raw, key.itemStack(1))) return null;
                bytes = Math.addExact(bytes, key.payloadBytes());
                if (bytes > MAX_EXTERNAL_BYTES || !add(external, key, raw.getCount())) return null;
            }
            for (var entry : fluids.getStacks()) {
                FluidStack raw = entry.getStack();
                if (raw.isEmpty() || !fitsTagBudget(raw.getTag(), bytes)) return null;
                FrozenKey key = FrozenKey.fluid(raw);
                if (!sameFluid(raw, key.fluidStack(1))) return null;
                bytes = Math.addExact(bytes, key.payloadBytes());
                if (bytes > MAX_EXTERNAL_BYTES || !add(external, key, raw.getAmount())) return null;
            }
            var proof = NativePatternQuantityProof.prove(access, target, amount, external, captureRoutes);
            return proof == null ? null : new Evidence(Map.copyOf(external), proof);
        } catch (RuntimeException | LinkageError unsupported) {
            return null;
        }
    }

    private static boolean fitsTagBudget(@Nullable CompoundTag tag, long used) {
        int bytes = tag == null ? 0 : tag.sizeInBytes();
        return bytes >= 0 && 128L + 2L * bytes <= MAX_EXTERNAL_BYTES - used;
    }

    private static boolean add(Map<FrozenKey, Long> external, FrozenKey key, int amount) {
        // 已达原生 int 饱和点时无法证明真实外料总数，不能把上限误作精确数。
        if (amount <= 0 || amount == Integer.MAX_VALUE) return false;
        long total = external.merge(key, (long) amount, Math::addExact);
        return total < Integer.MAX_VALUE;
    }

    private static boolean sameItem(ItemStack left, ItemStack right) {
        return capFree(left) && capFree(right) && left.getItem() == right.getItem()
                && Objects.equals(left.getTag(), right.getTag())
                && ItemStack.isSameItemSameTags(left, right);
    }

    private static boolean sameFluid(FluidStack left, FluidStack right) {
        return !left.isEmpty() && !right.isEmpty() && left.getFluid() == right.getFluid()
                && Objects.equals(left.getTag(), right.getTag())
                && FluidStack.areFluidStackTagsEqual(left, right);
    }

    /** 当次联合预算只读所需资源的原生公开缓存下界，不复制整份库存。 */
    @Nullable
    static Map<FrozenKey, Long> readStock(INetwork network, Set<FrozenKey> keys) {
        if (keys.size() > MAX_EXTERNAL_KEYS) return null;
        var itemCache = network.getItemStorageCache();
        var fluidCache = network.getFluidStorageCache();
        var items = itemCache == null ? null : itemCache.getList();
        var fluids = fluidCache == null ? null : fluidCache.getList();
        if (items == null || fluids == null) return null;
        try {
            Map<FrozenKey, Long> result = new LinkedHashMap<>();
            for (FrozenKey key : keys) {
                if (key.kind() == FrozenKey.Kind.ITEM) {
                    ItemStack template = key.itemStack(1);
                    if (!capFree(template)) return null;
                    ItemStack found = items.get(template, IComparer.COMPARE_NBT);
                    if (items instanceof IndexedStackList<?> && template.getTag() != null && template.getTag().isEmpty()
                            && found != null && !found.isEmpty()) {
                        // 原有IndexedStackList故意归一化空tag，不能把其可见行当原始身份。
                        // 仅在该实际别名涉及原生证明时，点查已证来源的原始空tag余额。
                        Long rawAmount = readRawEmptyTag(network, itemCache.getStorages(), template);
                        if (rawAmount == null) return null;
                        result.put(key, rawAmount);
                    } else {
                        if (found != null && !found.isEmpty() && !sameItem(template, found)) return null;
                        result.put(key, found == null || found.isEmpty() ? 0L : (long) found.getCount());
                    }
                } else {
                    FluidStack template = key.fluidStack(1);
                    if (template.isEmpty()) return null;
                    FluidStack found = fluids.get(template, IComparer.COMPARE_NBT);
                    if (found != null && !found.isEmpty() && !sameFluid(template, found)) return null;
                    result.put(key, found == null || found.isEmpty() ? 0L : (long) found.getAmount());
                }
            }
            return network.getItemStorageCache() == itemCache && network.getFluidStorageCache() == fluidCache
                    && itemCache.getList() == items && fluidCache.getList() == fluids ? Map.copyOf(result) : null;
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    @Nullable private static Long readRawEmptyTag(INetwork network, Iterable<? extends IStorage<ItemStack>> storages,
                                                   ItemStack template) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<IStorage<?>, Boolean>());
        long amount = 0;
        for (IStorage<ItemStack> storage : storages) {
            IStorage<?> parent = NativePatternExtractionFence.physicalSource(network, storage, ItemStack.EMPTY);
            if (parent == null) return null; // 未证源不能被说成不存在原始空tag。
            if (storage.getAccessType() == AccessType.INSERT || !seen.add(parent)) continue;
            long found;
            if (parent instanceof UnifiedBoundDisk<?> unified) found = unified.patternRawEmptyTagAmount(template);
            else {
                ItemStack actual = storage.extract(template, Integer.MAX_VALUE, IComparer.COMPARE_NBT, Action.SIMULATE);
                if (actual == null || !actual.isEmpty() && !sameItem(template, actual)) return null;
                found = actual.getCount();
            }
            amount = Math.min(Integer.MAX_VALUE, amount + Math.min(found, Integer.MAX_VALUE));
        }
        return amount;
    }

    @Nullable private static Map<FrozenKey, Long> simulationFailure(String reason) {
        RsiCore.LOGGER.warn("[RSI-Pattern] 联合取料模拟未获证明: {}", reason);
        return null;
    }

    /** 对联合去重后的实际需求仅模拟一次，禁止重复分片或改写任意物料。 */
    @Nullable
    static Map<FrozenKey, Long> simulateStock(INetwork network, Map<FrozenKey, Long> required) {
        if (required.size() > MAX_EXTERNAL_KEYS) return null;
        // 先验证整组数量，任何超界键都不能触发部分模拟。
        for (Long amount : required.values()) {
            if (amount == null || amount < 0 || amount > Integer.MAX_VALUE) return null;
        }
        var itemCache = network.getItemStorageCache();
        var fluidCache = network.getFluidStorageCache();
        var items = itemCache == null ? null : itemCache.getList();
        var fluids = fluidCache == null ? null : fluidCache.getList();
        if (items == null || fluids == null) return null;
        try (var fence = NativePatternExtractionFence.open(network, Action.SIMULATE)) {
            if (fence == null) return simulationFailure("当前原生网络、版本、比较器或真实来源钩子未获证明");
            Map<FrozenKey, Long> result = new LinkedHashMap<>();
            for (var entry : required.entrySet()) {
                FrozenKey key = entry.getKey();
                long amount = entry.getValue();
                // 数量已在执行任何模拟前全部检查。
                if (amount == 0) {
                    result.put(key, 0L);
                    continue;
                }
                int requested = (int) amount;
                if (key.kind() == FrozenKey.Kind.ITEM) {
                    ItemStack template = key.itemStack(1);
                    if (!capFree(template) || !fence.expect(template, requested)) return simulationFailure("物品请求身份非法");
                    ItemStack found = network.extractItem(template, requested, Action.SIMULATE);
                    if (found == null || !fence.simulated(template, found.getCount())) {
                        return simulationFailure(fence.failureSummary());
                    }
                    if (found.isEmpty()) result.put(key, 0L);
                    else {
                        if (!sameItem(template, found) || found.getCount() > requested) {
                            return simulationFailure("物品聚合回执身份或数量非法");
                        }
                        result.put(key, (long) found.getCount());
                    }
                } else {
                    FluidStack template = key.fluidStack(1);
                    if (template.isEmpty() || !fence.expect(template, requested)) return simulationFailure("流体请求身份非法");
                    FluidStack found = network.extractFluid(template, requested, Action.SIMULATE);
                    if (found == null || !fence.simulated(template, found.getAmount())) {
                        return simulationFailure(fence.failureSummary());
                    }
                    if (found.isEmpty()) result.put(key, 0L);
                    else {
                        if (!sameFluid(template, found) || found.getAmount() > requested) {
                            return simulationFailure("流体聚合回执身份或数量非法");
                        }
                        result.put(key, (long) found.getAmount());
                    }
                }
            }
            return network.getItemStorageCache() == itemCache && network.getFluidStorageCache() == fluidCache
                    && itemCache.getList() == items && fluidCache.getList() == fluids ? Map.copyOf(result)
                    : simulationFailure("模拟期间原生库存视图发生变化");
        } catch (RuntimeException | LinkageError failure) {
            return simulationFailure("原生模拟异常: " + failure.getClass().getSimpleName());
        }
    }

    /** RS 1.12.4 两种公开展示元素的 write 契约：资源载荷后为 int/bool/int。仅保留原生展示值。 */
    @Nullable
    static Row display(ICraftingPreviewElement element) {
        try {
            ResourceLocation id;
            CompoundTag tag;
            boolean fluid;
            if (element != null && element.getClass() == ItemCraftingPreviewElement.class) {
                ItemStack stack = ((ItemCraftingPreviewElement) element).getStack();
                id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                tag = stack.getTag();
                fluid = false;
            } else if (element != null && element.getClass() == FluidCraftingPreviewElement.class) {
                FluidStack stack = ((FluidCraftingPreviewElement) element).getStack();
                id = ForgeRegistries.FLUIDS.getKey(stack.getFluid());
                tag = stack.getTag();
                fluid = true;
            } else return null;
            if (id == null || id.toString().length() > 240) return null;
            FriendlyByteBuf wire = new FriendlyByteBuf(Unpooled.buffer(128, MAX_ROW_BYTES));
            try {
                element.write(wire);
                int offset = wire.writerIndex() - 9;
                if (offset < 1) return null;
                int available = wire.getInt(offset);
                int toCraft = wire.getInt(offset + 5);
                if (available < 0 || toCraft < 0) return null;
                boolean missing = wire.getBoolean(offset + 4);
                // 保留原始变体用于草稿图标，不能从截断后的展示字符串反推 NBT。
                IngredientKey gapKey = missing && toCraft > 0 && (fluid || tag != null)
                        && (tag == null || tag.sizeInBytes() <= NativePatternPreview.MAX_GAP_TAG_BYTES)
                        ? gapKey(element) : null;
                return new Row(fluid, id, variant(tag), available, missing, toCraft, gapKey);
            } finally {
                wire.release();
            }
        } catch (RuntimeException | LinkageError unsupported) {
            return null;
        }
    }

    @Nullable
    private static IngredientKey gapKey(ICraftingPreviewElement element) {
        try {
            ItemStack display = element instanceof ItemCraftingPreviewElement item ? item.getStack()
                    : FluidTokenItem.token(((FluidCraftingPreviewElement) element).getStack());
            return display.isEmpty() ? null : IngredientKey.of(display);
        } catch (RuntimeException | LinkageError unsupported) {
            return null;
        }
    }

    private static String variant(@Nullable CompoundTag tag) {
        if (tag == null) return "";
        if (tag.sizeInBytes() > 512) return "…";
        String text = tag.toString();
        return text.length() <= MAX_VARIANT_CHARS ? text : text.substring(0, MAX_VARIANT_CHARS - 1) + "…";
    }

    private static NativePatternPreview failed(Status status, long started) {
        return NativePatternPreview.failure(status, System.nanoTime() - started);
    }
}
