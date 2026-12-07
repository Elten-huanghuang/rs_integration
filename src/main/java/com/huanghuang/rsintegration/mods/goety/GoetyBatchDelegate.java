package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.crafting.MaterialAccess;
import com.huanghuang.rsintegration.crafting.endpoint.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OperationInputRecovery;
import com.huanghuang.rsintegration.crafting.batch.OperationInputRecovery.Input;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.PreparationMessageScope;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.magic.MagicResourceKind;
import com.huanghuang.rsintegration.mods.goety.magic.GoetySoulCraftingTask;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.goety.GoetyRecipeHandler;
import com.huanghuang.rsintegration.reflection.probes.GoetyReflection;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.Level;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.biome.Biome;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;
import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.Optional;
import java.util.Set;

/** Batch delegate for Goety Dark Altar and Necro Brazier rituals. */
public final class GoetyBatchDelegate extends AbstractBatchDelegate {

    // ── Instance state ───────────────────────────────────────────
    private ServerPlayer player;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Object altar;                 // DarkAltarBlockEntity
    private Object ritualRecipe;          // RitualRecipe
    private List<PlacedPedestal> filledPedestals;
    private final List<ItemStack> unplacedRitualInputs = new ArrayList<>();
    private ItemStack ritualActivationTemplate = ItemStack.EMPTY;
    private boolean altarStartAttempted;
    private boolean activationPlacedInAltar;
    private int soulCost;
    @Nullable
    private GoetySoulCraftingTask soulTask;
    private boolean ritualEverSeenActive;
    /** True after startRitual accepted the operation; the ritual may still fail before becoming active. */
    private boolean ritualStartRequested;
    private boolean prerequisiteBlocked;
    private boolean prerequisiteFailurePermanent;
    private PreparationResult soulPreparationFailure;
    private long ritualIdleSinceGameTime = -1L;
    /** Tracks a ritual that stopped before yielding an output. */
    private long ritualStoppedSinceGameTime = -1L;
    private static final int RITUAL_IDLE_STABILITY_TICKS = 20;
    private ItemStack activationExtractedFromPlayer;
    /** Activation item held until the manual ritual handoff is observed. */
    private ItemStack pendingManualActivation = ItemStack.EMPTY;
    /** Result claimed atomically when completion is first observed. */
    private ItemStack pendingRitualResult = ItemStack.EMPTY;
    /** Activation stack whose item type becomes the GoeticLegacy substitute result. */
    private ItemStack substituteActivationTemplate = ItemStack.EMPTY;
    private boolean ritualPreparedForManualStart;

    record PlacedPedestal(Object pedestal, ItemStack template) {}

    // Brazier-mode state
    private boolean isBrazier;
    private OperationInputRecovery brazierInputRecovery = new OperationInputRecovery();
    private Object brazier;               // NecroBrazierBlockEntity
    private Object brazierRecipeObj;      // BrazierRecipe
    private int brazierSoulCost;
    private boolean brazierCraftStarted;

    // ── IBatchDelegate impl ───────────────────────────────────────

