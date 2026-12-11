package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.registry.ModType;
import com.google.common.collect.MapMaker;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.graph.CraftNode.MachineTarget;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.ExtractionLedger.ReservationToken;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.service.InstantBatchDelegate;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.items.IItemHandler;
import org.jetbrains.annotations.NotNull;
import javax.annotation.Nullable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

final class BiomancyBatchDelegate extends InstantBatchDelegate {
    private static final Map<BlockEntity, UUID> MACHINE_IDENTITIES = new MapMaker().weakKeys().makeMap();

    private ServerPlayer player;
    private ServerLevel level;
    private ResourceKey<Level> dimension;
    private BlockPos pos;
    private Recipe<?> recipe;
    private BlockEntity preparedMachine;
    private BiomancyFuelLoad fuelLoad;
    private boolean sharedMaterials;
    private final List<PlacedInput> placedInputs = new ArrayList<>();
    private final List<ItemStack> unplacedInputs = new ArrayList<>();
    private final List<ItemStack> injectedFuel = new ArrayList<>();
    private final List<ItemStack> refundablePlannedFuel = new ArrayList<>();
    @Nullable private MachineTarget frozenMachine;
    private List<ItemStack> bioForgeRecoveredInputs = List.of();
    private boolean bioForgeStarted;
    private boolean bioForgeConsumedNutrients;
    /** 最近一次启动失败的具体原因，供执行链写入故障报告。 */
    @Nullable
    private String startFailureDetail;

    static UUID machineIdentity(BlockEntity machine) {
        return MACHINE_IDENTITIES.computeIfAbsent(machine, ignored -> UUID.randomUUID());
    }

    @Nullable
    static ItemStack fuelSlot(BlockEntity machine) {
        Object slot = invoke(machine, "getStackInFuelSlot");
        return slot instanceof ItemStack stack ? stack.copy() : null;
    }

    @Override
    public boolean bindFrozenMachine(MachineTarget target) {
        if (!(target.state() instanceof BiomancyNutrientPlan.FrozenRun)) return false;
        frozenMachine = target;
        return true;
    }

