package com.huanghuang.rsintegration.mods.apprenticecodex;

import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import net.minecraft.world.Container;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.registries.ForgeRegistries;
import java.util.Arrays;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class ApprenticeCodexEssenceSmokerBatchDelegate extends AbstractBatchDelegate {
    private static final String BE_CLASS =
            "jp.aquafactory.apprenticecodex.block.essencesmoker.EssenceSmokerBlockEntity";
    private static final int MAX_MATERIAL_COUNT =
            ApprenticeCodexRecipeHandler.ESSENCE_SMOKER_MATERIAL_SLOTS;
    static final String CATALYST_ENTRY_ID = "slot:0";
    static final String MATERIAL_ENTRY_ID = "slot:1";

    private ServerLevel level;
    private ResourceKey<Level> dimension;
    private BlockPos pos;
    private Recipe<?> recipe;
    private BlockEntity preparedMachine;
    private ItemStack expected = ItemStack.EMPTY;
    private final List<ItemStack> results = new ArrayList<>();
    private boolean started;
    private int activeMaterialCount;
    private boolean rejectedSafely;
    private List<ItemStack> recoveredOnRejection = List.of();

    @Override
    public boolean validateAndInit(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        ServerLevel resolved = ServerLevelLookup.resolveLevel(player.server, dim, player);
        Recipe<?> found = resolved == null ? null : resolved.getRecipeManager().byKey(recipeId).orElse(null);
        if (resolved == null || found == null
                || !found.getClass().getName().equals(ApprenticeCodexRecipeHandler.ESSENCE_RECIPE)
                || !isMachine(resolved, pos) || !isIdle(resolved.getBlockEntity(pos))) return false;
        this.level = resolved;
        this.dimension = resolved.dimension();
        this.pos = pos.immutable();
        this.recipe = found;
        this.preparedMachine = resolved.getBlockEntity(pos);
        this.expected = found.getResultItem(resolved.registryAccess()).copy();
        this.results.clear();
        this.started = false;
        this.rejectedSafely = false;
        this.recoveredOnRejection = List.of();
        this.activeMaterialCount = 0;
        this.machineDim = resolved.dimension().location();
        this.machineServer = player.server;
        markCraftStarted();
        return !expected.isEmpty();
    }

    @Override
    public MaterialPlan materialPlan() {
        var slots = recipeSlots();
        if (slots == null || slots.size() != 2) return MaterialPlan.graphSlots(slots);
        return MaterialPlan.graphSlots(List.of(new IngredientSpec(slots.get(0).ingredient(), 1,
                InputConsumption.catalyst()), slots.get(1)));
    }

    List<IngredientSpec> recipeSlots() {
        if (recipe == null) return null;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler != null ? handler.getIngredients(recipe)
                : RecipeIngredients.extractIngredientSpecs(recipe);
    }
    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.delegateResult();
    }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        return Math.max(0, Math.min(batchCapacity(), remainingOperations));
    }

    @Override public boolean usesAtomicMaterialBatch(List<InputDemand> inputs) {
        // 首槽必须是本炉独立消耗的一枚催化剂；旧计划的可复用槽不采用整炉结算。
        return inputs.size() >= 2 && inputs.stream().allMatch(input -> input.slotBinding() != null)
                && inputs.get(0).quantity() == 1 && !inputs.get(0).consumption().reusableWithinWorkerBatch();
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        return ParallelBatchSizing.boundedEvenShare(totalOperations, workerCount, batchCapacity());
    }

    private static int batchCapacity() {
        return apprenticeInputBufferEnabled() ? apprenticeInputBufferLimit() : MAX_MATERIAL_COUNT;
    }

    @Override
    public boolean supportsInputBuffer() {
        return level != null && pos != null && recipe != null
                && apprenticeInputBufferEnabled();
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.size() != 2 || expected.isEmpty()) {
            return InputBufferContract.none();
        }
        ItemStack catalyst = ingredientPrototype(specs.get(0));
        ItemStack material = ingredientPrototype(specs.get(1));
        if (catalyst.isEmpty() || material.isEmpty()) return InputBufferContract.none();
        int limit = batchCapacity();
        return new InputBufferContract(
                limit,
                List.of(
                        new InputBufferContract.InputSlot(
                                CATALYST_ENTRY_ID, 0, catalyst, 1, 1,
                                InputConsumption.catalyst()),
                        new InputBufferContract.InputSlot(
                                MATERIAL_ENTRY_ID, 1, material, 1,
                                limit, specs.get(1).consumption())),
                List.of(new OutputContract.Port(
                        "apprenticecodex:primary", null, expected, expected.getCount(),
                        OutputContract.Kind.PRIMARY, OutputContract.Source.VIRTUAL)));
    }

    @Override
    public InputBufferPlan inputBufferPlan(int requestedOperations) {
        return inputBufferContract().plan(requestedOperations);
    }

    @Override
    public boolean startBufferedOperation(@Nonnull ServerPlayer player,
                                           @Nonnull InputBufferPlan plan,
                                           @Nonnull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()
                || plan.inputs().size() != 2) return false;
        InputBufferPlan.InputSlot catalyst = plan.inputs().stream()
                .filter(input -> CATALYST_ENTRY_ID.equals(input.entryId())).findFirst().orElse(null);
        InputBufferPlan.InputSlot material = plan.inputs().stream()
                .filter(input -> MATERIAL_ENTRY_ID.equals(input.entryId())).findFirst().orElse(null);
        if (catalyst == null || material == null || catalyst.stack().isEmpty()
                || material.stack().isEmpty() || catalyst.stack().getCount() != 1
                || !catalyst.consumption().reusableWithinWorkerBatch()
                || material.perOperation() != 1
                || material.stack().getCount() != plan.operations()) return false;
        InputBufferPlan expectedPlan = inputBufferPlan(plan.operations());
        if (!expectedPlan.enabled() || expectedPlan.operations() != plan.operations()) return false;

        this.ledger = sharedLedger;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        return start(player, List.of(catalyst.stack(), material.stack()));
    }

    @Override
    public OutputContract outputContract() {
        if (!supportsInputBuffer() || expected.isEmpty()) return OutputContract.none();
        return new OutputContract(List.of(new OutputContract.Port(
                "apprenticecodex:primary", null, expected, expected.getCount(),
                OutputContract.Kind.PRIMARY, OutputContract.Source.VIRTUAL)));
    }

    @Override public OperationOutputSource outputSource() {
        return player -> OperationOutputSource.Handoff.physical(takeResults(player), outputContract());
    }

    @Override public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.size() != 2) return false;
        ExtractionLedger privateLedger = materialAccess().newLedger();
        this.ledger = privateLedger;
        this.usingSharedLedger = false;
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, dimension, pos).orElse(null));
        }
        privateLedger.setStorageEndpoint(storageEndpoint());
        List<ItemStack> materials = new ArrayList<>(2);
        for (IngredientSpec spec : specs) {
            ItemStack stack = MaterialAccess.ensureMaterialAvailable(player, dimension, pos,
                    spec.ingredient(), spec.count(), privateLedger);
            if (stack.isEmpty()) { privateLedger.close(); return false; }
            materials.add(stack.copy());
        }
        if (!privateLedger.commitToEndpoint(storageEndpoint(), player)) return false;
        if (start(player, materials)) return true;
        settleFailureRecoveredInputs(rejectedSafely ? materials : recoveredOnRejection, player);
        return false;
    }

    @Override public boolean startPreparedOperation(@Nonnull ServerPlayer player,
                                                    @Nonnull List<ItemStack> materials,
                                                    @Nonnull ExtractionLedger sharedLedger) {
        this.ledger = sharedLedger;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        return start(player, materials);
    }

    private boolean start(ServerPlayer player, List<ItemStack> materials) {
        rejectedSafely = true;
        recoveredOnRejection = List.of();
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.size() != 2 || materials.size() < 2
                || !level.hasChunkAt(pos) || level.getBlockEntity(pos) != preparedMachine
                || !isIdle(preparedMachine)) return false;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler == null || AltarBindingRegistry.getBoundMachinesForRecipe(
                player, handler.modType(recipe), recipe.getId()).stream()
                .noneMatch(binding -> binding.dim().equals(dimension.location()) && binding.pos().equals(pos))) return false;
        ItemStack catalyst = materials.get(0);
        if (catalyst.isEmpty() || catalyst.getCount() != 1
                || !specs.get(0).ingredient().test(catalyst)) return false;
        var ingredients = new ArrayList<ItemStack>();
        for (ItemStack stack : materials.subList(1, materials.size())) {
            if (stack.isEmpty() || !specs.get(1).ingredient().test(stack)
                    || stack.getCount() > MAX_MATERIAL_COUNT - ingredients.size()) return false;
            for (int i = 0; i < stack.getCount(); i++) ingredients.add(stack.copyWithCount(1));
        }
        if (ingredients.isEmpty() || ingredients.stream().anyMatch(stack -> !matchesMachineRecipe(catalyst, stack))) {
            return false;
        }

        var result = EssenceSmokerLoad.start(catalyst, ingredients,
                () -> invokeBoolean(preparedMachine, "setCatalyst", new Class<?>[]{ItemStack.class}, catalyst.copy()),
                stack -> invokeBoolean(preparedMachine, "addMaterial", new Class<?>[]{ItemStack.class}, stack),
                () -> invokeBoolean(preparedMachine, "ignite", new Class<?>[]{long.class}, level.getGameTime()),
                () -> pop(preparedMachine, "popLastMaterial"), () -> pop(preparedMachine, "popCatalyst"));
        if (!result.started()) {
            rejectedSafely = result.completeRecovery();
            recoveredOnRejection = result.recovered();
            return false;
        }
        rejectedSafely = false;
        activeMaterialCount = ingredients.size();
        started = true;
        return true;
    }

    @Override public boolean rejectedStartLeavesInputsUntouched() { return rejectedSafely; }

    private boolean matchesMachineRecipe(ItemStack catalyst, ItemStack material) {
        try {
            Method lookup = preparedMachine.getClass().getDeclaredMethod(
                    "findMatchingRecipe", ItemStack.class, ItemStack.class);
            if (!lookup.trySetAccessible()) return false;
            return lookup.invoke(preparedMachine, catalyst, material) instanceof Optional<?> match
                    && match.orElse(null) == recipe;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static boolean isIdle(@Nullable BlockEntity be) {
        return be instanceof Container chamber && !be.isRemoved() && be.getClass().getName().equals(BE_CLASS)
                && chamber.isEmpty()
                && Boolean.FALSE.equals(invoke(be, "isProcessing", new Class<?>[0]))
                && Boolean.FALSE.equals(invoke(be, "isCompleted", new Class<?>[0]));
    }

    private static ItemStack ingredientPrototype(IngredientSpec spec) {
        if (spec == null || spec.isEmpty()) return ItemStack.EMPTY;
        return Arrays.stream(spec.ingredient().getItems())
                .filter(stack -> stack != null && !stack.isEmpty())
                .findFirst().map(ItemStack::copy).orElse(ItemStack.EMPTY);
    }

    private static boolean apprenticeInputBufferEnabled() {
        try {
            return RSIntegrationConfig.ENABLE_APPRENTICE_CODEX_INPUT_BUFFER.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return false;
        }
    }

    private static int apprenticeInputBufferLimit() {
        try {
            return Math.min(MAX_MATERIAL_COUNT,
                    RSIntegrationConfig.APPRENTICE_CODEX_INPUT_BUFFER_LIMIT.get());
        } catch (IllegalStateException | NullPointerException ignored) {
            return MAX_MATERIAL_COUNT;
        }
    }

    @Override protected boolean isMachineCraftFinished(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        return started && be == preparedMachine && invokeBoolean(be, "isCompleted", new Class<?>[0]);
    }

    private List<ItemStack> takeResults(@Nonnull ServerPlayer player) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be != preparedMachine || !be.getClass().getName().equals(BE_CLASS)
                || !invokeBoolean(be, "isCompleted", new Class<?>[0])) return List.of();
        Object raw = invoke(be, "collectCompletedItems", new Class<?>[0]);
        if (!(raw instanceof List<?> stacks)) return List.of();
        results.clear();
        for (Object value : stacks) if (value instanceof ItemStack stack && !stack.isEmpty()) results.add(stack.copy());
        started = false;
        if (ledger != null && !usingSharedLedger && ledger.isCommitted()) ledger.settleAllCommitted();
        return results.stream().map(ItemStack::copy).toList();
    }



    @Override public ExpectedProduction getExpectedProduction() {
        if (expected.isEmpty()) return null;
        int count = Math.max(1, activeMaterialCount) * Math.max(1, expected.getCount());
        return new ExpectedProduction(expected, count);
    }
    @Override protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        var recovered = new ArrayList<>(recoveredOnRejection);
        if (started && be == preparedMachine && be instanceof Container chamber
                && Boolean.FALSE.equals(invoke(be, "isCompleted", new Class<?>[0]))
                && Boolean.TRUE.equals(invoke(be, "isProcessing", new Class<?>[0]))) {
            // 完成前槽内仍是原料；产物不能冒充被退还的材料。
            for (int slot = 0; slot < chamber.getContainerSize(); slot++) {
                ItemStack current = chamber.getItem(slot);
                if (!current.isEmpty()) recovered.add(current.copy());
            }
            chamber.clearContent();
        }
        settleFailureRecoveredInputs(recovered, player);
        recoveredOnRejection = List.of();
        results.clear(); started = false; activeMaterialCount = 0; resetState();
    }

    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        settleFailureRecoveredInputs(recoveredOnRejection, player);
        recoveredOnRejection = List.of();
    }
    @Override public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        results.clear(); started = false; activeMaterialCount = 0;
        expected = ItemStack.EMPTY; resetState();
    }
    @Override public BlockPos getMachinePos() { return pos; }

    private static boolean isMachine(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) return false;
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(level.getBlockState(pos).getBlock());
        BlockEntity be = level.getBlockEntity(pos);
        return id != null && "apprenticecodex:essence_smoker".equals(id.toString())
                && be != null && be.getClass().getName().equals(BE_CLASS);
    }

    private static boolean invokeBoolean(Object target, String name, Class<?>[] types, Object... args) {
        Object value = invoke(target, name, types, args);
        return value instanceof Boolean bool && bool;
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... args) {
        try {
            Method method = target.getClass().getMethod(name, types);
            return method.invoke(target, args);
        } catch (ReflectiveOperationException | LinkageError e) {
            RsiCore.LOGGER.warn("[RSI-ApprenticeCodex] Cannot invoke {} on {}",
                    name, target.getClass().getName(), e);
            return null;
        }
    }

    private static ItemStack pop(Object machine, String method) {
        Object value = invoke(machine, method, new Class<?>[0]);
        return value instanceof ItemStack stack ? stack : ItemStack.EMPTY;
    }
}