    @Override
    public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, BlockPos pos) {
        if (validateAndInit(player, recipeId, dim, pos)) {
            return PreparationResult.ready();
        }
        if (soulPreparationFailure != null) {
            return soulPreparationFailure;
        }
        if (prerequisiteBlocked) {
            String detail = "Goety ritual prerequisites not met for " + recipeId;
            return prerequisiteFailureState(prerequisiteFailurePermanent)
                    == PreparationState.FATAL
                    ? PreparationResult.fatal(detail)
                    : PreparationResult.retry(detail);
        }
        if (altar != null && Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) {
            return PreparationResult.retry("Goety altar is still processing");
        }
        if (altar != null && ritualRecipe != null) {
            return PreparationResult.retry("Goety altar is not ready for another ritual");
        }
        return PreparationResult.fatal("Goety machine validation failed for " + recipeId);
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {

        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [1/9] entry: recipe={} dim={} pos={}",
                recipeId, dim, pos);

        ServerLevel level = resolveAltarLevel(player, dim);
        if (level == null) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] validateAndInit [FAIL-1] dim resolution failed for dim={}", dim);
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.myDim = level.dimension();
        this.myPos = pos;
        this.player = player;
        this.prerequisiteBlocked = false;
        this.prerequisiteFailurePermanent = false;
        this.soulPreparationFailure = null;
        closeSoulTask();
        // Set machineDim NOW so resolveMachineLevel() resolves the machine's own
        // dimension during validation (e.g. checkStructureRequirements). The chain
        // otherwise calls setMachineDim only AFTER validateAndInit returns true, so
        // cross-dimension crafts would read the structure in the player's dimension
        // and spuriously fail with "ritual structure mismatch".
        this.machineDim = level.dimension().location();

        if (!level.isLoaded(pos)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.error.chunk_unloaded"));
            return false;
        }
        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [2/9] chunk ready, getting BE at {} dim={}", pos, myDim);

        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] validateAndInit [FAIL-3] no BE at pos={} dim={}", pos, myDim);
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.altar_not_found"));
            return false;
        }
        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [3/9] BE found: class={} at {}",
                be.getClass().getSimpleName(), pos);

        // ── Brazier path ───────────────────────────────────
        if (GoetyReflection.necroBrazierBEClass != null && GoetyReflection.necroBrazierBEClass.isInstance(be)) {
            RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [BRANCH] Brazier path: recipe={}", recipeId);
            boolean ok = validateAndInitBrazier(be, recipeId, level);
            if (!ok) {
                isBrazier = false;
                brazier = null;
                brazierRecipeObj = null;
            }
            return ok;
        }

        // ── Dark Altar path (original) ─────────────────────
        if (GoetyReflection.darkAltarBEClass == null || !GoetyReflection.darkAltarBEClass.isInstance(be)) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] validateAndInit [FAIL-4] BE is not DarkAltar (got {} class={}) at {}",
                    be.getClass().getSimpleName(), be.getClass().getName(), pos);
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.altar_not_found"));
            return false;
        }
        this.altar = be;
        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [4/9] Dark Altar confirmed");

        Recipe<?> foundRecipe = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (GoetyReflection.ritualRecipeClass == null || !GoetyReflection.ritualRecipeClass.isInstance(foundRecipe)) {
            if (foundRecipe == null) {
                RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] validateAndInit [FAIL-5] recipe not found: {}", recipeId);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            } else {
                RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [FAIL-5] Dark Altar: recipe {} is not a RitualRecipe (got {}) — trying next machine",
                        recipeId, foundRecipe.getClass().getSimpleName());
            }
            return false;
        }
        this.ritualRecipe = foundRecipe;
        this.ritualEverSeenActive = false;
        this.ritualStartRequested = false;
        this.ritualStoppedSinceGameTime = -1L;
        this.ritualIdleSinceGameTime = -1L;
        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [5/9] recipe verified as RitualRecipe");

        this.soulCost = GoetySoulTotemCrafting.ritualSoulCost(ritualRecipe);
        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [6/9] totalSoulCost={}", soulCost);
        // Machine selection probes every bound altar before reserving materials.
        // Reject an altar whose own cage cannot fund the ritual here, otherwise
        // the graph can choose it and discover the shortage only after commit.
        if (!validateSoulsAvailable(soulCost, false)) return false;

        Object ritualObj = Reflect.invoke(ritualRecipe, GoetyReflection.M_GET_RITUAL).orElse(null);
        if (ritualObj == null) {
            RSIntegrationMod.LOGGER.error(
                    "[RSI-Batch-Goety] validateAndInit [FAIL-6] ritual is null for recipe {}", recipeId);
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.goety.error.prerequisite_check_failed"));
            prerequisiteBlocked = true;
            prerequisiteFailurePermanent = true;
            return false;
        } else {
            if (GoetyReflection.teleportRitualClass != null && GoetyReflection.teleportRitualClass.isInstance(ritualObj)) {
                RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [FAIL-7] teleport ritual blocked: recipe={}", recipeId);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.unsupported_ritual_type", "teleport"));
                return false;
            }
            RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [7/9] ritual type OK: {}", ritualObj.getClass().getSimpleName());
        }

        Object currentRitual = Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null);
        if (currentRitual != null) {
            RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [FAIL-8] altar busy: currentRitualRecipe={}",
                    currentRitual.getClass().getSimpleName());
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
            return false;
        }
        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [8/9] altar idle confirmed");

        // Verify all pedestals are empty.
        if (ritualObj != null) {
            try {
                @SuppressWarnings("unchecked")
                List<Object> allPedestals = (List<Object>)
                        ritualObj.getClass().getMethod(GoetyReflection.M_GET_PEDESTALS, Level.class, BlockPos.class)
                                .invoke(ritualObj, level, myPos);
                RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [9/9] pedestal scan: {} pedestals found",
                        allPedestals != null ? allPedestals.size() : 0);
                if (allPedestals != null) {
                    for (Object ped : allPedestals) {
                        ItemStack pedItem = readPedestalItem(ped);
                        if (!pedItem.isEmpty()) {
                            RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [FAIL-9] pedestal occupied with {} x{}",
                                    pedItem.getDisplayName().getString(), pedItem.getCount());
                            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
                            return false;
                        }
                    }
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn(
                        "[RSI-Batch-Goety] validateAndInit [FAIL-9] pedestal scan failed; blocking before extraction",
                        e);
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.goety.error.prerequisite_check_failed"));
                prerequisiteBlocked = true;
                return false;
            }
        } else {
            RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [9/9] pedestal scan skipped (ritual is null)");
        }

        // Full preflight runs while the chain is only probing machines, before its
        // shared material ledger reserves or commits anything. It is repeated at
        // start time to catch research/structure/player-state changes after preview.
        if (!checkRitualPrerequisites(ritualRecipe, ritualObj)) {
            prerequisiteBlocked = true;
            return false;
        }

        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit [OK] all checks passed: recipe={} altar at {}", recipeId, pos);
        return true;
    }

    static PreparationState prerequisiteFailureState(boolean permanentContractFailure) {
        return permanentContractFailure ? PreparationState.FATAL : PreparationState.RETRY;
    }

    private boolean validateAndInitBrazier(Object be, ResourceLocation recipeId, ServerLevel level) {
        this.isBrazier = true;
        this.brazier = be;
        this.altar = null;
        this.ritualRecipe = null;

        Recipe<?> foundRecipe = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (GoetyReflection.brazierRecipeClass == null || !GoetyReflection.brazierRecipeClass.isInstance(foundRecipe)) {
            if (foundRecipe == null)
                CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            else {
                RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Brazier: recipe {} is not a BrazierRecipe (got {}) — trying next machine",
                        recipeId, foundRecipe.getClass().getSimpleName());
            }
            return false;
        }
        this.brazierRecipeObj = foundRecipe;
        this.brazierSoulCost = Reflect.<Integer>invoke(brazierRecipeObj, GoetyReflection.M_GET_SOUL_COST).orElse(0);

        // Idle check: currentTime must be 0 and no active recipe
        int ct = Reflect.getIntField(brazier, GoetyReflection.F_CURRENT_TIME).orElse(1);
        Object recipe = Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null);
        if (ct > 0 || recipe != null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
            return false;
        }

        // Inventory must be empty
        if (!Reflect.<Boolean>invoke(brazier, GoetyReflection.M_IS_EMPTY, "m_7962_").orElse(true)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
            return false;
        }

        // Deep Dark biome check
        ResourceKey<Biome> deepDark = ResourceKey.create(Registries.BIOME,
                new ResourceLocation("minecraft", "deep_dark"));
        if (!level.getBiome(myPos).is(deepDark)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.brazier_wrong_biome"));
            return false;
        }

        // Soul candlestick check
        List<Object> candlesticks = findNearbyCandlesticks(level, myPos);
        if (candlesticks.isEmpty()) {
            // RSI 递归合成会注入仅任务期间存在的内存烛台；手动合成仍由原版逻辑拦截。
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-Batch-Goety] Brazier has no physical candlestick; recursive craft will use a virtual source at {}",
                    myPos);
        }
        int totalSouls = GoetySoulCraftingTask.nativeAvailableBrazier(
                player, (BlockEntity) be);
        long diskSouls = GoetySoulCraftingTask.availableInStorage(
                player, null, storageEndpoint());
        long taskSouls = taskReservedSouls();
        int combinedSouls = combinedSoulAvailability(
                totalSouls, diskSouls, taskSouls);
        PreparationResult soulResult = soulPreparationResult(brazierSoulCost, combinedSouls);
        if (soulResult.state() != PreparationState.READY) {
            soulPreparationFailure = soulResult;
            CraftChatNotifier.sendError(player, soulResult.userMessage());
            return false;
        }

        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] validateAndInit brazier OK: recipe={} soulCost={} candlesticks={} nativeSouls={} diskSouls={} taskSouls={}",
                recipeId, brazierSoulCost, candlesticks.size(), totalSouls, diskSouls, taskSouls);
        return true;
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        if (!initCraftState(player)) return false;
        if (isBrazier) return tryStartBrazierCraft();
        return tryStartDarkAltarCraft();
    }

    private boolean initCraftState(ServerPlayer player) {
        this.player = player;
        this.ledger = materialAccess().newLedger();
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        this.ledger.setStorageEndpoint(storageEndpoint());
        this.activationExtractedFromPlayer = null;
        this.pendingManualActivation = ItemStack.EMPTY;
        this.pendingRitualResult = ItemStack.EMPTY;
        this.substituteActivationTemplate = ItemStack.EMPTY;
        this.ritualPreparedForManualStart = false;
        this.unplacedRitualInputs.clear();
        this.brazierInputRecovery = new OperationInputRecovery();
        this.ritualActivationTemplate = ItemStack.EMPTY;
        this.altarStartAttempted = false;
        this.activationPlacedInAltar = false;

        ServerLevel machineLevel = resolveMachineLevel(player);
        if (myPos != null && machineLevel != null && machineLevel.isLoaded(myPos)) {
            BlockEntity current = machineLevel.getBlockEntity(myPos);
            if (current == null || current.isRemoved()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.error.machine_missing"));
                if (ledger != null && ledger.isCommitted()) {
                    ledger.refundCommittedToEndpoint(storageEndpoint(), player);
                }
                return false;
            }
        }
        return true;
    }

    private boolean tryStartDarkAltarCraft() {
        if (Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) return false;

        this.filledPedestals = new ArrayList<>();

        if (!validateSoulsAvailable(soulCost, true)) return false;

        Object ritual = Reflect.invoke(ritualRecipe, GoetyReflection.M_GET_RITUAL).orElse(null);
        if (ritual == null) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Ritual is null for recipe {}",
                    ((Recipe<?>) ritualRecipe).getId());
            return false;
        }

        boolean requiresManualStart = requiresManualStart(ritualRecipe, ritual);

        if (!checkRitualPrerequisites(ritualRecipe, ritual)) return false;

        boolean dynamicEnchant = ritualRecipe instanceof Recipe<?> recipe
                && GoetyDynamicRitualRecipe.isSupported(recipe);
        List<IngredientSpec> specList = dynamicEnchant
                ? rawRitualIngredients((Recipe<?>) ritualRecipe)
                : collectIngredients(ritualRecipe);
        Ingredient activationIng = effectiveActivationIngredient();
        if (!dynamicEnchant && activationIng != null && !activationIng.isEmpty()) {
            ItemStack[] actItems = activationIng.getItems();
            if (actItems.length > 0) {
                Item actBase = actItems[0].getItem();
                for (int i = 0; i < specList.size(); i++) {
                    IngredientSpec spec = specList.get(i);
                    ItemStack[] specItems = spec.ingredient().getItems();
                    if (specItems.length > 0 && specItems[0].getItem() == actBase) {
                        if (spec.count() > 1) {
                            specList.set(i, new IngredientSpec(
                                    spec.ingredient(), spec.count() - 1, spec.consumption()));
                        } else {
                            specList.remove(i);
                        }
                        break;
                    }
                }
            }
        }

        if (requiresManualStart) {
            return prepareManualRitual(activationIng, specList);
        }

        ItemStack activationItemStack = extractActivation(activationIng);
        if (activationItemStack == null) return false;

        if (specList.isEmpty()) {
            return startRitualDirectly(ritual, activationItemStack);
        }
        return startRitualWithPedestals(ritual, activationItemStack, specList);
    }

    /** Fill pedestals and hand the activation item to the player without starting the ritual. */
    private boolean prepareManualRitual(Ingredient activationIng, List<IngredientSpec> specList) {
        // 1. Reserve activation item in ledger (template — not yet extracted from RS)
        ItemStack activationItem = extractActivation(activationIng);
        if (activationItem == null) {
            ledger.rollback(player);
            return false;
        }

        // 2. Reserve pedestal items in ledger (templates — no physical placement yet).
        //    Commit BEFORE placing so a commit failure leaves the machine untouched.
        List<Object> availablePedestals = null;
        List<ItemStack> reservedStacks = new ArrayList<>();
        if (!specList.isEmpty()) {
            Object ritual = Reflect.invoke(ritualRecipe, GoetyReflection.M_GET_RITUAL).orElse(null);
            availablePedestals = findAvailablePedestals(resolveMachineLevel(player), ritual);
            if (availablePedestals.size() < specList.size()) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.wr.error.pedestals_insufficient", specList.size(), availablePedestals.size()));
                ledger.rollback(player);
                return false;
            }
            for (int i = 0; i < specList.size(); i++) {
                IngredientSpec spec = specList.get(i);
                if (spec.isEmpty()) continue;
                ItemStack stack = MaterialAccess.ensureMaterialAvailable(
                        player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
                if (stack.isEmpty()) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
                    ledger.rollback(player);
                    return false;
                }
                reservedStacks.add(stack);
            }
        }

        // 3. Commit all extractions together — items are now physically extracted
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Ledger commit failed for manual ritual prep");
            refundActivationToPlayer();
            return false;
        }
        rememberCommittedRitualInputs(activationItem, reservedStacks);

        // 4. Place REAL items (post-commit) on pedestals
        if (availablePedestals != null) {
            for (int i = 0; i < reservedStacks.size(); i++) {
                Object ped = availablePedestals.get(i);
                if (!writePedestalItem(ped, reservedStacks.get(i))) {
                    RSIntegrationMod.LOGGER.error(
                            "[RSI-Batch-Goety] Failed to verify material placement on pedestal {}", ped);
                    refundActivationToPlayer();
                    refundRitualInputs((BlockEntity) altar, player);
                    return false;
                }
                rememberPlacedPedestal(ped, reservedStacks.get(i));
            }
        }

        // 5. Defer the handoff until the delegate is observed by the chain.
        // This keeps a committed ledger authoritative if the player disconnects
        // between preparation and the next server tick.
        this.pendingManualActivation = activationItem.copy();
        this.ritualPreparedForManualStart = true;
        return true;
    }

    /** Extract the activation item, trying RS first then player inventory. Returns null on failure. */
    private ItemStack extractActivation(Ingredient activationIng) {
        if (activationIng == null || activationIng.isEmpty()) return ItemStack.EMPTY;
        ItemStack stack = MaterialAccess.ensureMaterialAvailable(
                player, myDim, myPos, activationIng, 1, ledger);
        if (stack.isEmpty()) {
            RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Activation item not in RS, extracting from player");
            stack = extractActivationFromPlayer(activationIng);
            if (stack.isEmpty()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.missing_activation",
                        CraftingText.describeIngredient(activationIng)));
                return null;
            }
            this.activationExtractedFromPlayer = stack.copy();
            unplacedRitualInputs.add(stack.copy());
        }
        rememberActivation(stack);
        return stack;
    }

    private void rememberCommittedRitualInputs(ItemStack activation, List<ItemStack> materials) {
        // RS 预留模板只有提交后才成为实物；玩家背包取出的激活物已单独登记。
        if (activationExtractedFromPlayer == null && !activation.isEmpty()) {
            unplacedRitualInputs.add(activation.copy());
        }
        for (ItemStack stack : materials) {
            if (!stack.isEmpty()) unplacedRitualInputs.add(stack.copy());
        }
    }

    private boolean startRitualDirectly(Object ritual, ItemStack activationItemStack) {
        try {
            if (!beginSoulTask()) return false;
            if (!ledger.commitToEndpoint(storageEndpoint(), player)) {
                RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Ledger commit failed (no ingredients)");
                refundActivationToPlayer();
                closeSoulTask();
                return false;
            }
            rememberCommittedRitualInputs(activationItemStack, List.of());
            if (!checkRitualIsValid(ritual, activationItemStack)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.ritual_invalid"));
                refundActivationToPlayer();
                refundRitualInputs((BlockEntity) altar, player);
                closeSoulTask();
                return false;
            }
            if (!startAltarRitual(altar, player, activationItemStack, ritualRecipe)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.ritual_start_failed"));
                refundActivationToPlayer();
                refundRitualInputs((BlockEntity) altar, player);
                closeSoulTask();
                return false;
            }
            ritualStartRequested = true;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Failed to start ritual", e);
            refundActivationToPlayer();
            refundRitualInputs((BlockEntity) altar, player);
            closeSoulTask();
            return false;
        }
        return true;
    }

    private boolean startRitualWithPedestals(Object ritual, ItemStack activationItemStack,
                                             List<IngredientSpec> specList) {
        List<Object> availablePedestals = findAvailablePedestals(resolveMachineLevel(player), ritual);
        if (availablePedestals.size() < specList.size()) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] Insufficient pedestals: need {}, found {}",
                    specList.size(), availablePedestals.size());
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.wr.error.pedestals_insufficient", specList.size(), availablePedestals.size()));
            refundActivationToPlayer();
            ledger.rollback(player);
            return false;
        }

        List<ItemStack> templates = new ArrayList<>();
        for (int i = 0; i < specList.size(); i++) {
            IngredientSpec spec = specList.get(i);
            if (spec.isEmpty()) {
                templates.add(ItemStack.EMPTY);
                continue;
            }
            ItemStack stack = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
            if (stack.isEmpty()) {
                refundActivationToPlayer();
                ledger.rollback(player);
                return false;
            }
            templates.add(stack);
        }

        if (!beginSoulTask()) {
            refundActivationToPlayer();
            ledger.rollback(player);
            return false;
        }

        if (!ledger.commitToEndpoint(storageEndpoint(), player)) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Ledger commit failed before ritual start");
            refundActivationToPlayer();
            closeSoulTask();
            return false;
        }
        rememberCommittedRitualInputs(activationItemStack, templates);

        try {
            for (int i = 0; i < templates.size(); i++) {
                ItemStack stack = templates.get(i);
                if (stack.isEmpty()) continue;
                Object ped = availablePedestals.get(i);
                if (!writePedestalItem(ped, stack)) {
                    throw new IllegalStateException("Goety pedestal rejected ritual material");
                }
                rememberPlacedPedestal(ped, stack);
            }

            if (!checkRitualIsValid(ritual, activationItemStack)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.ritual_invalid"));
                refundActivationToPlayer();
                refundRitualInputs((BlockEntity) altar, player);
                closeSoulTask();
                return false;
            }
            if (!startAltarRitual(altar, player, activationItemStack, ritualRecipe)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.ritual_start_failed"));
                refundActivationToPlayer();
                refundRitualInputs((BlockEntity) altar, player);
                closeSoulTask();
                return false;
            }
            ritualStartRequested = true;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Placement/start failed:", e);
            refundActivationToPlayer();
            refundRitualInputs((BlockEntity) altar, player);
            closeSoulTask();
            return false;
        }

        return true;
    }

    private boolean tryStartBrazierCraft() {
        ServerLevel level = resolveMachineLevel(player);
        if (!level.isLoaded(myPos)) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] Chunk unloaded at {} — aborting brazier craft", myPos);
            return false;
        }

        // Re-verify idle
        int ct = Reflect.getIntField(brazier, GoetyReflection.F_CURRENT_TIME).orElse(1);
        Object recipe = Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null);
        boolean empty = Reflect.<Boolean>invoke(brazier, GoetyReflection.M_IS_EMPTY, "m_7962_").orElse(false);
        if (ct > 0 || recipe != null || !empty) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
            return false;
        }

        List<Ingredient> ingredients = ((Recipe<?>) brazierRecipeObj).getIngredients();
        Object container = Reflect.invoke(brazier, GoetyReflection.M_GET_CONTAINER).orElse(null);
        int containerSize = container != null
                ? Reflect.<Integer>invoke(container, GoetyReflection.M_GET_CONTAINER_SIZE, "m_6643_").orElse(3)
                : 3;
        NonNullList<ItemStack> toPlace = NonNullList.withSize(containerSize, ItemStack.EMPTY);

        int slot = 0;
        for (Ingredient ing : ingredients) {
            if (ing.isEmpty()) continue;
            ItemStack taken = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, ing, 1, ledger);
            if (taken.isEmpty()) {
                ledger.rollback(player);
                return false;
            }
            toPlace.set(slot++, taken.copy());
        }

        if (!ledger.commitToEndpoint(storageEndpoint(), player)) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Ledger commit failed for brazier craft");
            return false;
        }

        // Physical placement AFTER commit — refund if setup fails
        rememberBrazierPlacement(toPlace);
        Reflect.invoke(brazier, GoetyReflection.M_SET_ITEMS, toPlace);
        // Set recipe directly (bypass updateRecipe) — yzzzfix overrides
        // updateRecipe to call stopBrazier(false) when recipe is null,
        // which ejects items prematurely.
        Reflect.setField(brazier, GoetyReflection.F_RECIPE_ID, ((Recipe<?>) brazierRecipeObj).getId());
        Reflect.setField(brazier, GoetyReflection.F_RECIPE, brazierRecipeObj);
        if (brazier instanceof BlockEntity be) {
            be.setChanged();
            Level lvl = be.getLevel();
            if (lvl != null && !lvl.isClientSide()) {
                lvl.sendBlockUpdated(myPos, be.getBlockState(), be.getBlockState(), 3);
            }
        }

        Object bzrRecipe = Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null);
        if (bzrRecipe == null) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Brazier recipe not set: {}",
                    ((Recipe<?>) brazierRecipeObj).getId());
            refundBrazierInputs((BlockEntity) brazier, player);
            return false;
        }

        // Start the brazier — activate() validates soul energy and begins processing
        if (!beginBrazierSoulTask()) {
            refundBrazierInputs((BlockEntity) brazier, player);
            return false;
        }
        boolean activated = Reflect.<Boolean>invoke(brazier, GoetyReflection.M_ACTIVATE, level).orElse(false);
        if (!activated) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Brazier activate returned false for recipe: {}",
                    ((Recipe<?>) brazierRecipeObj).getId());
            refundBrazierInputs((BlockEntity) brazier, player);
            closeSoulTask();
            return false;
        }

        this.brazierCraftStarted = true;
        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Brazier craft started: recipe={} soulCost={}",
                ((Recipe<?>) brazierRecipeObj).getId(), brazierSoulCost);
        return true;
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipeSlots());
    }

    List<IngredientSpec> recipeSlots() {
        if (isBrazier) {
            if (brazierRecipeObj == null) return null;
            List<IngredientSpec> specs = new ArrayList<>();
            for (Ingredient ing : ((Recipe<?>) brazierRecipeObj).getIngredients()) {
                if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
            }
            return specs.isEmpty() ? null : specs;
        }
        if (ritualRecipe == null) return null;
        // Build the ritual's material list self-contained: raw ingredients plus
        // the activation item. startPreparedOperation() consumes the activation
        // (getActivationItem), so recipeSlots() MUST reserve it too.
        //
        // We deliberately do NOT route through collectIngredients()/the recipe
        // handler here: ModRecipeHandlers caches its dispatch decision per
        // recipe *class*, but GoetyRecipeHandler.canHandle() filters per
        // *instance* (Convert/Teleport/sacrifice rituals share RitualRecipe.class
        // yet return false). A filtered ritual queried first poisons the cache to
        // NO_HANDLER for the whole class, so the handler-appended activation would
        // silently vanish here — leaving execution to fail with "missing
        // activation" because the activation was never reserved. Reconstructing
        // the list from the recipe directly makes this deterministic.
        Recipe<?> r = (Recipe<?>) ritualRecipe;
        if (GoetyDynamicRitualRecipe.isSupported(r)) {
            List<IngredientSpec> dynamic = GoetyDynamicRitualRecipe.buildMaterials(r, targetOutput);
            return dynamic.isEmpty() ? null : dynamic;
        }
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ing : r.getIngredients()) {
            if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        }
        Ingredient activationIng = Reflect.<Ingredient>invoke(ritualRecipe, GoetyReflection.M_GET_ACTIVATION_ITEM)
                .orElse(Ingredient.EMPTY);
        if (activationIng != null && !activationIng.isEmpty()) {
            specs.add(new IngredientSpec(activationIng, 1));
        }
        return specs.isEmpty() ? null : specs;
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         ExtractionLedger sharedLedger) {
        this.player = player;
        useSharedLedger(sharedLedger);
        // Keep the chain-selected endpoint.  Re-resolving here would make a
        // BD graph node fail simply because no RS INetwork exists at the altar.
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        this.activationExtractedFromPlayer = null;
        this.pendingManualActivation = ItemStack.EMPTY;
        this.pendingRitualResult = ItemStack.EMPTY;
        this.substituteActivationTemplate = ItemStack.EMPTY;
        this.ritualPreparedForManualStart = false;
        this.unplacedRitualInputs.clear();
        this.brazierInputRecovery = new OperationInputRecovery();
        for (ItemStack material : materials) {
            if (!material.isEmpty()) this.unplacedRitualInputs.add(material.copy());
        }
        this.ritualActivationTemplate = ItemStack.EMPTY;
        this.altarStartAttempted = false;
        this.activationPlacedInAltar = false;

        // Verify the cached BlockEntity is still valid
        ServerLevel machineLevel = resolveMachineLevel(player);
        if (myPos != null && machineLevel != null && machineLevel.isLoaded(myPos)) {
            BlockEntity current = machineLevel.getBlockEntity(myPos);
            if (current == null || current.isRemoved()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.error.machine_missing"));
                // abort() in the chain framework refunds the shared ledger
                return false;
            }
        }

        if (isBrazier) return tryStartBrazierWithMaterials(materials);

        // ── Dark Altar path ────────────────────────────────
        if (Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
            return false;
        }

        this.filledPedestals = new ArrayList<>();

        if (!validateSoulsAvailable(soulCost, true)) return false;

        Object ritual = Reflect.invoke(ritualRecipe, GoetyReflection.M_GET_RITUAL).orElse(null);
        if (ritual == null) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] startPreparedOperation: Ritual is null for recipe {}",
                    ((Recipe<?>) ritualRecipe).getId());
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
            return false;
        }

        if (!checkRitualPrerequisites(ritualRecipe, ritual)) return false;

        List<ItemStack> remainingMaterials = new ArrayList<>(materials);
        ItemStack activationItem = ItemStack.EMPTY;
        Ingredient activationIng = effectiveActivationIngredient();
        if (activationIng != null && !activationIng.isEmpty()) {
            activationItem = removeActivationFromMaterials(remainingMaterials, activationIng);
            if (activationItem.isEmpty()) {
                RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Activation item not in materials, extracting from player");
                activationItem = extractActivationFromPlayer(activationIng);
                if (activationItem.isEmpty()) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.missing_activation",
                            CraftingText.describeIngredient(activationIng)));
                    return false;
                }
                this.activationExtractedFromPlayer = activationItem.copy();
                unplacedRitualInputs.add(activationItem.copy());
            }
        }
        rememberActivation(activationItem);

        if (remainingMaterials.isEmpty()) {
            try {
                if (requiresManualStart(ritualRecipe, ritual)) {
                    this.pendingManualActivation = activationItem.copy();
                    this.ritualPreparedForManualStart = true;
                    return true;
                }
                if (!checkRitualIsValid(ritual, activationItem)) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.ritual_invalid"));
                    refundActivationToPlayer();
                    return false;
                }
                if (!beginSoulTask()) return false;
                if (startAltarRitual(altar, player, activationItem, ritualRecipe)) {
                    ritualStartRequested = true;
                    return true;
                }
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
                refundActivationToPlayer();
                closeSoulTask();
                return false;
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] startPreparedOperation: Failed to start ritual (no materials)", e);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
                refundActivationToPlayer();
                closeSoulTask();
                return false;
            }
        }

        List<Object> availablePedestals = findAvailablePedestals(resolveMachineLevel(player), ritual);
        if (availablePedestals.size() < remainingMaterials.size()) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] startPreparedOperation: insufficient pedestals (need {}, found {})",
                    remainingMaterials.size(), availablePedestals.size());
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
            refundActivationToPlayer();
            return false;
        }

        try {
            for (int i = 0; i < remainingMaterials.size(); i++) {
                ItemStack stack = remainingMaterials.get(i);
                if (stack.isEmpty()) continue;
                Object ped = availablePedestals.get(i);
                if (!writePedestalItem(ped, stack)) {
                    throw new IllegalStateException("Goety pedestal rejected ritual material");
                }
                rememberPlacedPedestal(ped, stack);
            }

            if (requiresManualStart(ritualRecipe, ritual)) {
                this.pendingManualActivation = activationItem.copy();
                this.ritualPreparedForManualStart = true;
                return true;
            }
            if (!checkRitualIsValid(ritual, activationItem)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.ritual_invalid"));
                refundActivationToPlayer();
                recoverFromPedestals();
                return false;
            }
            if (!beginSoulTask()) return false;
            if (!startAltarRitual(altar, player, activationItem, ritualRecipe)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
                refundActivationToPlayer();
                recoverFromPedestals();
                closeSoulTask();
                return false;
            }
            ritualStartRequested = true;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Material placement/start failed:", e);
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
            refundActivationToPlayer();
            recoverFromPedestals();
            closeSoulTask();
            return false;
        }

        return true;
    }

    private boolean tryStartBrazierWithMaterials(List<ItemStack> materials) {
        ServerLevel level = resolveMachineLevel(player);
        if (!level.isLoaded(myPos)) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] Chunk unloaded at {} — aborting brazier materials", myPos);
            return false;
        }

        int ct = Reflect.getIntField(brazier, GoetyReflection.F_CURRENT_TIME).orElse(1);
        Object recipe = Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null);
        boolean empty = Reflect.<Boolean>invoke(brazier, GoetyReflection.M_IS_EMPTY, "m_7962_").orElse(false);
        if (ct > 0 || recipe != null || !empty) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.warn.altar_busy"));
            return false;
        }

        Object container = Reflect.invoke(brazier, GoetyReflection.M_GET_CONTAINER).orElse(null);
        int containerSize = container != null
                ? Reflect.<Integer>invoke(container, GoetyReflection.M_GET_CONTAINER_SIZE, "m_6643_").orElse(3)
                : 3;
        NonNullList<ItemStack> toPlace = NonNullList.withSize(containerSize, ItemStack.EMPTY);
        int slot = 0;
        for (ItemStack mat : materials) {
            if (mat.isEmpty()) continue;
            toPlace.set(slot++, mat.copy());
        }

        rememberBrazierPlacement(toPlace);
        Reflect.invoke(brazier, GoetyReflection.M_SET_ITEMS, toPlace);
        // Set recipe directly (bypass updateRecipe) — yzzzfix overrides
        // updateRecipe to call stopBrazier(false) when recipe is null,
        // which ejects items prematurely.
        Reflect.setField(brazier, GoetyReflection.F_RECIPE_ID, ((Recipe<?>) brazierRecipeObj).getId());
        Reflect.setField(brazier, GoetyReflection.F_RECIPE, brazierRecipeObj);
        if (brazier instanceof BlockEntity be) {
            be.setChanged();
            Level lvl = be.getLevel();
            if (lvl != null && !lvl.isClientSide()) {
                lvl.sendBlockUpdated(myPos, be.getBlockState(), be.getBlockState(), 3);
            }
        }

        Object bzrRecipe = Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null);
        if (bzrRecipe == null) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Brazier recipe not set in startPreparedOperation: {}",
                    ((Recipe<?>) brazierRecipeObj).getId());
            refundBrazierInputs((BlockEntity) brazier, player);
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
            return false;
        }

        // Start the brazier — activate() validates soul energy and begins processing
        if (!beginBrazierSoulTask()) {
            refundBrazierInputs((BlockEntity) brazier, player);
            return false;
        }
        boolean activated = Reflect.<Boolean>invoke(brazier, GoetyReflection.M_ACTIVATE, level).orElse(false);
        if (!activated) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] Brazier activate returned false in startPreparedOperation: {}",
                    ((Recipe<?>) brazierRecipeObj).getId());
            refundBrazierInputs((BlockEntity) brazier, player);
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.one_click_failed"));
            closeSoulTask();
            return false;
        }

        this.brazierCraftStarted = true;
        return true;
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (isBrazier) return isBrazierCraftComplete(level);

        if (ritualPreparedForManualStart && pendingManualActivation.isEmpty()) return true;

        // Use the public field directly — getCurrentRitualRecipe() has a side
        // effect: it re-populates currentRitualRecipe from currentRitualRecipeId
        // via recipe-manager lookup, which defeats null-after-completion detection.
        if (Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) {
            ritualEverSeenActive = true;
            ritualStartRequested = true;
            ritualIdleSinceGameTime = -1L;
            ritualStoppedSinceGameTime = -1L;
            return false;
        }
        if ((ritualEverSeenActive || ritualStartRequested) && ritualStoppedSinceGameTime < 0L) {
            ritualStoppedSinceGameTime = level.getGameTime();
        }
        if (!hasExpectedRitualOutput(level, be)) {
            ritualIdleSinceGameTime = -1L;
            return false;
        }
        if (!ritualEverSeenActive) {
            return true;
        }
        long now = level.getGameTime();
        if (ritualIdleSinceGameTime < 0L) {
            ritualIdleSinceGameTime = now;
            return false;
        }
        return now - ritualIdleSinceGameTime >= RITUAL_IDLE_STABILITY_TICKS;
    }

    @Override
    public void advance(ServerLevel current) {
        ServerLevel level = resolveMachineLevel(current);
        BlockPos pos = getMachinePos();
        if (level == null || pos == null || !level.hasChunkAt(pos)) return;
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) return;
        if (ritualPreparedForManualStart) {
            if (!pendingManualActivation.isEmpty()) {
                ItemStack activation = pendingManualActivation.copy();
                pendingManualActivation = ItemStack.EMPTY;
                forgetUnplacedInput(activation);
                activationExtractedFromPlayer = null;
                ItemHandlerHelper.giveItemToPlayer(player, activation);
                Ingredient activationIng = effectiveActivationIngredient();
                Component itemName = CraftingText.describeIngredient(activationIng);
                CraftChatNotifier.sendSuccess(player, Component.translatable("rsi.goety.manual_ritual_prepared", itemName));
            }
            return;
        }
        if (soulTask != null) soulTask.tick(level, be);
    }

    @Override
    protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        if (ritualPreparedForManualStart) return doneObservation();
        if (isMachineCraftFinished(level, be)) return doneObservation();
        // Give event-driven substitute result handlers a wider completion
        // window after Goety clears its current-ritual field.
        long stabilityTicks = isDeferredSubstituteRitual()
                ? Math.max(RITUAL_IDLE_STABILITY_TICKS, 100L)
                : RITUAL_IDLE_STABILITY_TICKS;
        if (ritualStartRequested && ritualStoppedSinceGameTime >= 0L
                && level.getGameTime() - ritualStoppedSinceGameTime >= stabilityTicks) {
            return failObservation("Goety ritual stopped without producing its expected output; "
                    + "ritual prerequisites may have changed");
        }
        return workingObservation();
    }

    private boolean isDeferredSubstituteRitual() {
        return ritualRecipe instanceof Recipe<?> recipe
                && GoetyRecipeHandler.isRuntimeTransformedSubstituteRecipe(recipe);
    }

    private boolean hasExpectedRitualOutput(ServerLevel level, BlockEntity be) {
        ItemStack expected = expectedRitualOutput(level);
        if (expected.isEmpty()) return false;

        if (!pendingRitualResult.isEmpty()) return true;
        return hasExternalRitualOutput(level, be, expected);
    }

    private void transferRitualSlot(ServerLevel current) {
        if (isBrazier || altar == null || ritualPreparedForManualStart || !pendingRitualResult.isEmpty()) return;
        ServerLevel level = resolveMachineLevel(current);
        BlockPos pos = getMachinePos();
        if (level == null || pos == null || !level.hasChunkAt(pos) || level.getBlockEntity(pos) != altar
                || Reflect.getField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null) return;
        ItemStack expected = expectedRitualOutput(level);
        if (expected.isEmpty()) return;
        var handlerOpt = Reflect.<Object>getField(altar, "itemStackHandler");
        if (handlerOpt.isPresent() && handlerOpt.get() instanceof LazyOptional<?> lazy) {
            var resolved = lazy.resolve();
            if (resolved.isPresent() && resolved.get() instanceof IItemHandler handler) {
                ItemStack claimed = isDeferredSubstituteRitual()
                        ? claimGoeticLegacySubstituteOutput(handler, 0, substituteActivationTemplate)
                        : claimMatchingOutput(handler, 0, expected, this::matchesExpectedRitualResult);
                if (!claimed.isEmpty()) {
                    pendingRitualResult = claimed;
                    RSIntegrationMod.LOGGER.debug(
                            "[RSI-Batch-Goety] Claimed altar result for settlement: {} x{}",
                            claimed.getItem(), claimed.getCount());
                }
            }
        }

    }

    private boolean hasExternalRitualOutput(ServerLevel level, BlockEntity be, ItemStack expected) {
        BlockPos pos = be.getBlockPos();
        if (pos != null && level.isLoaded(pos)) {
            var entities = level.getEntitiesOfClass(
                    ItemEntity.class,
                    new AABB(pos).inflate(3),
                    e -> matchesExpectedRitualResult(e.getItem(), expected));
            if (!entities.isEmpty()) return true;
        }
        return false;
    }

    static ItemStack claimMatchingOutput(IItemHandler handler, int slot, ItemStack expected) {
        return claimMatchingOutput(handler, slot, expected, IBatchDelegate::matchesProducedItem);
    }

    static ItemStack claimMatchingOutput(IItemHandler handler, int slot, ItemStack expected,
                                         BiPredicate<ItemStack, ItemStack> matches) {
        if (handler == null || expected.isEmpty() || expected.getCount() <= 0
                || slot < 0 || slot >= handler.getSlots()) {
            return ItemStack.EMPTY;
        }
        ItemStack available = handler.getStackInSlot(slot);
        if (!matches.test(available, expected)
                || available.getCount() < expected.getCount()) {
            return ItemStack.EMPTY;
        }
        ItemStack simulated = handler.extractItem(slot, expected.getCount(), true);
        if (!matches.test(simulated, expected)
                || simulated.getCount() < expected.getCount()) {
            return ItemStack.EMPTY;
        }
        ItemStack claimed = handler.extractItem(slot, expected.getCount(), false);
        if (!matches.test(claimed, expected)
                || claimed.getCount() != expected.getCount()) {
            return ItemStack.EMPTY;
        }
        return claimed;
    }

    static ItemStack claimGoeticLegacySubstituteOutput(
            IItemHandler handler, int slot, ItemStack activationTemplate) {
        if (handler == null || activationTemplate.isEmpty()
                || slot < 0 || slot >= handler.getSlots()) {
            return ItemStack.EMPTY;
        }
        ItemStack available = handler.getStackInSlot(slot);
        if (!matchesGoeticLegacySubstituteResult(available, activationTemplate)) {
            return ItemStack.EMPTY;
        }
        ItemStack simulated = handler.extractItem(slot, 1, true);
        if (!matchesGoeticLegacySubstituteResult(simulated, activationTemplate)) {
            return ItemStack.EMPTY;
        }
        ItemStack claimed = handler.extractItem(slot, 1, false);
        return matchesGoeticLegacySubstituteResult(claimed, activationTemplate)
                ? claimed : ItemStack.EMPTY;
    }

    static boolean matchesGoeticLegacySubstituteResult(
            ItemStack actual, ItemStack activationTemplate) {
        return actual != null && activationTemplate != null
                && !actual.isEmpty() && !activationTemplate.isEmpty()
                && ItemStack.isSameItem(actual, activationTemplate)
                && actual.getTag() != null
                && !actual.getTag().getString("GoeticLegacySub").isEmpty();
    }

    private boolean matchesExpectedRitualResult(ItemStack actual, ItemStack expected) {
        if (isDeferredSubstituteRitual()) {
            return matchesGoeticLegacySubstituteResult(actual, substituteActivationTemplate);
        }
        if (targetOutput != null && ritualRecipe instanceof Recipe<?> recipe
                && GoetyDynamicRitualRecipe.isSupported(recipe)) {
            return ItemStack.isSameItemSameTags(actual, expected);
        }
        return IBatchDelegate.matchesProducedItem(actual, expected);
    }

    private boolean isBrazierCraftComplete(ServerLevel level) {
        if (!brazierCraftStarted) return false;
        // Recipe was non-null (processing), now null (finished — success or failure)
        Object recipe = Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null);
        int ct = Reflect.getIntField(brazier, GoetyReflection.F_CURRENT_TIME).orElse(1);
        boolean empty = Reflect.<Boolean>invoke(brazier, GoetyReflection.M_IS_EMPTY, "m_7962_").orElse(true);
        if (recipe == null && ct == 0 && empty) {
            return true;
        }
        return false;
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.incremental(this::transferRitualSlot,
                OperationOutputSource.single(this::takeResult, outputContract()));
    }

    private ItemStack takeResult(ServerPlayer player) {
        if (isBrazier) return collectBrazierResult(player);
        if (isCurrentManualRecipe()) return ItemStack.EMPTY;

        if (!pendingRitualResult.isEmpty()) {
            ItemStack collected = pendingRitualResult;
            pendingRitualResult = ItemStack.EMPTY;
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-Batch-Goety] Published claimed altar result: {} x{}",
                    collected.getItem(), collected.getCount());
            return collected;
        }

        ItemStack expected = expectedRitualOutput(player.serverLevel());
        if (expected.isEmpty()) return ItemStack.EMPTY;

        // 1. Check altar's own inventory (slot 0 is where Ritual.finish() places the result)
        try {
            var handlerOpt = Reflect.<Object>getField(altar, "itemStackHandler");
            if (handlerOpt.isPresent()) {
                Object lazyObj = handlerOpt.get();
                LazyOptional<?> lazy = (LazyOptional<?>) lazyObj;
                var resolved = lazy.resolve();
                if (resolved.isPresent()) {
                    var handler = (IItemHandler) resolved.get();
                    ItemStack inAltar = handler.getStackInSlot(0);
                    if (!inAltar.isEmpty()) {
                        if (matchesExpectedRitualResult(inAltar, expected)) {
                            ItemStack collected = inAltar.copy();
                            if (collected.getCount() > expected.getCount()) {
                                collected.setCount(expected.getCount());
                            }
                            handler.extractItem(0, collected.getCount(), false);
                            return collected;
                        }
                    }
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Altar inventory read failed", e);
        }

        // 2. Scan for ItemEntity near the altar
        ServerLevel machineLevel = resolveMachineLevel(player);
        if (myPos != null && machineLevel != null && machineLevel.isLoaded(myPos)) {
            var entities = machineLevel.getEntitiesOfClass(
                    ItemEntity.class,
                    new AABB(myPos).inflate(3),
                    e -> matchesExpectedRitualResult(e.getItem(), expected));
            for (var entity : entities) {
                ItemStack collected = entity.getItem().copy();
                if (collected.getCount() > expected.getCount()) {
                    collected.setCount(expected.getCount());
                }
                entity.getItem().shrink(collected.getCount());
                entity.setItem(entity.getItem().copy());
                if (entity.getItem().isEmpty()) entity.discard();
                return collected;
            }
        }

        return ItemStack.EMPTY;
    }

    @SuppressWarnings("unchecked")
    private ItemStack collectBrazierResult(ServerPlayer player) {
        // 使用支持运行时重映射的产物入口，避免祭坛消耗材料后因方法名不匹配而漏收成品。
        ItemStack expected = ModRecipeHandlers.tryGetUncachedResultItem(
                (Recipe<?>) brazierRecipeObj, player.serverLevel().registryAccess());
        if (expected.isEmpty()) return ItemStack.EMPTY;

        // stopBrazier(true) drops the result at (x, y+1, z)
        // including an offset for the random scatter in dropItemStack
        ServerLevel brazierLevel = resolveMachineLevel(player);
        if (myPos != null && brazierLevel != null && brazierLevel.isLoaded(myPos)) {
            var entities = brazierLevel.getEntitiesOfClass(
                    ItemEntity.class,
                    new AABB(myPos).inflate(3),
                    e -> IBatchDelegate.matchesProducedItem(e.getItem(), expected));
            for (var entity : entities) {
                ItemStack collected = entity.getItem().copy();
                if (collected.getCount() > expected.getCount()) {
                    collected.setCount(expected.getCount());
                }
                entity.getItem().shrink(collected.getCount());
                entity.setItem(entity.getItem().copy());
                if (entity.getItem().isEmpty()) entity.discard();
                RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Collected brazier result: {} x{}",
                        collected.getDisplayName().getString(), collected.getCount());
                return collected;
            }
        }

        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Brazier result not found: {}", expected.getDisplayName().getString());
        return ItemStack.EMPTY;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        if (isBrazier) {
            refundBrazierInputs(be, player);
        } else {
            refundRitualInputs(be, player);
            ritualEverSeenActive = false;
            ritualStartRequested = false;
            ritualStoppedSinceGameTime = -1L;
            ritualIdleSinceGameTime = -1L;
            recoverPendingRitualResult(player);
        }
        pendingManualActivation = ItemStack.EMPTY;
        pendingRitualResult = ItemStack.EMPTY;
        substituteActivationTemplate = ItemStack.EMPTY;
        ritualPreparedForManualStart = false;
        closeSoulTask();
        clearRitualInputTracking();
        resetState();
        activationExtractedFromPlayer = null;
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        if (isBrazier) refundBrazierInputs(null, player);
        else refundRitualInputs(null, player);
        recoverPendingRitualResult(player);
        pendingManualActivation = ItemStack.EMPTY;
        pendingRitualResult = ItemStack.EMPTY;
        substituteActivationTemplate = ItemStack.EMPTY;
        ritualPreparedForManualStart = false;
        closeSoulTask();
        clearRitualInputTracking();
        resetState();
        activationExtractedFromPlayer = null;
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        clearMissingMachineState(player);
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        if (isBrazier) {
            brazierCraftStarted = false;
        } else {
            ritualEverSeenActive = false;
            ritualStartRequested = false;
            ritualStoppedSinceGameTime = -1L;
            ritualIdleSinceGameTime = -1L;
            if (ritualPreparedForManualStart) {
                // Ownership has deliberately been handed to the player/altar.
                // Do not clear the pedestals that the player must activate.
                filledPedestals = null;
            } else {
                clearFilledPedestals();
            }
        }
        pendingManualActivation = ItemStack.EMPTY;
        pendingRitualResult = ItemStack.EMPTY;
        substituteActivationTemplate = ItemStack.EMPTY;
        ritualPreparedForManualStart = false;
        closeSoulTask();
        clearRitualInputTracking();
        resetState();
        activationExtractedFromPlayer = null;
    }

    void rememberBrazierPlacement(List<ItemStack> inputs) {
        for (int slot = 0; slot < inputs.size(); slot++) {
            ItemStack stack = inputs.get(slot);
            if (stack.isEmpty()) continue;
            Input input = brazierInputRecovery.hold(stack);
            int index = slot;
            input.place((BlockEntity) brazier,
                    () -> invokeBrazierItem(brazier, "getItem", "m_8020_", index)
                            .orElse(ItemStack.EMPTY),
                    amount -> invokeBrazierRemoveItem(brazier, index, amount)
                            .orElse(ItemStack.EMPTY));
            forgetUnplacedInput(stack);
        }
    }

    private void refundBrazierInputs(@Nullable BlockEntity current,
                                    @Nullable ServerPlayer owner) {
        List<ItemStack> recovered = new ArrayList<>();
        for (ItemStack pending : unplacedRitualInputs) {
            if (!pending.isEmpty()) recovered.add(pending.copy());
        }
        unplacedRitualInputs.clear();
        recovered.addAll(brazierInputRecovery.recover(resolveMachineLevel(owner)));
        if (current == brazier) {
            Object recipe = Reflect.getField(brazier, GoetyReflection.F_RECIPE).orElse(null);
            if (recipe == brazierRecipeObj) {
                // 先提取已审计的剩余物，再清除订单状态，避免原生停止再次掉落。
                Reflect.setField(brazier, GoetyReflection.F_RECIPE, null);
                Reflect.setField(brazier, GoetyReflection.F_RECIPE_ID, null);
                Reflect.setField(brazier, GoetyReflection.F_CURRENT_TIME, 0);
                Reflect.invoke(brazier, "markUpdated");
            }
            current.setChanged();
        }
        settleFailureRecoveredInputs(recovered, owner);
        brazierCraftStarted = false;
    }

    private static Optional<ItemStack> invokeBrazierItem(
            Object brazier, String mcpName, String srgName, int slot) {
        Optional<ItemStack> result = Reflect.invokeExact(
                brazier, mcpName, new Class<?>[]{int.class}, slot);
        if (result.isPresent()) return result;
        return Reflect.invokeExact(
                brazier, srgName, new Class<?>[]{int.class}, slot);
    }

    private static Optional<ItemStack> invokeBrazierRemoveItem(
            Object brazier, int slot, int amount) {
        Optional<ItemStack> result = Reflect.invokeExact(
                brazier, "removeItem", new Class<?>[]{int.class, int.class}, slot, amount);
        if (result.isPresent()) return result;
        return Reflect.invokeExact(
                brazier, "m_7407_", new Class<?>[]{int.class, int.class}, slot, amount);
    }

    @Override
    public BlockPos getMachinePos() {
        return myPos;
    }

    @Override
    public ItemStack getExpectedOutput() {
        if (!isBrazier && isCurrentManualRecipe()) return null;
        Recipe<?> outputRecipe = isBrazier
                ? (brazierRecipeObj instanceof Recipe<?> recipe ? recipe : null)
                : (ritualRecipe instanceof Recipe<?> recipe ? recipe : null);
        if (outputRecipe == null || player == null) return null;
        ServerLevel level = resolveMachineLevel(player);
        if (level == null) return null;
        ItemStack expected = !isBrazier
                ? expectedRitualOutput(level)
                : ModRecipeHandlers.tryGetUncachedResultItem(outputRecipe, level.registryAccess());
        return expected.isEmpty() ? null : expected;
    }

    private Ingredient effectiveActivationIngredient() {
        if (ritualRecipe instanceof Recipe<?> recipe
                && GoetyDynamicRitualRecipe.isSupported(recipe)) {
            Ingredient dynamic = GoetyDynamicRitualRecipe.activationIngredient(recipe, targetOutput);
            return dynamic;
        }
        return Reflect.<Ingredient>invoke(ritualRecipe, GoetyReflection.M_GET_ACTIVATION_ITEM)
                .orElse(Ingredient.EMPTY);
    }

    private ItemStack expectedRitualOutput(ServerLevel level) {
        if (!(ritualRecipe instanceof Recipe<?> recipe)) return ItemStack.EMPTY;
        if (GoetyRecipeHandler.isRuntimeTransformedSubstituteRecipe(recipe)) {
            return substituteActivationTemplate.isEmpty()
                    ? ItemStack.EMPTY : substituteActivationTemplate.copyWithCount(1);
        }
        if (GoetyDynamicRitualRecipe.isSupported(recipe)) {
            ItemStack dynamic = GoetyDynamicRitualRecipe.validatedOutput(recipe, targetOutput);
            return dynamic;
        }
        return ModRecipeHandlers.tryGetUncachedResultItem(recipe, level.registryAccess());
    }

    private void rememberActivation(ItemStack activation) {
        ritualActivationTemplate = activation == null || activation.isEmpty()
                ? ItemStack.EMPTY : activation.copyWithCount(1);
        if (ritualRecipe instanceof Recipe<?> recipe
                && GoetyRecipeHandler.isRuntimeTransformedSubstituteRecipe(recipe)
                && activation != null && !activation.isEmpty()) {
            substituteActivationTemplate = activation.copyWithCount(1);
        }
    }

    private static boolean requiresManualStart(Object recipe, Object ritual) {
        return GoetyRitualPolicy.classify(recipe, ritual)
                != GoetyRitualPolicy.Execution.AUTOMATIC;
    }

    private boolean isCurrentManualRecipe() {
        if (ritualRecipe == null) return false;
        Object ritual = Reflect.invoke(ritualRecipe, GoetyReflection.M_GET_RITUAL).orElse(null);
        return requiresManualStart(ritualRecipe, ritual);
    }

    @Override
    public AABB getOutputCaptureRegion() {
        return myPos == null ? null : new AABB(myPos).inflate(3);
    }

    @Override
    public boolean canCollectResultWithoutWorldCapture() {
        // Dark Altar craft results are normally written to its item handler and
        // takeResult() extracts that slot. The brazier only ejects an entity.
        return !isBrazier;
    }

    // ── Brazier helpers ─────────────────────────────────────────

    private static final int CANDLESTICK_SEARCH_RANGE = 8;

    private static List<Object> findNearbyCandlesticks(ServerLevel level, BlockPos pos) {
        List<Object> result = new ArrayList<>();

        if (GoetyReflection.soulCandlestickBEClass == null) return result;
        int r = CANDLESTICK_SEARCH_RANGE;
        for (BlockPos cp : BlockPos.betweenClosed(
                pos.offset(-r, -r, -r), pos.offset(r, r, r))) {
            if (!level.isLoaded(cp)) continue;
            BlockEntity be = level.getBlockEntity(cp);
            if (GoetyReflection.soulCandlestickBEClass.isInstance(be)) {
                result.add(be);
            }
        }
        return result;
    }

    // ── Soul energy ──────────────────────────────────────────────

    private boolean validateSoulsAvailable(int cost, boolean notifyPlayer) {
        if (cost <= 0) return true;
        int nativeAvailable = GoetySoulCraftingTask.nativeAvailableDarkAltar(player, altar);
        long diskAvailable = GoetySoulCraftingTask.availableInStorage(
                player, null, storageEndpoint());
        long taskReserved = taskReservedSouls();
        int combined = combinedSoulAvailability(
                nativeAvailable, diskAvailable, taskReserved);
        RSIntegrationMod.LOGGER.debug(
                "[RSI-Batch-Goety] Soul probe: altar={} required={} nativeSouls={} diskSouls={} taskSouls={} available={}",
                myPos, cost, nativeAvailable, diskAvailable, taskReserved, combined);
        PreparationResult soulResult = soulPreparationResult(cost, combined);
        if (soulResult.state() != PreparationState.READY) {
            soulPreparationFailure = soulResult;
            if (notifyPlayer) {
                CraftChatNotifier.sendError(player, soulResult.userMessage());
            }
            return false;
        }
        return true;
    }

    /**
     * 执行链会先为本任务预留网络灵魂，因此预检读取到的未预留库存不再包含
     * 这部分。将本任务自己的预留计入后，才能正确与祭坛原生灵魂合并。
     */
    private long taskReservedSouls() {
        if (magicResourceTaskReservation() == null) return 0L;
        return magicResourceTaskReservation().pool(MagicResourceKind.SOUL).remaining();
    }

    static int combinedSoulAvailability(
            int nativeAvailable, long unreservedStorage, long taskReserved) {
        return saturatingAdd(nativeAvailable, unreservedStorage, taskReserved);
    }

    private static int saturatingAdd(int first, long second, long third) {
        long total = SaturatingLongMath.add(Math.max(0, first),
                SaturatingLongMath.add(Math.max(0, second), Math.max(0, third)));
        return SaturatingLongMath.clampToInt(total);
    }

    private boolean beginSoulTask() {
        closeSoulTask();
        if (isBrazier || soulCost <= 0 || ritualRecipe == null) return true;
        soulTask = GoetySoulCraftingTask.reserveDarkAltar(
                player, null, storageEndpoint(), ritualRecipe,
                magicResourceTaskReservation());
        if (soulTask == null) return true;
        if (!soulTask.prepareBeforeStart(altar)) {
            if (soulTask.startupAvailable() < soulTask.total()) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.goety.error.soul_reservation_incomplete",
                        soulTask.total(), soulTask.startupAvailable()));
            } else {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.goety.error.soul_source_rejected"));
            }
            closeSoulTask();
            return false;
        }
        return true;
    }

    private boolean beginBrazierSoulTask() {
        closeSoulTask();
        if (!isBrazier || brazierSoulCost <= 0 || brazierRecipeObj == null) return true;
        soulTask = GoetySoulCraftingTask.reserveBrazier(
                player, null, storageEndpoint(), brazierRecipeObj,
                magicResourceTaskReservation());
        if (soulTask == null) return true;
        if (!soulTask.prepareBeforeStart(brazier)) {
            if (soulTask.startupAvailable() < brazierSoulCost) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.goety.error.insufficient_souls",
                        brazierSoulCost, soulTask.startupAvailable()));
            } else {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.goety.error.soul_source_rejected"));
            }
            closeSoulTask();
            return false;
        }
        return true;
    }

    private void closeSoulTask() {
        if (soulTask == null) return;
        soulTask.close();
        soulTask = null;
    }

    static PreparationResult soulPreparationResult(int required, int available) {
        int safeRequired = Math.max(0, required);
        int safeAvailable = Math.max(0, available);
        if (safeRequired == 0 || safeAvailable >= safeRequired) {
            return PreparationResult.ready();
        }
        return PreparationResult.retry(
                "Goety altar has insufficient souls (required=" + safeRequired
                        + ", available=" + safeAvailable + ")",
                Component.translatable(
                        "rsi.goety.error.insufficient_souls", safeRequired, safeAvailable));
    }

    // ── Recipe ingredient collection ─────────────────────────────

    @SuppressWarnings("unchecked")
    private static List<IngredientSpec> collectIngredients(Object recipe) {
        Recipe<?> r = (Recipe<?>) recipe;
        List<IngredientSpec> specs = RecipeIngredients.extractIngredientSpecs(r);
        if (specs != null) return specs;

        var ingredients = r.getIngredients();
        if (!ingredients.isEmpty()) {
            List<IngredientSpec> result = new ArrayList<>();
            for (Ingredient ing : ingredients) {
                if (!ing.isEmpty()) {
                    result.add(new IngredientSpec(ing, 1));
                }
            }
            if (!result.isEmpty()) return result;
        }
        return new ArrayList<>();
    }

    private static List<IngredientSpec> rawRitualIngredients(Recipe<?> recipe) {
        List<IngredientSpec> result = new ArrayList<>();
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (!ingredient.isEmpty()) result.add(new IngredientSpec(ingredient, 1));
        }
        return result;
    }

    // ── Pedestal helpers ─────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private static ItemStack readPedestalItem(Object pedestal) {
        try {
            var opt = Reflect.<Object>getField(pedestal, "itemStackHandler");
            if (opt.isEmpty()) return ItemStack.EMPTY;
            return ((LazyOptional<IItemHandler>) opt.get())
                    .map(h -> h.getStackInSlot(0)).orElse(ItemStack.EMPTY);
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.error("[RSI-Goety] Failed to read pedestal stack", e);
            return ItemStack.EMPTY;
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean writePedestalItem(Object pedestal, ItemStack stack) {
        try {
            var opt = Reflect.<Object>getField(pedestal, "itemStackHandler");
            if (opt.isEmpty()) return false;
            var lazy = (LazyOptional<IItemHandler>) opt.get();
            var resolved = lazy.resolve();
            if (resolved.isEmpty()) return false;
            boolean written = insertPedestalStack(resolved.get(), stack);
            BlockEntity be = (BlockEntity) pedestal;
            be.setChanged();
            Level lvl = be.getLevel();
            if (lvl != null && !lvl.isClientSide()) {
                BlockPos pos = be.getBlockPos();
                BlockState state = be.getBlockState();
                lvl.sendBlockUpdated(pos, state, state, 3);
            }
            return written;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] writePedestalItem failed", e);
            return false;
        }
    }

    static boolean insertPedestalStack(IItemHandler handler, ItemStack stack) {
        if (handler == null || handler.getSlots() <= 0) return false;
        if (stack == null || stack.isEmpty()) {
            handler.extractItem(0, Integer.MAX_VALUE, false);
            return handler.getStackInSlot(0).isEmpty();
        }
        if (!handler.getStackInSlot(0).isEmpty()) return false;

        ItemStack remainder = handler.insertItem(0, stack.copy(), false);
        ItemStack placed = handler.getStackInSlot(0);
        boolean complete = remainder.isEmpty()
                && ItemStack.isSameItemSameTags(placed, stack)
                && placed.getCount() == stack.getCount();
        if (!complete && !placed.isEmpty()) {
            handler.extractItem(0, placed.getCount(), false);
        }
        return complete;
    }

    @SuppressWarnings("unchecked")
    private List<Object> findAvailablePedestals(ServerLevel level, Object ritual) {
        List<Object> result = new ArrayList<>();
        try {
            List<Object> raw = (List<Object>)
                    ritual.getClass().getMethod(GoetyReflection.M_GET_PEDESTALS, Level.class, BlockPos.class)
                            .invoke(ritual, level, myPos);
            RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] getPedestals returned {} entries", raw.size());
            for (Object ped : raw) {
                ItemStack stack = readPedestalItem(ped);
                if (stack.isEmpty()) result.add(ped);
            }
            RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Pedestals: {} total, {} available",
                    raw.size(), result.size());
            if (!result.isEmpty()) return result;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] ritual.getPedestals failed, using fallback scan", e);
        }
        int range = 16;
        for (BlockPos cp : BlockPos.betweenClosed(
                myPos.offset(-range, -range, -range),
                myPos.offset(range, range, range))) {
            if (!level.isLoaded(cp)) continue;
            BlockEntity be = level.getBlockEntity(cp);
            if (GoetyReflection.pedestalBEClass != null && GoetyReflection.pedestalBEClass.isInstance(be)) {
                ItemStack stack = readPedestalItem(be);
                if (stack.isEmpty()) result.add(be);
            }
        }
        RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Fallback: {} available pedestals", result.size());
        return result;
    }

    private void clearFilledPedestals() {
        if (filledPedestals == null) return;
        for (PlacedPedestal placed : filledPedestals) {
            Object ped = placed.pedestal();
            if (!isCurrentRitualHolder(ped)) continue;
            ItemStack stack = extractOwnedRitualInput(ped, placed.template());
            if (stack != null && !stack.isEmpty()) {
                if (storageEndpoint() != null) {
                    ItemStack leftover = insertIntoStorage(player, stack, false);
                    if (!leftover.isEmpty()) {
                        ItemHandlerHelper.giveItemToPlayer(player, leftover);
                    }
                } else if (player != null) {
                    ItemHandlerHelper.giveItemToPlayer(player, stack);
                }
            }
        }
    }

    private void recoverFromPedestals() {
        if (filledPedestals == null) return;
        for (PlacedPedestal placed : filledPedestals) {
            if (!isCurrentRitualHolder(placed.pedestal())) continue;
            ItemStack removed = extractOwnedRitualInput(placed.pedestal(), placed.template());
            if (!removed.isEmpty()) unplacedRitualInputs.add(removed);
        }
        filledPedestals = null;
    }

    private void rememberPlacedPedestal(Object pedestal, ItemStack stack) {
        filledPedestals.add(new PlacedPedestal(pedestal, stack.copy()));
        forgetUnplacedInput(stack);
    }

    private void forgetUnplacedInput(ItemStack placed) {
        int remaining = placed.getCount();
        for (ItemStack pending : unplacedRitualInputs) {
            if (remaining <= 0) break;
            if (!ItemStack.isSameItemSameTags(pending, placed)) continue;
            int moved = Math.min(remaining, pending.getCount());
            pending.shrink(moved);
            remaining -= moved;
        }
        unplacedRitualInputs.removeIf(ItemStack::isEmpty);
    }

    private void refundRitualInputs(@Nullable BlockEntity currentAltar,
                                   @Nullable ServerPlayer owner) {
        List<ItemStack> recovered = recoverRitualInputs(currentAltar, owner);
        settleFailureRecoveredInputs(recovered, owner);
    }

    private List<ItemStack> recoverRitualInputs(@Nullable BlockEntity currentAltar,
                                              @Nullable ServerPlayer owner) {
        List<ItemStack> recovered = new ArrayList<>();
        if (!activationPlacedInAltar) refundActivationToPlayer(owner);
        for (ItemStack stack : unplacedRitualInputs) {
            if (!stack.isEmpty()) recovered.add(stack.copy());
        }
        unplacedRitualInputs.clear();
        if (filledPedestals != null) {
            for (PlacedPedestal placed : filledPedestals) {
                Object pedestal = placed.pedestal();
                if (!isCurrentRitualHolder(pedestal)) continue;
                ItemStack removed = extractOwnedRitualInput(pedestal, placed.template());
                if (!removed.isEmpty()) recovered.add(removed);
            }
            filledPedestals = null;
        }
        if (altarStartAttempted && altar != null && currentAltar == altar) {
            Object currentRecipe = Reflect.getField(
                    altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null);
            Object currentId = Reflect.getField(altar, "currentRitualRecipeId").orElse(null);
            boolean ownedRecipe = currentRecipe == ritualRecipe
                    || ritualRecipe instanceof Recipe<?> recipe && recipe.getId().equals(currentId);
            if (ownedRecipe) {
                ItemStack removed = activationPlacedInAltar
                        ? extractOwnedRitualInput(altar, ritualActivationTemplate) : ItemStack.EMPTY;
                if (!removed.isEmpty()) {
                    if (activationExtractedFromPlayer != null) {
                        givePlayerActivation(removed, owner);
                        activationExtractedFromPlayer = null;
                    } else {
                        recovered.add(removed);
                    }
                }
                if (currentRecipe == ritualRecipe || currentId != null) {
                    // 先收回中心物品，避免原生中断把同一物品再次抛到世界中。
                    try {
                        altar.getClass().getMethod("stopRitual", boolean.class).invoke(altar, false);
                    } catch (ReflectiveOperationException exception) {
                        RSIntegrationMod.LOGGER.error("[RSI-Goety] Failed to stop interrupted ritual", exception);
                    }
                }
                Reflect.setField(altar, "currentRitualRecipeId", null);
                Reflect.setField(altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE, null);
                Reflect.setField(altar, "castingPlayer", null);
                Reflect.setField(altar, "castingPlayerId", null);
                Reflect.setField(altar, "currentTime", 0);
                Reflect.setField(altar, "structureTime", 0);
                Reflect.setField(altar, "remainingAdditionalIngredients", List.of());
                List<?> consumed = Reflect.<List<?>>getField(altar, "consumedIngredients").orElse(null);
                if (consumed != null) consumed.clear();
                if (altar instanceof BlockEntity blockEntity) blockEntity.setChanged();
            }
        }
        return recovered;
    }

    private static ItemStack extractOwnedRitualInput(Object holder, ItemStack template) {
        if (template.isEmpty()) return ItemStack.EMPTY;
        Object value = Reflect.getField(holder, "itemStackHandler").orElse(null);
        if (!(value instanceof LazyOptional<?> lazy)
                || !(lazy.resolve().orElse(null) instanceof IItemHandler handler)
                || handler.getSlots() <= 0) return ItemStack.EMPTY;
        ItemStack available = handler.getStackInSlot(0);
        if (!ItemStack.isSameItemSameTags(available, template)) return ItemStack.EMPTY;
        ItemStack removed = handler.extractItem(0,
                Math.min(available.getCount(), template.getCount()), false);
        if (holder instanceof BlockEntity be && !removed.isEmpty()) {
            be.setChanged();
            Level level = be.getLevel();
            if (level != null) {
                level.sendBlockUpdated(be.getBlockPos(), be.getBlockState(), be.getBlockState(), 3);
            }
        }
        return removed;
    }

    private static boolean isCurrentRitualHolder(Object holder) {
        return holder instanceof BlockEntity be && !be.isRemoved() && be.getLevel() != null
                && be.getLevel().hasChunkAt(be.getBlockPos())
                && be.getLevel().getBlockEntity(be.getBlockPos()) == be;
    }

    private void clearRitualInputTracking() {
        unplacedRitualInputs.clear();
        ritualActivationTemplate = ItemStack.EMPTY;
        altarStartAttempted = false;
        activationPlacedInAltar = false;
        filledPedestals = null;
        brazierInputRecovery.release();
    }

    private void refundActivationToPlayer() {
        refundActivationToPlayer(player);
    }

    private void refundActivationToPlayer(@Nullable ServerPlayer owner) {
        if (!activationPlacedInAltar && activationExtractedFromPlayer != null
                && !activationExtractedFromPlayer.isEmpty() && player != null) {
            forgetUnplacedInput(activationExtractedFromPlayer);
            givePlayerActivation(activationExtractedFromPlayer.copy(), owner);
            activationExtractedFromPlayer = null;
        }
    }

    private void givePlayerActivation(ItemStack stack, @Nullable ServerPlayer owner) {
        if (player == null || stack.isEmpty()) return;
        if (owner == null || player.hasDisconnected() || player.isRemoved()) {
            CraftItemRecovery.get(player.server).retain(player.getUUID(), stack);
        } else {
            ItemHandlerHelper.giveItemToPlayer(player, stack);
        }
    }

    private void recoverPendingRitualResult(@Nullable ServerPlayer player) {
        if (pendingRitualResult.isEmpty()) return;
        ItemStack result = pendingRitualResult;
        pendingRitualResult = ItemStack.EMPTY;
        ItemStack remainder = result;
        if (storageEndpoint() != null || storageEndpoint() != null) {
            remainder = insertIntoStorage(player, result.copy(), false);
        }
        if (!remainder.isEmpty() && player != null) {
            ItemHandlerHelper.giveItemToPlayer(player, remainder);
            remainder = ItemStack.EMPTY;
        }
        if (!remainder.isEmpty()) {
            ServerLevel level = resolveMachineLevel((ServerLevel) null);
            if (level != null && myPos != null) {
                ItemEntity entity =
                        new ItemEntity(
                                level, myPos.getX() + 0.5D, myPos.getY() + 1.0D,
                                myPos.getZ() + 0.5D, remainder.copy());
                level.addFreshEntity(entity);
            }
        }
    }

    // ── Prerequisite validation ─────────────────────────────────

    private boolean checkRitualPrerequisites(Object recipe, Object ritual) {
        if (!checkResearchRequirement(recipe)) return false;
        if (!checkSacrificeRequirement(recipe)) return false;
        if (!checkStructureRequirements(recipe)) return false;
        if (!checkEnchantmentRequirements(recipe, ritual)) return false;
        if (!checkEnchantCompatibility(recipe, ritual)) return false;
        return true;
    }

    private boolean checkResearchRequirement(Object recipe) {
        String researchId;
        try {
            Object value = recipe.getClass().getMethod("getResearch").invoke(recipe);
            researchId = value instanceof String string ? string : null;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Batch-Goety] Research requirement lookup failed; blocking ritual before extraction", e);
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.goety.error.prerequisite_check_failed"));
            return false;
        }
        if (researchId == null || researchId.isEmpty()) return true;
        Component researchName = resolveResearchName(researchId);
        if (GoetyReflection.researchListClass == null || GoetyReflection.seHelperClass == null) {
            rejectUnverifiablePrerequisite("research reflection unavailable", researchId);
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.goety.error.research_check_failed", researchName));
            return false;
        }
        try {
            Object research = GoetyReflection.researchListClass.getMethod("getResearch", String.class)
                    .invoke(null, researchId);
            if (research == null) {
                rejectUnverifiablePrerequisite("unknown research id", researchId);
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.goety.error.research_check_failed", researchName));
                return false;
            }

            Method hasResearch = findCompatibleStaticMethod(GoetyReflection.seHelperClass,
                    "hasResearch", player, research);
            if (hasResearch == null) {
                rejectUnverifiablePrerequisite("hasResearch method unavailable", researchId);
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.goety.error.research_check_failed", researchName));
                return false;
            }
            boolean hasIt = Boolean.TRUE.equals(hasResearch.invoke(null, player, research));
            if (!hasIt) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.goety.error.research_required", researchName));
                return false;
            }
            return true;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Batch-Goety] Research check failed; blocking ritual {} before extraction",
                    ((Recipe<?>) ritualRecipe).getId(), e);
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.goety.error.research_check_failed", researchName));
            return false;
        }
    }

    static Method findCompatibleStaticMethod(Class<?> owner, String name, Object... arguments) {
        if (owner == null || name == null) return null;
        methods:
        for (Method method : owner.getMethods()) {
            if (!method.getName().equals(name) || !Modifier.isStatic(method.getModifiers())
                    || method.getParameterCount() != arguments.length
                    || (method.getReturnType() != boolean.class
                    && method.getReturnType() != Boolean.class)) continue;
            Class<?>[] parameters = method.getParameterTypes();
            for (int i = 0; i < parameters.length; i++) {
                if (arguments[i] != null && !parameters[i].isInstance(arguments[i])) continue methods;
            }
            return method;
        }
        return null;
    }

    private void rejectUnverifiablePrerequisite(String reason, String detail) {
        ResourceLocation id = ritualRecipe instanceof Recipe<?> recipe ? recipe.getId() : null;
        RSIntegrationMod.LOGGER.error(
                "[RSI-Batch-Goety] Blocking ritual {} before extraction: {} ({})",
                id, reason, detail);
    }

    private boolean checkSacrificeRequirement(Object recipe) {
        boolean requires;
        try {
            requires = Boolean.TRUE.equals(
                    recipe.getClass().getMethod("requiresSacrifice").invoke(recipe));
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Batch-Goety] Sacrifice check failed; blocking ritual before extraction", e);
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.goety.error.prerequisite_check_failed"));
            return false;
        }
        if (!requires) return true;
        return true;
    }

    static Component displayComponent(Object value) {
        if (value instanceof Component component) return component;
        if (value instanceof String text && !text.isEmpty()) return Component.literal(text);
        return Component.literal("?");
    }

    private boolean checkStructureRequirements(Object recipe) {
        try {
            Object craftTypeValue = recipe.getClass().getMethod("getCraftType").invoke(recipe);
            String craftType = craftTypeValue instanceof String string ? string : null;
            if (craftType == null || craftType.isEmpty()) return true;
            ServerLevel level = resolveAltarLevel(player, myDim.location());
            boolean valid = level != null && level.isLoaded(myPos) && level.getBlockEntity(myPos) == altar
                    && checkNativeStructure(GoetyReflection.ritualRequirementsClass,
                            GoetyReflection.ritualBlockEntityClass, craftType, player, (BlockEntity) altar, level);
            if (!valid) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.goety.error.structure_mismatch", resolveCraftTypeName(craftType)));
                return false;
            }
            return true;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Batch-Goety] Structure check failed; blocking ritual before extraction", e);
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.goety.error.prerequisite_check_failed"));
            return false;
        }
    }

    static @Nullable ServerLevel resolveAltarLevel(ServerPlayer player, @Nullable ResourceLocation dimension) {
        return dimension == null ? player.serverLevel()
                : player.server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
    }

    static boolean checkNativeStructure(Class<?> requirements, Class<?> ritualBlock,
                                        String craftType, Player player, BlockEntity altar, Level level) {
        // 与手动激活使用同一入口，让附属模组按实际玩家和祭坛世界判断仪式要求。
        return PreparationMessageScope.callSilently(() -> {
            try {
                Method method;
                try {
                    method = requirements.getMethod("getProperStructure", String.class, Player.class,
                            ritualBlock, BlockPos.class, Level.class);
                } catch (NoSuchMethodException missingPlayerOverload) {
                    method = requirements.getMethod("getProperStructure", String.class,
                            ritualBlock, BlockPos.class, Level.class);
                    return Boolean.TRUE.equals(method.invoke(null, craftType, altar, altar.getBlockPos(), level));
                }
                return Boolean.TRUE.equals(method.invoke(null, craftType, player, altar, altar.getBlockPos(), level));
            } catch (ReflectiveOperationException exception) {
                throw new IllegalStateException("Goety ritual structure check failed", exception);
            }
        });
    }

    @SuppressWarnings("unchecked")
    private boolean checkRitualIsValid(Object ritual, ItemStack activationItem) {
        try {
            Recipe<?> r = (Recipe<?>) ritualRecipe;
            List<Ingredient> raw = r.getIngredients();
            List<Ingredient> filtered = new ArrayList<>();
            for (Ingredient ing : raw) {
                if (!ing.isEmpty()) filtered.add(ing);
            }
            ServerLevel level = resolveMachineLevel(player);
            boolean valid = (boolean) ritual.getClass()
                    .getMethod("isValid", Level.class, BlockPos.class, GoetyReflection.darkAltarBEClass,
                            Player.class, ItemStack.class, List.class)
                    .invoke(ritual, level, myPos, altar, player, activationItem, filtered);
            if (!valid) {
                RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] ritual.isValid() returned false for {}, activationEmpty={}, ingredientCount={} (filtered from {} raw)",
                        ((Recipe<?>) ritualRecipe).getId(), activationItem.isEmpty(), filtered.size(), raw.size());
                return false;
            }
            return true;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-Batch-Goety] ritual.isValid check failed", e);
            return false;
        }
    }

    private boolean checkEnchantmentRequirements(Object recipe, Object ritual) {
        if (GoetyReflection.enchantItemRitualClass == null || !GoetyReflection.enchantItemRitualClass.isInstance(ritual)) return true;
        int xpCost = Reflect.<Integer>invoke(recipe, "getXPLevelCost").orElse(0);
        if (recipe instanceof Recipe<?> dynamicRecipe
                && GoetyDynamicRitualRecipe.isSupported(dynamicRecipe)) {
            int targetLevel = GoetyDynamicRitualRecipe.inferTargetLevel(dynamicRecipe, targetOutput);
            ItemStack centre = GoetyDynamicRitualRecipe.buildInput(
                    dynamicRecipe, targetLevel, targetOutput);
            if (targetLevel == 0 || centre.isEmpty()) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.goety.error.prerequisite_check_failed"));
                return false;
            }
            xpCost = Reflect.<Integer>invoke(ritual, "getLevelCost", centre)
                    .orElse(Math.multiplyExact(xpCost, targetLevel));
        }
        if (xpCost > 0 && player.experienceLevel < xpCost) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.goety.error.insufficient_xp", xpCost, player.experienceLevel));
            return false;
        }
        return true;
    }

    private boolean checkEnchantCompatibility(Object recipe, Object ritual) {
        if (GoetyReflection.enchantItemRitualClass == null || !GoetyReflection.enchantItemRitualClass.isInstance(ritual)) return true;
        try {
            Object enchantment = Reflect.invoke(recipe, GoetyReflection.M_GET_ENCHANTMENT).orElse(null);
            if (enchantment == null) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.goety.error.no_enchantment"));
                return false;
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Batch-Goety] Enchantment check failed; blocking ritual before extraction", e);
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.goety.error.prerequisite_check_failed"));
            return false;
        }
        return true;
    }

    private ItemStack removeActivationFromMaterials(List<ItemStack> materials, Ingredient activationIng) {
        for (int i = 0; i < materials.size(); i++) {
            ItemStack stack = materials.get(i);
            if (activationIng.test(stack)) {
                materials.remove(i);
                return stack;
            }
        }
        ItemStack[] options = activationIng.getItems();
        if (options.length > 0) {
            Item baseItem = options[0].getItem();
            for (int i = 0; i < materials.size(); i++) {
                ItemStack stack = materials.get(i);
                if (stack.getItem() == baseItem) {
                    materials.remove(i);
                    return stack;
                }
            }
        }
        return ItemStack.EMPTY;
    }

    private ItemStack extractActivationFromPlayer(Ingredient ingredient) {
        var inv = player.getInventory();
        ItemStack result = ItemStack.EMPTY;

        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (ingredient.test(stack)) {
                result = stack.split(1);
                if (stack.isEmpty()) inv.items.set(i, ItemStack.EMPTY);
                break;
            }
        }
        if (result.isEmpty()) {
            ItemStack[] options = ingredient.getItems();
            if (options.length > 0) {
                Item baseItem = options[0].getItem();
                for (int i = 0; i < inv.items.size(); i++) {
                    ItemStack stack = inv.items.get(i);
                    if (stack.getItem() == baseItem) {
                        result = stack.split(1);
                        if (stack.isEmpty()) inv.items.set(i, ItemStack.EMPTY);
                        break;
                    }
                }
            }
        }
        if (result.isEmpty()) {
            ItemStack offhand = player.getOffhandItem();
            if (ingredient.test(offhand)) {
                result = offhand.split(1);
                if (offhand.isEmpty()) player.getInventory().offhand.set(0, ItemStack.EMPTY);
            }
        }

        if (!result.isEmpty()) {
            player.getInventory().setChanged();
            player.inventoryMenu.broadcastChanges();
        }
        return result;
    }

    // ── Reflection helpers ───────────────────────────────────────

    /** Start a ritual on the altar via reflection (DarkAltarBlockEntity.startRitual).
     * @return true if the ritual started successfully */
    private boolean startAltarRitual(Object altar, ServerPlayer player, ItemStack activation, Object recipe) {
        int before = activation.getCount();
        try {

            Method m = GoetyReflection.darkAltarBEClass.getMethod("startRitual", Player.class, ItemStack.class, GoetyReflection.ritualRecipeClass);
            altarStartAttempted = true;
            m.invoke(altar, player, activation, recipe);
            boolean active = Reflect.getField(
                    altar, GoetyReflection.F_CURRENT_RITUAL_RECIPE).orElse(null) != null;
            if (!active) {
                RSIntegrationMod.LOGGER.warn(
                        "[RSI-Batch-Goety] startRitual returned without setting currentRitualRecipe");
            }
            return active;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.error("[RSI-Batch-Goety] startRitual failed", e);
            return false;
        } finally {
            int moved = before - activation.getCount();
            if (moved > 0) {
                activationPlacedInAltar = true;
                forgetUnplacedInput(ritualActivationTemplate.copyWithCount(moved));
            }
        }
    }

    // ── Plan-time validation ─────────────────────────────────────

    public record PlanPrerequisiteCheck(List<Component> warnings, boolean blocked) {
        public PlanPrerequisiteCheck {
            warnings = List.copyOf(warnings);
        }
    }

    enum PlanStructureProbe {
        VERIFIED,
        UNLOADED,
        STRUCTURE_MISMATCH,
        INVALID_BINDING,
        CHECK_UNAVAILABLE
    }

    enum PlanStructureOutcome {
        VERIFIED,
        DEFERRED_UNLOADED,
        STRUCTURE_MISMATCH,
        INVALID_BINDING,
        CHECK_UNAVAILABLE,
        NO_BINDING
    }

    static PlanStructureOutcome summarizePlanStructureProbes(List<PlanStructureProbe> probes) {
        if (probes == null || probes.isEmpty()) return PlanStructureOutcome.NO_BINDING;
        if (probes.contains(PlanStructureProbe.VERIFIED)) return PlanStructureOutcome.VERIFIED;
        // An unloaded bound altar may be perfectly valid. Execution performs the
        // authoritative preflight again before reserving any material.
        if (probes.contains(PlanStructureProbe.UNLOADED)) {
            return PlanStructureOutcome.DEFERRED_UNLOADED;
        }
        if (probes.contains(PlanStructureProbe.CHECK_UNAVAILABLE)) {
            return PlanStructureOutcome.CHECK_UNAVAILABLE;
        }
        if (probes.contains(PlanStructureProbe.STRUCTURE_MISMATCH)) {
            return PlanStructureOutcome.STRUCTURE_MISMATCH;
        }
        return PlanStructureOutcome.INVALID_BINDING;
    }

    /** Builds the target-recipe machine list shown in the crafting plan. */
    public static List<MachineCandidateView> getPlanMachineCandidates(
            ServerPlayer player, Recipe<?> recipe,
            @Nullable CraftStorageEndpoint endpoint) {
        if (player == null || recipe == null || GoetyReflection.ritualRecipeClass == null
                || !GoetyReflection.ritualRecipeClass.isInstance(recipe)) {
            return List.of();
        }
        ModType recipeType = ModType.classifyRecipe(recipe);
        if (recipeType == null) return List.of();

        List<MachineCandidateView> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (AltarBindingRegistry.BoundMachine machine :
                AltarBindingRegistry.getBoundMachinesForRecipe(
                        player, recipeType, recipe.getId())) {
            if (!GoetyBindingRules.matches(
                    machine.blockKey(), null, GoetyBindingRules.ALTAR_FILTER)) continue;
            String key = machine.dim() + "@" + machine.pos().asLong();
            if (!seen.add(key)) continue;

            ServerLevel level = resolveAltarLevel(player, machine.dim());
            // 未加载的远程祭坛无法完成可靠的灵魂/结构预检。保留绑定记录供执行阶段
            // 使用，但不要在规划阶段为每个未加载候选创建完整委托并生成临时诊断。
            if (level == null || !level.isLoaded(machine.pos())) {
                result.add(new MachineCandidateView(machine.dim().toString(),
                        machine.pos().getX(), machine.pos().getY(), machine.pos().getZ(),
                        ItemStack.EMPTY, MachineCandidateView.State.TEMPORARY,
                        Component.translatable("rsi.machine_candidate.temporary")));
                continue;
            }
            ItemStack icon = new ItemStack(level.getBlockState(machine.pos()).getBlock());

            MachineCandidateView.State state;
            Component status;
            GoetyBatchDelegate delegate = null;
            try {
                if (level == null || !level.isLoaded(machine.pos())) {
                    state = MachineCandidateView.State.TEMPORARY;
                    status = Component.translatable("rsi.machine_candidate.temporary");
                } else {
                    delegate = new GoetyBatchDelegate();
                    delegate.setStorageEndpoint(endpoint);
                    IBatchDelegate.PreparationResult preparation = PreparationMessageScope.prepare(
                            delegate, player, recipe.getId(), machine.dim(), machine.pos());
                    if (preparation.state() == IBatchDelegate.PreparationState.READY) {
                        state = MachineCandidateView.State.READY;
                        status = Component.translatable("rsi.machine_candidate.ready");
                    } else if (preparation.state() == IBatchDelegate.PreparationState.RETRY) {
                        state = MachineCandidateView.State.TEMPORARY;
                        status = preparation.userMessage() != null
                                ? preparation.userMessage()
                                : Component.translatable("rsi.machine_candidate.temporary");
                    } else {
                        state = MachineCandidateView.State.INCOMPATIBLE;
                        status = Component.translatable("rsi.machine_candidate.incompatible");
                    }
                }
            } catch (RuntimeException exception) {
                state = MachineCandidateView.State.TEMPORARY;
                status = Component.translatable("rsi.machine_candidate.check_failed");
                RSIntegrationMod.LOGGER.debug(
                        "[RSI-Batch-Goety] Plan machine candidate probe failed at {}",
                        machine.pos(), exception);
            } finally {
                if (delegate != null) delegate.releasePreparationResources();
            }
            result.add(new MachineCandidateView(machine.dim().toString(),
                    machine.pos().getX(), machine.pos().getY(), machine.pos().getZ(),
                    icon, state, status));
        }
        ResourceLocation playerDim = player.level().dimension().location();
        result.sort(Comparator
                .comparingInt((MachineCandidateView candidate) ->
                        candidate.state() == MachineCandidateView.State.READY ? 0 : 1)
                .thenComparingInt(candidate -> candidate.dimension().equals(playerDim.toString()) ? 0 : 1));
        return List.copyOf(result);
    }

    public static @Nullable MachineCandidateView firstReadyPlanMachine(
            ServerPlayer player, Recipe<?> recipe,
            @Nullable CraftStorageEndpoint endpoint) {
        return firstReadyMachine(getPlanMachineCandidates(player, recipe, endpoint));
    }

    static @Nullable MachineCandidateView firstReadyMachine(
            List<MachineCandidateView> candidates) {
        if (candidates == null) return null;
        return candidates.stream()
                .filter(candidate -> candidate.state() == MachineCandidateView.State.READY)
                .findFirst()
                .orElse(null);
    }

    static boolean hasReadyMachine(List<MachineCandidateView> candidates) {
        return firstReadyMachine(candidates) != null;
    }

    /** 检查是否存在临时不可用的候选祭坛。 */
    public static boolean hasTemporaryMachine(List<MachineCandidateView> candidates) {
        return candidates != null && candidates.stream()
                .anyMatch(candidate -> candidate.state() == MachineCandidateView.State.TEMPORARY);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim,
                                                  @Nullable BlockPos pos) {
        return checkPlanPrerequisites(player, recipe, dim, pos).warnings();
    }

    public static PlanPrerequisiteCheck checkPlanPrerequisites(
            ServerPlayer player, Recipe<?> recipe,
            @Nullable ResourceLocation dim,
            @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;

        if (GoetyReflection.ritualRecipeClass == null
                || !GoetyReflection.ritualRecipeClass.isInstance(recipe)) {
            return new PlanPrerequisiteCheck(warnings, false);
        }

        // Research check
        String researchId = null;
        try {
            Object value = recipe.getClass().getMethod("getResearch").invoke(recipe);
            researchId = value instanceof String string ? string : null;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Batch-Goety] Plan research lookup failed; blocking ritual", e);
            warnings.add(Component.translatable(
                    "rsi.goety.warn.prerequisite_check_failed"));
            blocked = true;
        }
        if (researchId != null && !researchId.isEmpty()) {
            boolean hasResearch = false;
            boolean checkAvailable = false;
            try {
                if (GoetyReflection.researchListClass != null && GoetyReflection.seHelperClass != null) {
                    Object research = GoetyReflection.researchListClass.getMethod("getResearch", String.class)
                            .invoke(null, researchId);
                    if (research != null) {
                        Method hasResearchMethod = findCompatibleStaticMethod(
                                GoetyReflection.seHelperClass, "hasResearch", player, research);
                        if (hasResearchMethod != null) {
                            hasResearch = Boolean.TRUE.equals(
                                    hasResearchMethod.invoke(null, player, research));
                            checkAvailable = true;
                        }
                    }
                }
            } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Research verification skipped", e); }
            if (!checkAvailable) {
                warnings.add(Component.translatable(
                        "rsi.goety.warn.research_check_failed",
                        resolveResearchName(researchId)));
                blocked = true;
            } else if (!hasResearch) {
                warnings.add(Component.translatable(
                        "rsi.goety.warn.research_missing",
                        resolveResearchName(researchId)));
                blocked = true;
            }
        }

        Object ritual = null;
        try {
            ritual = recipe.getClass().getMethod(GoetyReflection.M_GET_RITUAL).invoke(recipe);
            if (ritual == null) {
                warnings.add(Component.translatable(
                        "rsi.goety.warn.prerequisite_check_failed"));
                blocked = true;
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Batch-Goety] Plan ritual lookup failed; blocking ritual", e);
            warnings.add(Component.translatable(
                    "rsi.goety.warn.prerequisite_check_failed"));
            blocked = true;
        }

        if (ritual != null && GoetyRitualPolicy.classify(recipe, ritual)
                == GoetyRitualPolicy.Execution.MANUAL_CONFIRMATION) {
            warnings.add(Component.translatable(
                    "rsi.goety.warn.manual_confirmation"));
        }

        try {
            boolean requiresSacrifice = Boolean.TRUE.equals(
                    recipe.getClass().getMethod("requiresSacrifice").invoke(recipe));
            if (requiresSacrifice) {
                Component name = displayComponent(
                        Reflect.invoke(recipe, "getEntityToSacrificeDisplayName").orElse(null));
                warnings.add(Component.translatable(
                        "rsi.goety.warn.manual_sacrifice", name));
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Batch-Goety] Plan sacrifice lookup failed; blocking ritual", e);
            warnings.add(Component.translatable(
                    "rsi.goety.warn.prerequisite_check_failed"));
            blocked = true;
        }

        // Structure/craftType check. Do not treat an unloaded remote altar as
        // structurally invalid: preview is advisory, while execution repeats the
        // full check before its material ledger reserves or commits anything.
        try {
            Object craftTypeValue = recipe.getClass().getMethod("getCraftType").invoke(recipe);
            String craftType = craftTypeValue instanceof String string ? string : null;
            if (craftType != null && !craftType.isEmpty()) {
                PlanStructureOutcome outcome = assessBoundAltarStructures(
                        player, recipe, craftType, dim, pos);
                switch (outcome) {
                    case VERIFIED -> { }
                    case DEFERRED_UNLOADED -> warnings.add(Component.translatable(
                            "rsi.goety.warn.altar_unloaded",
                            resolveCraftTypeName(craftType)));
                    case STRUCTURE_MISMATCH -> {
                        warnings.add(Component.translatable(
                                "rsi.goety.warn.structure_mismatch",
                                resolveCraftTypeName(craftType)));
                        blocked = true;
                    }
                    case INVALID_BINDING -> {
                        warnings.add(Component.translatable(
                                "rsi.goety.warn.bound_altar_invalid"));
                        blocked = true;
                    }
                    case CHECK_UNAVAILABLE -> {
                        warnings.add(Component.translatable(
                                "rsi.goety.warn.prerequisite_check_failed"));
                        blocked = true;
                    }
                    case NO_BINDING -> {
                        warnings.add(Component.translatable(
                                "rsi.goety.warn.no_bound_altar",
                                resolveCraftTypeName(craftType)));
                        blocked = true;
                    }
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Batch-Goety] Plan structure check failed; blocking ritual", e);
            warnings.add(Component.translatable(
                    "rsi.goety.warn.prerequisite_check_failed"));
            blocked = true;
        }

        if (ritual != null && GoetyReflection.enchantItemRitualClass != null
                && GoetyReflection.enchantItemRitualClass.isInstance(ritual)) {
            try {
                Object xpValue = recipe.getClass().getMethod("getXPLevelCost").invoke(recipe);
                int xpCost = xpValue instanceof Number number ? number.intValue() : 0;
                if (xpCost > player.experienceLevel) {
                    warnings.add(Component.translatable(
                            "rsi.goety.error.insufficient_xp",
                            xpCost, player.experienceLevel));
                    blocked = true;
                }
                Object enchantment = recipe.getClass()
                        .getMethod(GoetyReflection.M_GET_ENCHANTMENT).invoke(recipe);
                if (enchantment == null) {
                    warnings.add(Component.translatable(
                            "rsi.goety.error.no_enchantment"));
                    blocked = true;
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn(
                        "[RSI-Batch-Goety] Plan enchantment check failed; blocking ritual", e);
                warnings.add(Component.translatable(
                        "rsi.goety.warn.prerequisite_check_failed"));
                blocked = true;
            }
        }

        return new PlanPrerequisiteCheck(warnings, blocked);
    }

    private static PlanStructureOutcome assessBoundAltarStructures(
            ServerPlayer player, Recipe<?> recipe, String craftType,
            @Nullable ResourceLocation preferredDim, @Nullable BlockPos preferredPos) {
        ModType recipeType = ModType.classifyRecipe(recipe);
        if (recipeType == null) return PlanStructureOutcome.NO_BINDING;

        List<AltarBindingRegistry.BoundMachine> candidates = new ArrayList<>();
        for (AltarBindingRegistry.BoundMachine machine :
                AltarBindingRegistry.getBoundMachinesForRecipe(
                        player, recipeType, recipe.getId())) {
            if (!GoetyBindingRules.matches(
                    machine.blockKey(), null, GoetyBindingRules.ALTAR_FILTER)) {
                continue;
            }
            boolean duplicate = candidates.stream().anyMatch(existing ->
                    existing.dim().equals(machine.dim())
                            && existing.pos().equals(machine.pos()));
            if (!duplicate) candidates.add(machine);
        }
        if (preferredDim != null && preferredPos != null) {
            candidates.sort(Comparator.comparingInt(machine ->
                    machine.dim().equals(preferredDim)
                            && machine.pos().equals(preferredPos) ? 0 : 1));
        }

        List<PlanStructureProbe> probes = new ArrayList<>(candidates.size());
        for (AltarBindingRegistry.BoundMachine candidate : candidates) {
            PlanStructureProbe probe = probeBoundAltarStructure(
                    player, recipe.getId(), craftType, candidate);
            probes.add(probe);
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-Batch-Goety] Plan structure candidate: recipe={} craftType={} dim={} pos={} result={}",
                    recipe.getId(), craftType, candidate.dim(), candidate.pos(), probe);
        }
        PlanStructureOutcome outcome = summarizePlanStructureProbes(probes);
        RSIntegrationMod.LOGGER.debug(
                "[RSI-Batch-Goety] Plan structure summary: recipe={} candidates={} outcome={}",
                recipe.getId(), candidates.size(), outcome);
        return outcome;
    }

    private static PlanStructureProbe probeBoundAltarStructure(
            ServerPlayer player, ResourceLocation recipeId, String craftType,
            AltarBindingRegistry.BoundMachine candidate) {
        if (GoetyReflection.ritualRequirementsClass == null
                || GoetyReflection.ritualBlockEntityClass == null
                || GoetyReflection.darkAltarBEClass == null) {
            return PlanStructureProbe.CHECK_UNAVAILABLE;
        }

        ServerLevel level = resolveAltarLevel(player, candidate.dim());
        if (level == null) return PlanStructureProbe.INVALID_BINDING;
        if (!level.isLoaded(candidate.pos())) return PlanStructureProbe.UNLOADED;

        BlockEntity be = level.getBlockEntity(candidate.pos());
        if (be == null || !GoetyReflection.darkAltarBEClass.isInstance(be)) {
            return PlanStructureProbe.INVALID_BINDING;
        }

        try {
            return checkNativeStructure(GoetyReflection.ritualRequirementsClass,
                    GoetyReflection.ritualBlockEntityClass, craftType, player, be, level)
                    ? PlanStructureProbe.VERIFIED
                    : PlanStructureProbe.STRUCTURE_MISMATCH;
        } catch (RuntimeException exception) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Batch-Goety] Plan structure probe failed: recipe={} dim={} pos={}",
                    recipeId, candidate.dim(), candidate.pos(), exception);
            return PlanStructureProbe.CHECK_UNAVAILABLE;
        }
    }

    /**
     * Goety's craftType label. Returned as a Component with the raw id as fallback
     * text so the client resolves it: this runs server-side, where neither Goety's
     * nor our own lang table is loaded.
     */
    private static Component resolveCraftTypeName(String craftType) {
        return Component.translatableWithFallback(
                "jei.goety.craftType." + craftType, craftType);
    }

    /**
     * Resolves a research id to the matching research-scroll item's name.
     *
     * <p>Returns the item's Component rather than its rendered text: this runs
     * server-side, and only the client can resolve item translation keys.</p>
     */
    private static Component resolveResearchName(String researchId) {
        try {
            ResourceLocation rl = ResourceLocation.tryParse(researchId);
            String path = rl != null ? rl.getPath() : researchId;
            String ns = (rl != null && !rl.getNamespace().equals("minecraft"))
                    ? rl.getNamespace() : null;
            String scrollPath = path + "_scroll";

            if (ns != null) {
                Item item = BuiltInRegistries.ITEM.get(new ResourceLocation(ns, scrollPath));
                if (item != null && item != Items.AIR)
                    return item.getDefaultInstance().getDisplayName();
            }

            Item item = BuiltInRegistries.ITEM.get(new ResourceLocation(ModIds.GOETY, scrollPath));
            if (item != null && item != Items.AIR)
                return item.getDefaultInstance().getDisplayName();

            for (var entry : BuiltInRegistries.ITEM.entrySet()) {
                if (entry.getKey().location().getPath().equals(scrollPath)) {
                    return entry.getValue().getDefaultInstance().getDisplayName();
                }
            }
        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI-Batch-Goety] Research name lookup skipped", e); }
        return Component.literal(researchId);
    }
}