    @Override
    public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, BlockPos pos) {
        if (frozenMachine == null) return super.prepare(player, recipeId, dim, pos);
        if (!frozenMachine.dimension().equals(dim) || !frozenMachine.position().equals(pos)
                || !validateAndInit(player, recipeId, dim, pos) || !matchesFrozenMachine() || !hasCurrentBinding(player)) {
            return PreparationResult.fatal("生物科技机器在规划后已更换或解绑");
        }
        if (!hasEmptyMachineSlots()) return PreparationResult.retry("生物科技机器槽位已被占用");
        return matchesFrozenNutrients() ? PreparationResult.ready()
                : PreparationResult.fatal("生物科技机器的营养或燃料槽已变化");
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        this.player = player;
        this.pos = pos;
        ServerLevel resolved = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (resolved == null || !resolved.hasChunkAt(pos)) return false;
        BlockEntity machine = resolved.getBlockEntity(pos);
        Recipe<?> found = BiomancyDigestingRecipeResolver.resolve(resolved, recipeId);
        if (machine == null || found == null || !found.getClass().getName().startsWith(
                "com.github.elenterius.biomancy.crafting.recipe.")) return false;
        if (!machineMatchesRecipe(machine, found)) return false;
        this.level = resolved;
        this.dimension = resolved.dimension();
        this.recipe = found;
        this.preparedMachine = machine;
        this.machineDim = resolved.dimension().location();
        this.machineServer = player.server;
        this.bioForgeStarted = false;
        this.bioForgeConsumedNutrients = false;
        this.bioForgeRecoveredInputs = List.of();
        this.startFailureDetail = null;
        resetInstantBatch();
        this.unplacedInputs.clear();
        this.placedInputs.clear();
        this.injectedFuel.clear();
        this.refundablePlannedFuel.clear();
        return true;
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipeSlots());
    }

    List<IngredientSpec> recipeSlots() {
        ModRecipeHandler handler = recipe == null
                ? null : ModRecipeHandlers.claimFor(recipe).winner();
        return handler == null ? null : handler.getIngredients(recipe);
    }

    @Override
    protected boolean supportsInstantBatch() {
        return isBioForge();
    }

    /**
     * 生物炼金台每次执行都会扣掉配方营养，因此一批执行的总需求不能超过燃料槽容量：
     * 否则一批跑到中途营养耗尽，结果槽变空，整批启动会被判成失败。
     */
    @Override
    protected int instantBatchCapacity() {
        if (!isBioForge() || level == null || recipe == null || !level.hasChunkAt(pos)) {
            return MAX_INSTANT_BATCH;
        }
        BlockEntity machine = level.getBlockEntity(pos);
        if (machine == null) return MAX_INSTANT_BATCH;
        int cost = nutrientCost(machine);
        int capacity = number(invoke(fuelHandler(machine), "getMaxFuelAmount"), -1);
        if (cost <= 0 || capacity <= 0) return MAX_INSTANT_BATCH;
        return Math.max(1, Math.min(MAX_INSTANT_BATCH, capacity / cost));
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        startFailureDetail = null;
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.isEmpty()) return false;
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, dimension, pos).orElse(null));
        }
        if (storageEndpoint() == null && !hasStorageAccess()) return false;

        List<ItemStack> inputs = new ArrayList<>();
        try (ExtractionLedger ledger = materialAccess().newLedger()) {
            ledger.setStorageEndpoint(storageEndpoint());
            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) continue;
                ItemStack reserved = MaterialAccess.ensureMaterialAvailable(
                        player, dimension, pos, spec.ingredient(), spec.count(), ledger);
                if (reserved.isEmpty()) return false;
                inputs.add(reserved.copy());
            }
            if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
            sharedMaterials = false;
            if (startWithNutrients(player, inputs)) return true;
            ledger.retainCommittedRefunds(isBioForge() ? bioForgeRecoveredInputs : unplacedInputs);
            ledger.refundCommittedToEndpoint(storageEndpoint(), player);
            bioForgeRecoveredInputs = List.of();
            unplacedInputs.clear();
            return false;
        }
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         ExtractionLedger sharedLedger) {
        startFailureDetail = null;
        this.sharedMaterials = true;
        if (isBioForge()) {
            bioForgeRecoveredInputs = materials.stream().filter(stack -> stack != null && !stack.isEmpty())
                    .map(ItemStack::copy).toList();
        } else {
            rememberUnplacedInputs(materials);
        }
        if (sharedLedger.storageEndpoint() != null) setStorageEndpoint(sharedLedger.storageEndpoint());
        if (storageEndpoint() == null) setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, dimension, pos).orElse(null));
        return startWithNutrients(player, materials);
    }

    @Override
    protected boolean startOperationImpl(OperationStartContext context) {
        if (frozenMachine == null) return super.startOperationImpl(context);
        startFailureDetail = null;
        var run = (BiomancyNutrientPlan.FrozenRun) frozenMachine.state();
        var materials = context.inputSlots();
        int mainSlots = Math.min(run.mainSlots(), materials.size());
        var main = materials.subList(0, mainSlots);
        var fuel = materials.subList(mainSlots, materials.size());
        sharedMaterials = true;
        refundablePlannedFuel.clear();
        fuel.forEach(stack -> refundablePlannedFuel.add(stack.copy()));
        if (isBioForge()) bioForgeRecoveredInputs = main.stream().map(ItemStack::copy).toList();
        else rememberUnplacedInputs(main);
        if (context.ledger().storageEndpoint() != null) setStorageEndpoint(context.ledger().storageEndpoint());
        if (context.buffered() || mainSlots != run.mainSlots() || !matchesFrozenMachine()
                || !hasEmptyMachineSlots() || !hasCurrentBinding(context.player()) || !matchesFrozenNutrients()) {
            return failStart("生物科技机器的发料条件已变化");
        }
        Object handler = fuelHandler(preparedMachine);
        int cost = preparedNutrientCost(preparedMachine, handler, main);
        if (cost != run.cost() || !matchesPlannedFuel(run.nutrients(), fuel, handler)) {
            return failStart("实际材料或营养成本与计划不符");
        }
        int previous = fuelAmount(preparedMachine);
        var resident = stack(invoke(preparedMachine, "getStackInFuelSlot")).copy();
        fuelLoad = new BiomancyFuelLoad(storageEndpoint(), context.player());
        boolean started = false;
        bioForgeConsumedNutrients = false;
        try {
            if (run.nutrients().residentUsed() > 0 && !refuelExactly(handler, resident, run.nutrients().residentUsed())) {
                return failStart("机器未按计划吸收槽内燃料");
            }
            for (var stack : fuel) {
                if (!matchesFrozenMachine() || !stack(invoke(preparedMachine, "getStackInFuelSlot")).isEmpty()) return false;
                fuelLoad.changingMachine();
                refundablePlannedFuel.remove(0);
                if (!invokeVoid(preparedMachine, "setStackInFuelSlot", stack.copy())
                        || !refuelExactly(handler, stack, stack.getCount())) return failStart("机器未按计划吸收外部燃料");
            }
            started = matchesFrozenMachine() && hasEmptyMachineSlots() && hasCurrentBinding(context.player())
                    && fuelAmount(preparedMachine) >= cost
                    && (isBioForge() ? startBioForge(context.player(), main) : placeInputs(context.player(), main));
            if (started) refundablePlannedFuel.clear();
            return started;
        } finally {
            if (fuelLoad.finish(started, bioForgeConsumedNutrients,
                    () -> matchesFrozenMachine() && restoreFuel(handler, previous, resident))) {
                refundablePlannedFuel.clear();
                fuel.forEach(stack -> refundablePlannedFuel.add(stack.copy()));
            }
            fuelLoad = null;
        }
    }

    private boolean matchesFrozenMachine() {
        return hasPreparedMachine() && frozenMachine != null
                && ((BiomancyNutrientPlan.FrozenRun) frozenMachine.state()).machine().equals(machineIdentity(preparedMachine));
    }

    private boolean matchesFrozenNutrients() {
        var frozen = (BiomancyNutrientPlan.FrozenRun) frozenMachine.state();
        if (!(invoke(preparedMachine, "getStackInFuelSlot") instanceof ItemStack resident)) return false;
        var current = machineStock(fuelHandler(preparedMachine), resident);
        var identity = resident.isEmpty() ? null : StackKey.of(resident, true);
        return current != null && (resident.isEmpty() || Objects.equals(frozen.resident(), identity))
                && BiomancyNutrientPlan.canReplay(frozen.nutrients(), current, frozen.cost());
    }

    private static boolean matchesPlannedFuel(BiomancyNutrientPlan.Run run, List<ItemStack> fuel, Object handler) {
        if (fuel.size() != run.externalFuel().size()) return false;
        for (int i = 0; i < fuel.size(); i++) {
            var actual = fuel.get(i);
            var planned = run.externalFuel().get(i);
            if (actual.getCount() != planned.count() || !StackKey.of(actual, true).equals(planned.key())
                    || machineFuelValue(handler, actual) != planned.value()) return false;
        }
        return true;
    }

    private boolean startWithNutrients(ServerPlayer player, List<ItemStack> materials) {
        if (isBioForge()) bioForgeRecoveredInputs = materials.stream().map(ItemStack::copy).toList();
        else rememberUnplacedInputs(materials);
        if (!hasEmptyMachineSlots()) {
            return failStart("生物科技机器已更换，或机器槽位已被占用");
        }
        if (!hasCurrentBinding(player)) {
            return failStart("生物科技机器绑定已失效");
        }
        Object handler = fuelHandler(preparedMachine);
        int previous = number(invoke(handler, "getFuelAmount"), -1);
        Object rawSlot = invoke(preparedMachine, "getStackInFuelSlot");
        if (previous < 0 || !(rawSlot instanceof ItemStack slot)) return failStart("无法读取机器营养状态");
        int cost = preparedNutrientCost(preparedMachine, handler, materials);
        if (cost < 0) return failStart("无法从本次发料的实物确定营养成本");
        var startingFuel = slot.copy();
        bioForgeConsumedNutrients = false;
        fuelLoad = new BiomancyFuelLoad(storageEndpoint(), player);
        boolean started = false;
        try {
            started = prepareNutrients(player, cost, handler, startingFuel) && (isBioForge()
                    ? startBioForge(player, materials) : placeInputs(player, materials));
            return started;
        } finally {
            boolean restored = fuelLoad.finish(started, bioForgeConsumedNutrients,
                    () -> level.getBlockEntity(pos) == preparedMachine && restoreFuel(handler, previous, startingFuel));
            fuelLoad = null;
            if (restored) injectedFuel.clear();
        }
    }

    /** 启动前先计算一整份燃料清单，再扣取实物；槽内燃料只记入这台机器。 */
    private boolean prepareNutrients(ServerPlayer player, int cost, Object handler, ItemStack resident) {
        int required = nutrientDemand(cost, batchExecutions());
        var local = machineStock(handler, resident);
        if (local == null || local.capacity() < required) return failStart("营养需求超过机器当前容量");
        if (local.amount() >= required) return true;
        List<BiomancyNutrientPlan.Run> plan;
        try {
            plan = BiomancyNutrientPlan.freeze(local, List.of(), List.of(required));
            if (plan == null) {
                plan = BiomancyNutrientPlan.freeze(local, freezeFuelSupplies(materialAccess().available(player, storageEndpoint()), handler), List.of(required));
            }
        } catch (BiomancyNutrientPlan.Limit limit) {
            return failStart("营养燃料组合超过计算上限");
        }
        if (plan == null) {
            // 迁移期间保留未冻结入口的既有取料方式；任务账户不会在发料栈内启动补造。
            return ensureNutrients(player, cost);
        }
        var run = plan.get(0);
        try (ExtractionLedger ledger = materialAccess().newLedger()) {
            ledger.setStorageEndpoint(storageEndpoint());
            var fuelStacks = new ArrayList<ItemStack>(run.externalFuel().size());
            var reservations = new ArrayList<ReservationToken>(run.externalFuel().size());
            for (var fuel : run.externalFuel()) {
                int mark = ledger.reservationMark();
                ItemStack reserved = ledger.reserveExactAcrossNetworkAndInventory(
                        fuel.key().toStack(), fuel.count(), storageEndpoint(), player);
                if (reserved.getCount() != fuel.count() || !fuel.key().equals(StackKey.of(reserved, true))
                        || machineFuelValue(handler, reserved) != fuel.value()) return failStart("预留的营养燃料已失效");
                fuelStacks.add(reserved.copy());
                reservations.add(ledger.tokenSince(mark));
            }
            // 端点读写可能使状态失效，扣取和投料前都检查机器与原燃料槽。
            if (!canReplayFuel(player, handler, resident, local, run, required)) {
                return failStart("机器绑定、营养或燃料槽已变化");
            }
            if (!fuelStacks.isEmpty()) {
                if (!ledger.commitToEndpoint(storageEndpoint(), player)) return failStart("营养燃料扣取失败");
                fuelLoad.track(ledger, reservations);
                if (!canReplayFuel(player, handler, resident, local, run, required)) {
                    return failStart("扣料后机器营养或燃料槽已变化");
                }
            }
            if (run.residentUsed() > 0 && !refuelExactly(handler, resident, run.residentUsed())) {
                return failStart("机器未按计划吸收槽内燃料");
            }
            for (int index = 0; index < fuelStacks.size(); index++) {
                ItemStack fuel = fuelStacks.get(index);
                if (!hasPreparedMachine() || !stack(invoke(preparedMachine, "getStackInFuelSlot")).isEmpty()) {
                    return failStart("机器燃料槽已被占用，无法装入预留燃料");
                }
                fuelLoad.changingMachine();
                fuelLoad.handingOff(reservations.get(index));
                if (!invokeVoid(preparedMachine, "setStackInFuelSlot", fuel.copy())) {
                    return failStart("机器拒绝预留燃料入槽");
                }
                injectedFuel.add(fuel.copy());
                if (!refuelExactly(handler, fuel, fuel.getCount())) return failStart("机器未按计划吸收预留燃料");
                injectedFuel.clear();
            }
            return hasEmptyMachineSlots() && hasCurrentBinding(player) && fuelAmount(preparedMachine) >= required
                    || failStart("发料前机器营养不足或机器槽位已变化");
        }
    }

    private boolean canReplayFuel(ServerPlayer player, Object handler, ItemStack resident,
            BiomancyNutrientPlan.MachineStock expected, BiomancyNutrientPlan.Run run, int cost) {
        if (!hasEmptyMachineSlots() || !hasCurrentBinding(player)) return false;
        Object raw = invoke(preparedMachine, "getStackInFuelSlot");
        if (!(raw instanceof ItemStack current) || !ItemStack.matches(resident, current)) return false;
        var stock = machineStock(handler, current);
        return expected.equals(stock) && BiomancyNutrientPlan.canReplay(run, stock, cost);
    }

    @Nullable
    static BiomancyNutrientPlan.MachineStock machineStock(Object handler, ItemStack resident) {
        int amount = number(invoke(handler, "getFuelAmount"), -1);
        int capacity = number(invoke(handler, "getMaxFuelAmount"), -1);
        if (amount < 0 || capacity < amount) return null;
        return new BiomancyNutrientPlan.MachineStock(amount, capacity, resident.getCount(),
                machineFuelValue(handler, resident));
    }

    private static int machineFuelValue(Object handler, ItemStack fuel) {
        return !fuel.isEmpty() && Boolean.TRUE.equals(invoke(handler, "isValidFuel", fuel))
                ? Math.max(0, number(invoke(handler, "getFuelValue", fuel), -1)) : 0;
    }

    private boolean refuelExactly(Object handler, ItemStack before, int count) {
        int amount = number(invoke(handler, "getFuelAmount"), -1);
        int value = machineFuelValue(handler, before);
        if (amount < 0 || !ItemStack.matches(before, stack(invoke(preparedMachine, "getStackInFuelSlot")))) return false;
        fuelLoad.changingMachine();
        if (!invokeVoid(preparedMachine, "refuel")) return false;
        var remaining = before.copy();
        remaining.shrink(count);
        Object actual = invoke(preparedMachine, "getStackInFuelSlot");
        return actual instanceof ItemStack current && ItemStack.matches(remaining, current)
                && number(invoke(handler, "getFuelAmount"), -1) == amount + count * value;
    }

    static List<BiomancyNutrientPlan.Supply> freezeFuelSupplies(Map<StackKey, Long> available, Object handler) {
        Ingredient paste = nutrientPasteIngredient();
        var result = new ArrayList<BiomancyNutrientPlan.Supply>();
        available.forEach((key, count) -> {
            if (count <= 0L) return;
            ItemStack item = key.toStack();
            int value = machineFuelValue(handler, item);
            if (value > 0) result.add(new BiomancyNutrientPlan.Supply(key, count, value, item.getMaxStackSize()));
        });
        result.sort((first, second) -> {
            ItemStack a = first.key().toStack();
            ItemStack b = second.key().toStack();
            int order = Boolean.compare(paste.test(b), paste.test(a));
            if (order == 0) order = BiomancyFuelPolicy.compare(first.value(), fuelId(a), second.value(), fuelId(b));
            return order != 0 ? order : Objects.toString(first.key().tag(), "").compareTo(
                    Objects.toString(second.key().tag(), ""));
        });
        return result;
    }

    private boolean hasPreparedMachine() {
        return level != null && preparedMachine != null && level.hasChunkAt(pos)
                && level.getBlockEntity(pos) == preparedMachine && !preparedMachine.isRemoved()
                && machineMatchesRecipe(preparedMachine, recipe);
    }

    private boolean hasEmptyMachineSlots() {
        return hasPreparedMachine() && (isBioForge()
                || emptyInventory(invoke(preparedMachine, "getInputInventory"))
                    && emptyInventory(invoke(preparedMachine, "getOutputInventory")));
    }

    private boolean hasCurrentBinding(ServerPlayer player) {
        return AltarBindingRegistry.getBoundMachinesForRecipe(player, ModType.byId(typeForRecipe(recipe)), recipe.getId())
                .stream().anyMatch(binding -> binding.dim().equals(dimension.location()) && binding.pos().equals(pos));
    }

    private static boolean emptyInventory(Object inventory) {
        return inventory instanceof IItemHandler handler && handler.getSlots() > 0
                && allSlotsEmpty(inventory);
    }

    private int preparedNutrientCost(BlockEntity machine, Object fuel, List<ItemStack> materials) {
        if (isBioForge()) return nutrientCost(machine);
        Object inventory = invoke(machine, "getInputInventory");
        if (!(inventory instanceof IItemHandler inputs)) return -1;
        var staged = new SimpleContainer(inputs.getSlots());
        if (ModIds.ID_BIOMANCY_BIO_LAB.equals(typeForRecipe(recipe))) {
            Object reactant = invoke(recipe, "getReactant");
            var specs = recipeSlots();
            if (!(reactant instanceof Ingredient ingredient) || specs == null) return -1;
            var layout = BiomancyBioLabInputLayout.plan(specs, ingredient, materials);
            if (layout == null || inputs.getSlots() != BiomancyBioLabInputLayout.INPUT_SLOTS) return -1;
            for (var entry : layout) {
                if (!canStage(inputs, entry.slot(), entry.stack())) return -1;
                staged.setItem(entry.slot(), entry.stack().copy());
            }
        } else if (!stageInputs(inputs, staged, materials)) {
            return -1;
        }
        int raw = number(invokeCompatible(recipe, "getCraftingCostNutrients", staged), -1);
        return raw < 0 ? -1 : number(invoke(fuel, "getFuelCost", raw), -1);
    }

    static boolean stageInputs(IItemHandler machine, SimpleContainer staged, List<ItemStack> materials) {
        for (ItemStack material : materials) {
            if (material == null || material.isEmpty()) continue;
            int slot = 0;
            for (; slot < machine.getSlots(); slot++) {
                if (!staged.getItem(slot).isEmpty() || !canStage(machine, slot, material)) continue;
                staged.setItem(slot, material.copy());
                break;
            }
            if (slot == machine.getSlots()) return false;
        }
        return true;
    }

    private static boolean canStage(IItemHandler machine, int slot, ItemStack stack) {
        return machine.getStackInSlot(slot).isEmpty() && machine.isItemValid(slot, stack)
                && machine.insertItem(slot, stack.copy(), true).isEmpty();
    }

    private boolean restoreFuel(Object handler, int amount, ItemStack slot) {
        if (!invokeVoid(handler, "setFuelAmount", amount)
                || !invokeVoid(preparedMachine, "setStackInFuelSlot", slot.copy())) return false;
        preparedMachine.setChanged();
        return number(invoke(handler, "getFuelAmount"), -1) == amount
                && ItemStack.matches(slot, stack(invoke(preparedMachine, "getStackInFuelSlot")));
    }

    @Nullable
    @Override
    public String lastStartFailureDetail() {
        return startFailureDetail;
    }

    /** 记录启动失败原因并返回 false，便于执行链把真实原因写进故障报告。 */
    private boolean failStart(String detail) {
        this.startFailureDetail = detail;
        return false;
    }

    private boolean isBioForge() {
        return ModIds.ID_BIOMANCY_BIO_FORGE.equals(typeForRecipe(recipe));
    }

    private boolean startBioForge(ServerPlayer player, List<ItemStack> materials) {
        if (level == null || recipe == null || materials == null || materials.isEmpty()
                || !level.hasChunkAt(pos)) {
            return failStart("bio forge: machine or reserved materials unavailable (chunk="
                    + (level != null && level.hasChunkAt(pos))
                    + ", materials=" + (materials == null ? "</null>" : materials.size()) + ")");
        }
        BlockEntity forge = level.getBlockEntity(pos);
        if (forge == null) return failStart("bio forge: machine block entity missing");

        results.clear();
        bioForgeRecoveredInputs = materials.stream().filter(stack -> stack != null && !stack.isEmpty())
                .map(ItemStack::copy).toList();
        try (BiomancyBioForgeInventory inventory = BiomancyBioForgeInventory.open(
                player.getInventory().items, materials)) {
            if (inventory == null) {
                return failStart("bio forge: cannot stage reserved materials into player inventory");
            }
            try {
                for (int execution = 0; execution < preparedExecutions(); execution++) {
                    AbstractContainerMenu menu = createBioForgeMenu(forge, player);
                    if (menu == null) {
                        results.clear();
                        return failStart("bio forge: menu creation failed (biomancy menu API unavailable)");
                    }
                    try {
                        if (!selectBioForgeRecipe(menu, player)) {
                            results.clear();
                            return failStart("bio forge: recipe selection rejected by machine menu");
                        }
                        ItemStack taken = takeBioForgeResult(menu, player);
                        if (taken.isEmpty()) {
                            results.clear();
                            return failStart("bio forge: result slot empty at execution "
                                    + (execution + 1) + "/" + preparedExecutions()
                                    + " (ingredients or nutrients rejected by recipe)");
                        }
                        bioForgeConsumedNutrients = true;
                        results.add(taken.copy());
                    } finally {
                        menu.removed(player);
                    }
                }
                results.addAll(inventory.remainingInputs());
                bioForgeStarted = true;
                markCraftStarted();
                return true;
            } finally {
                bioForgeRecoveredInputs = bioForgeStarted ? List.of() : inventory.remainingInputs();
            }
        } finally {
            if (!bioForgeStarted) recordFailureRecoveredInputs(bioForgeRecoveredInputs);
        }
    }

    @Nullable
    private AbstractContainerMenu createBioForgeMenu(BlockEntity forge, ServerPlayer player) {
        try {
            Class<?> menuClass = Class.forName("com.github.elenterius.biomancy.menu.BioForgeMenu");
            for (Method method : menuClass.getMethods()) {
                if (!method.getName().equals("createServerMenu") || method.getParameterCount() != 3) continue;
                Object menu = method.invoke(null, -1, player.getInventory(), forge);
                return menu instanceof AbstractContainerMenu container ? container : null;
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return null;
        }
        return null;
    }

    private boolean selectBioForgeRecipe(Object menu, ServerPlayer player) {
        return invokeVoid(menu, "setSelectedRecipe", recipe, player);
    }

    static ItemStack takeBioForgeResult(AbstractContainerMenu menu, ServerPlayer player) {
        Slot result = menu.getSlot(37);
        ItemStack displayed = result.getItem();
        return displayed.isEmpty() ? ItemStack.EMPTY
                : result.safeTake(displayed.getCount(), displayed.getCount(), player);
    }

    private final List<ItemStack> results = new ArrayList<>();

    private boolean placeInputs(ServerPlayer player, List<ItemStack> materials) {
        rememberUnplacedInputs(materials);
        if (level == null || !level.hasChunkAt(pos)) return false;
        BlockEntity machine = level.getBlockEntity(pos);
        Object inventory = invoke(machine, "getInputInventory");
        int slots = number(invoke(inventory, "getSlots"), 0);
        if (machine == null || inventory == null || slots == 0) return false;
        placedInputs.clear();
        if (ModIds.ID_BIOMANCY_BIO_LAB.equals(typeForRecipe(recipe))) {
            Object reactant = invoke(recipe, "getReactant");
            List<IngredientSpec> specs = recipeSlots();
            if (!(inventory instanceof IItemHandler input) || !(reactant instanceof Ingredient ingredient)
                    || specs == null || !placeBioLabInputs(input, specs, ingredient, materials)) return false;
            machine.setChanged();
            markCraftStarted();
            this.player = player;
            return true;
        }
        for (ItemStack material : materials) {
            if (material == null || material.isEmpty()) continue;
            boolean inserted = false;
            for (int slot = 0; slot < slots; slot++) {
                ItemStack existing = stack(invoke(inventory, "getStackInSlot", slot));
                if (!existing.isEmpty()) continue;
                Object valid = invoke(inventory, "isItemValid", slot, material);
                if (valid instanceof Boolean accepted && !accepted) continue;
                ItemStack remainder = stack(invoke(inventory, "insertItem", slot,
                        material.copy(), true));
                if (!remainder.isEmpty()) continue;
                remainder = stack(invoke(inventory, "insertItem", slot, material.copy(), false));
                int insertedCount = material.getCount() - remainder.getCount();
                if (insertedCount > 0) {
                    placedInputs.add(new PlacedInput(slot, material.copyWithCount(insertedCount)));
                    removeUnplacedInput(material, insertedCount);
                }
                if (!remainder.isEmpty()) {
                    rollbackInputs(inventory);
                    return false;
                }
                inserted = true;
                break;
            }
            if (!inserted) {
                rollbackInputs(inventory);
                return false;
            }
        }
        machine.setChanged();
        markCraftStarted();
        this.player = player;
        return true;
    }

    boolean placeBioLabInputs(IItemHandler inventory, List<IngredientSpec> specs,
                             Ingredient reactant, List<ItemStack> materials) {
        rememberUnplacedInputs(materials);
        List<BiomancyBioLabInputLayout.SlotInput> inputs = BiomancyBioLabInputLayout.plan(
                specs, reactant, materials);
        if (inputs == null || inventory.getSlots() != BiomancyBioLabInputLayout.INPUT_SLOTS) return false;
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            if (!inventory.getStackInSlot(slot).isEmpty()) return false;
        }
        for (BiomancyBioLabInputLayout.SlotInput input : inputs) {
            if (!inventory.isItemValid(input.slot(), input.stack())
                    || !inventory.insertItem(input.slot(), input.stack().copy(), true).isEmpty()) return false;
        }
        for (BiomancyBioLabInputLayout.SlotInput input : inputs) {
            ItemStack remainder = inventory.insertItem(input.slot(), input.stack().copy(), false);
            int inserted = input.stack().getCount() - remainder.getCount();
            if (inserted > 0) {
                placedInputs.add(new PlacedInput(input.slot(), input.stack().copyWithCount(inserted)));
                removeUnplacedInput(input.stack(), inserted);
            }
            if (!remainder.isEmpty()) {
                rollbackInputs(inventory);
                return false;
            }
        }
        return true;
    }

    private void rememberUnplacedInputs(List<ItemStack> materials) {
        unplacedInputs.clear();
        for (ItemStack material : materials) {
            if (material != null && !material.isEmpty()) unplacedInputs.add(material.copy());
        }
    }

    private void removeUnplacedInput(ItemStack material, int count) {
        for (ItemStack unplaced : unplacedInputs) {
            if (!ItemStack.isSameItemSameTags(unplaced, material)) continue;
            int removed = Math.min(count, unplaced.getCount());
            unplaced.shrink(removed);
            count -= removed;
            if (count == 0) return;
        }
    }

    @Override
    @NotNull
    protected CraftObservation observeMachineCraft(@NotNull ServerLevel level,
                                                    @NotNull BlockEntity machine) {
        if (isBioForge() && bioForgeStarted) return doneObservation();
        if (!isBioForge() && isMachineCraftFinished(level, machine)) {
            return super.observeMachineCraft(level, machine);
        }
        if (!ensureNutrients(player, -1)) {
            return failObservation("Biomancy machine ran out of valid nutrient fuel");
        }
        return super.observeMachineCraft(level, machine);
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity machine) {
        if (isBioForge()) return bioForgeStarted;
        Object input = invoke(machine, "getInputInventory");
        Object output = invoke(machine, "getOutputInventory");
        return allSlotsEmpty(input) && (hasAnyStack(output)
                || ModIds.ID_BIOMANCY_DECOMPOSER.equals(typeForRecipe(recipe)));
    }

    @Override public OperationOutputSource outputSource() {
        return player -> OperationOutputSource.Handoff.physical(takeResults(player), outputContract());
    }




    private List<ItemStack> takeResults(ServerPlayer player) {
        if (isBioForge()) {
            List<ItemStack> output = List.copyOf(results);
            results.clear();
            bioForgeRecoveredInputs = List.of();
            resetInstantBatch();
            return output;
        }
        if (level == null || !level.hasChunkAt(pos)) return List.of();
        BlockEntity machine = level.getBlockEntity(pos);
        Object output = invoke(machine, "getOutputInventory");
        int slots = number(invoke(output, "getSlots"), 0);
        if (output == null || slots == 0) return List.of();
        List<ItemStack> results = new ArrayList<>();
        for (int slot = 0; slot < slots; slot++) {
            ItemStack current = stack(invoke(output, "getStackInSlot", slot));
            if (current.isEmpty()) continue;
            ItemStack extracted = stack(invoke(output, "extractItem", slot,
                    current.getCount(), false));
            if (!extracted.isEmpty()) results.add(extracted);
        }
        if (!results.isEmpty()) machine.setChanged();
        return results;
    }

    @Override
    public BlockPos getMachinePos() {
        return pos;
    }

    @Override
    protected void clearMachineState(BlockEntity machine, ServerPlayer player) {
        if (machine != preparedMachine) {
            clearMissingMachineState(player);
            return;
        }
        if (isBioForge()) {
            recordBiomancyRecovery(bioForgeRecoveredInputs);
            recoverInjectedFuel(machine, player);
            bioForgeStarted = false;
            results.clear();
            resetInstantBatch();
            machine.setChanged();
            resetState();
            return;
        }
        Object inventory = invoke(machine, "getInputInventory");
        List<ItemStack> recovered = new ArrayList<>(unplacedInputs);
        recovered.addAll(removePlacedInputs(inventory));
        recordBiomancyRecovery(recovered);
        if (!sharedMaterials) {
            for (ItemStack input : recovered) insertIntoStorage(player, input, false);
        }
        recoverInjectedFuel(machine, player);
        machine.setChanged();
        placedInputs.clear();
        unplacedInputs.clear();
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        recordBiomancyRecovery(isBioForge() ? bioForgeRecoveredInputs : unplacedInputs);
        bioForgeRecoveredInputs = List.of();
        unplacedInputs.clear();
        placedInputs.clear();
        injectedFuel.clear();
        resetState();
    }

    @Override
    protected boolean isFailureRefundSafe() {
        return false;
    }

    private void recordBiomancyRecovery(List<ItemStack> inputs) {
        var recovered = new ArrayList<>(inputs);
        recovered.addAll(refundablePlannedFuel);
        refundablePlannedFuel.clear();
        recordFailureRecoveredInputs(recovered);
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        placedInputs.clear();
        unplacedInputs.clear();
        injectedFuel.clear();
        results.clear();
        bioForgeRecoveredInputs = List.of();
        bioForgeStarted = false;
        resetInstantBatch();
        resetState();
    }

    private boolean ensureNutrients(@Nullable ServerPlayer player, int preparedCost) {
        if (player == null || !hasPreparedMachine()) {
            return failStart("生物科技机器在补充营养前已卸载或更换");
        }
        BlockEntity machine = preparedMachine;
        int cost = preparedCost >= 0 ? preparedCost : nutrientCost(machine);
        if (cost < 0) {
            return failStart("biomancy: recipe nutrient cost unknown for " + recipe.getId());
        }
        int executions = batchExecutions();
        int required = nutrientDemand(cost, executions);
        Object handler = fuelHandler(machine);
        int capacity = number(invoke(handler, "getMaxFuelAmount"), -1);
        if (capacity < required) {
            return failStart("biomancy: " + executions + " execution(s) need " + required
                    + " nutrients but machine capacity is " + capacity);
        }
        boolean triedAutoCraft = false;
        for (int attempt = 0; attempt < 64 && fuelAmount(machine) < required; attempt++) {
            int previous = fuelAmount(machine);
            ItemStack current = stack(invoke(machine, "getStackInFuelSlot"));
            if (!current.isEmpty()) {
                if (fuelLoad != null) fuelLoad.changingMachine();
                if (!invokeVoid(machine, "refuel") || fuelAmount(machine) <= previous) {
                    return failStart("biomancy: fuel slot item " + current.getItem()
                            + " did not raise machine nutrients (" + previous + " -> "
                            + fuelAmount(machine) + ", required " + required + ")");
                }
                continue;
            }
            injectedFuel.clear();
            int deficit = required - previous;
            if (deficit <= 0) {
                return failStart("biomancy: nutrient check failed at " + previous + "/" + required);
            }
            int room = capacity - previous;
            Ingredient pasteIngredient = nutrientPasteIngredient();
            ItemStack fuel = reserveFuel(player, pasteIngredient, deficit, room);
            ItemStack[] pasteOptions = pasteIngredient.getItems();
            if (fuel.isEmpty() && !triedAutoCraft && pasteOptions.length != 0
                    && BiomancyFuelPolicy.absorbableItems(room, fuelValue(pasteOptions[0])) > 0) {
                triedAutoCraft = true;
                try (ExtractionLedger fuelLedger = materialAccess().newLedger()) {
                    fuelLedger.setStorageEndpoint(storageEndpoint());
                    ItemStack paste = MaterialAccess.ensureMaterialAvailable(player, dimension, pos,
                            nutrientPasteIngredient(), 1, fuelLedger, storageEndpoint());
                    if (!paste.isEmpty() && commitFuel(fuelLedger, player)) {
                        fuel = paste.copy();
                    }
                }
            }
            if (fuel.isEmpty()) fuel = reserveFallbackFuel(player, deficit, room);
            if (fuel.isEmpty()) {
                return failStart("biomancy: machine has " + previous + "/" + required
                        + " nutrients and storage holds no nutrient paste or valid fuel");
            }
            if (fuelLoad != null) fuelLoad.changingMachine();
            if (!invokeVoid(machine, "setStackInFuelSlot", fuel.copy())) {
                if (fuelLoad == null) refundFuel(player, fuel);
                return failStart("biomancy: cannot place reserved fuel into machine fuel slot");
            }
            injectedFuel.add(fuel.copy());
            if (!invokeVoid(machine, "refuel") || fuelAmount(machine) <= previous) {
                return failStart("biomancy: refuel rejected for " + fuel.getItem() + " (" + previous
                        + " -> " + fuelAmount(machine) + ", required " + required + ")");
            }
        }
        if (fuelAmount(machine) >= required) return true;
        return failStart("biomancy: machine nutrients still short after refuel ("
                + fuelAmount(machine) + "/" + required + ")");
    }

    /** 一次启动要跑的执行次数：生物炼金台每次执行都会扣营养，必须按整批备料。 */
    private int batchExecutions() {
        return isBioForge() ? preparedExecutions() : 1;
    }

    /** 整批所需的营养总量。 */
    static int nutrientDemand(int cost, int executions) {
        if (cost <= 0) return cost;
        long demand = (long) cost * Math.max(1, executions);
        return demand > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) demand;
    }

    private void recoverInjectedFuel(BlockEntity machine, @Nullable ServerPlayer player) {
        if (injectedFuel.isEmpty()) return;
        ItemStack current = stack(invoke(machine, "getStackInFuelSlot"));
        if (current.isEmpty()) {
            injectedFuel.clear();
            return;
        }
        int refundable = 0;
        for (ItemStack injected : injectedFuel) {
            if (ItemStack.isSameItemSameTags(injected, current)) refundable += injected.getCount();
        }
        refundable = Math.min(refundable, current.getCount());
        if (refundable > 0) {
            ItemStack returned = current.copyWithCount(refundable);
            ItemStack remaining = current.copy();
            remaining.shrink(refundable);
            if (invokeVoid(machine, "setStackInFuelSlot", remaining)
                    && ItemStack.matches(remaining, stack(invoke(machine, "getStackInFuelSlot")))) {
                refundFuel(player, returned);
            }
        }
        injectedFuel.clear();
    }

    private boolean invokeVoid(Object receiver, String name, Object... args) {
        if (receiver == null) return false;
        for (Method method : receiver.getClass().getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length) continue;
            try {
                method.invoke(receiver, args);
                return true;
            } catch (IllegalAccessException | InvocationTargetException | IllegalArgumentException ignored) {
                return false;
            }
        }
        return false;
    }

    private static Ingredient nutrientPasteIngredient() {
        Item paste = ForgeRegistries.ITEMS.getValue(new ResourceLocation("biomancy", "nutrient_paste"));
        return paste == null ? Ingredient.EMPTY : Ingredient.of(paste);
    }

    private ItemStack reserveFuel(ServerPlayer player, Ingredient ingredient, int deficit, int room) {
        ItemStack[] options = ingredient.getItems();
        if (options.length == 0) return ItemStack.EMPTY;
        ItemStack template = options[0];
        int value = fuelValue(template);
        int limit = Math.min(template.getMaxStackSize(), BiomancyFuelPolicy.absorbableItems(room, value));
        int requested = BiomancyFuelPolicy.requiredItems(deficit, value, limit);
        for (int count = requested; count > 0; count /= 2) {
            try (ExtractionLedger fuelLedger = materialAccess().newLedger()) {
                fuelLedger.setStorageEndpoint(storageEndpoint());
                ItemStack fuel = fuelLedger.reserve(
                        ingredient, count, storageEndpoint(), player, dimension, pos);
                if (!fuel.isEmpty() && commitFuel(fuelLedger, player)) return fuel.copy();
            }
        }
        return ItemStack.EMPTY;
    }

    private boolean commitFuel(ExtractionLedger ledger, ServerPlayer player) {
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        if (fuelLoad != null) fuelLoad.track(ledger);
        return true;
    }

    private ItemStack reserveFallbackFuel(ServerPlayer player, int deficit, int room) {
        Map<StackKey, Long> available = materialAccess().available(player, storageEndpoint());
        List<ItemStack> fuels = new ArrayList<>();
        for (Map.Entry<StackKey, Long> entry : available.entrySet()) {
            ItemStack candidate = entry.getKey().toStack();
            if (entry.getValue() > 0 && isValidFuel(candidate) && fuelValue(candidate) > 0) fuels.add(candidate);
        }
        fuels.sort((first, second) -> BiomancyFuelPolicy.compare(fuelValue(first), fuelId(first),
                fuelValue(second), fuelId(second)));
        for (ItemStack candidate : fuels) {
            ItemStack fuel = reserveFuel(player, StrictNBTIngredient.of(candidate), deficit, room);
            if (!fuel.isEmpty()) return fuel;
        }
        return ItemStack.EMPTY;
    }

    private void refundFuel(@Nullable ServerPlayer player, ItemStack fuel) {
        ItemStack remainder = insertIntoStorage(player, fuel, false);
        if (!remainder.isEmpty()) PlayerUtils.safeGiveToStorage(player != null ? player : this.player, remainder, storageEndpoint());
    }

    private static String fuelId(ItemStack fuel) {
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(fuel.getItem());
        return id == null ? "" : id.toString();
    }

    private static int fuelValue(ItemStack fuel) {
        try {
            Class<?> nutrients = Class.forName("com.github.elenterius.biomancy.api.nutrients.Nutrients");
            return number(nutrients.getMethod("getFuelValue", ItemStack.class).invoke(null, fuel), 0);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return 0;
        }
    }

    private int nutrientCost(BlockEntity machine) {
        return nutrientCost(machine, recipe);
    }

    static int nutrientCost(BlockEntity machine, Recipe<?> recipe) {
        return ModIds.ID_BIOMANCY_BIO_FORGE.equals(typeForRecipe(recipe))
                ? number(invoke(recipe, "getCraftingCostNutrients"), -1)
                : number(invokeCompatible(machine, "getFuelCost", recipe), -1);
    }

    private static int fuelAmount(BlockEntity machine) {
        return number(invoke(fuelHandler(machine), "getFuelAmount"), -1);
    }

    @Nullable
    static Object fuelHandler(BlockEntity machine) {
        for (Class<?> type = machine.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod("getFuelHandler");
                if (!method.trySetAccessible()) return null;
                return method.invoke(machine);
            } catch (NoSuchMethodException ignored) {
                continue;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private static boolean isValidFuel(ItemStack stack) {
        try {
            Class<?> nutrients = Class.forName("com.github.elenterius.biomancy.api.nutrients.Nutrients");
            Method method = nutrients.getMethod("isValidFuel", ItemStack.class);
            return Boolean.TRUE.equals(method.invoke(null, stack));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return false;
        }
    }

    static boolean machineMatchesRecipe(BlockEntity machine, Recipe<?> recipe) {
        String machineName = machine.getClass().getSimpleName();
        return switch (typeForRecipe(recipe)) {
            case ModIds.ID_BIOMANCY_DIGESTER -> machineName.equals("DigesterBlockEntity");
            case ModIds.ID_BIOMANCY_BIO_LAB -> machineName.equals("BioLabBlockEntity");
            case ModIds.ID_BIOMANCY_DECOMPOSER -> machineName.equals("DecomposerBlockEntity");
            case ModIds.ID_BIOMANCY_BIO_FORGE -> machineName.equals("BioForgeBlockEntity");
            default -> false;
        };
    }

    private static boolean matchesBiomancyRecipe(Recipe<?> recipe, String simpleName) {
        try {
            return Class.forName("com.github.elenterius.biomancy.crafting.recipe." + simpleName)
                    .isInstance(recipe);
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    private static String typeForRecipe(Recipe<?> recipe) {
        if (matchesBiomancyRecipe(recipe, "DigestingRecipe")) return ModIds.ID_BIOMANCY_DIGESTER;
        if (matchesBiomancyRecipe(recipe, "BioBrewingRecipe")) return ModIds.ID_BIOMANCY_BIO_LAB;
        if (matchesBiomancyRecipe(recipe, "DecomposingRecipe")) return ModIds.ID_BIOMANCY_DECOMPOSER;
        if (matchesBiomancyRecipe(recipe, "BioForgingRecipe")) return ModIds.ID_BIOMANCY_BIO_FORGE;
        return "";
    }

    private List<ItemStack> removePlacedInputs(Object inventory) {
        List<ItemStack> recovered = new ArrayList<>();
        for (PlacedInput placed : placedInputs) {
            ItemStack current = stack(invoke(inventory, "getStackInSlot", placed.slot()));
            if (current.isEmpty() || !ItemStack.isSameItemSameTags(current, placed.stack())) continue;
            ItemStack extracted = stack(invoke(inventory, "extractItem", placed.slot(),
                    Math.min(current.getCount(), placed.stack().getCount()), false));
            if (!extracted.isEmpty()) recovered.add(extracted);
        }
        return recovered;
    }

    private void rollbackInputs(Object inventory) {
        unplacedInputs.addAll(removePlacedInputs(inventory));
        placedInputs.clear();
    }

    private static boolean allSlotsEmpty(Object inventory) {
        int slots = number(invoke(inventory, "getSlots"), 0);
        if (inventory == null || slots == 0) return false;
        for (int slot = 0; slot < slots; slot++) {
            if (!stack(invoke(inventory, "getStackInSlot", slot)).isEmpty()) return false;
        }
        return true;
    }

    private static boolean hasAnyStack(Object inventory) {
        int slots = number(invoke(inventory, "getSlots"), 0);
        for (int slot = 0; slot < slots; slot++) {
            if (!stack(invoke(inventory, "getStackInSlot", slot)).isEmpty()) return true;
        }
        return false;
    }

    private static ItemStack stack(@Nullable Object value) {
        return value instanceof ItemStack itemStack ? itemStack : ItemStack.EMPTY;
    }

    private static int number(@Nullable Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    @Nullable
    private static Object invoke(@Nullable Object receiver, String name, Object... args) {
        if (receiver == null) return null;
        for (Method method : receiver.getClass().getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length) continue;
            try {
                return method.invoke(receiver, args);
            } catch (IllegalAccessException | InvocationTargetException | IllegalArgumentException ignored) {
                continue;
            }
        }
        return null;
    }

    @Nullable
    private static Object invokeCompatible(@Nullable Object receiver, String name, Object argument) {
        if (receiver == null || argument == null) return null;
        for (Method method : receiver.getClass().getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != 1
                    || !method.getParameterTypes()[0].isInstance(argument)) continue;
            try {
                return method.invoke(receiver, argument);
            } catch (IllegalAccessException | InvocationTargetException ignored) {
                return null;
            }
        }
        return null;
    }

    private record PlacedInput(int slot, ItemStack stack) {}
}
