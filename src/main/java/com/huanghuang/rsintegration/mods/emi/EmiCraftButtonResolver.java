package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.util.SharedText;
import com.huanghuang.rsintegration.machine.client.ClientBindingLookup;
import com.huanghuang.rsintegration.feature.pattern.client.PatternRecipeButton;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.ftbquests.client.QuestSubmissionClient;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionSnapshot;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.recipe.viewer.RecipeCraftTooltip;
import com.huanghuang.rsintegration.recipe.viewer.RecipeMachineCategoryPolicy;
import com.huanghuang.rsintegration.recipe.viewer.RecipeIdNormalizer;
import com.huanghuang.rsintegration.recipe.viewer.SophisticatedStorageRecipeIdResolver;
import com.huanghuang.rsintegration.recipe.viewer.StandardRecipeIdResolver;
import com.huanghuang.rsintegration.recipe.viewer.WishingFountainRecipeIdResolver;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.ui.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.mods.goety.GoetyBindingRules;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronAlchemistJeiBridge;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRSModule;
import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageAccess;
import com.huanghuang.rsintegration.mods.goety.GoetyRitualPolicy;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.machine.client.BindingBackendResolver;
import com.huanghuang.rsintegration.client.input.GuiNavStack;
import com.huanghuang.rsintegration.client.recipe.screen.RecipeTargetPicker;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.util.ModIds;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.runtime.EmiSidebars;
import dev.emi.emi.screen.RecipeScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;
import com.huanghuang.rsintegration.crafting.availability.RecipeAvailabilityKey;
import com.huanghuang.rsintegration.crafting.planning.PlanningRequestIds;
import com.huanghuang.rsintegration.mods.apotheosis.ApotheosisGemCuttingRecipe;
import com.huanghuang.rsintegration.mods.arsnouveau.ArsRecipeClassifier;
import com.huanghuang.rsintegration.mods.arsnouveau.ArsTileAccess;
import com.huanghuang.rsintegration.mods.avaritia.CraftingTableBatchDelegate;
import com.huanghuang.rsintegration.mods.botania.ManaPoolBindingFilters;
import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageRecipe;
import com.huanghuang.rsintegration.mods.pmmo.PmmoRSModule;
import java.util.Map;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

public final class EmiCraftButtonResolver {
    private static final ResourceLocation SMELTING = id("minecraft", "smelting");
    private static final ResourceLocation BLASTING = id("minecraft", "blasting");
    private static final ResourceLocation SMOKING = id("minecraft", "smoking");
    private static final ResourceLocation CAMPFIRE = id("minecraft", "campfire");
    private static final ResourceLocation STONECUTTING = id("minecraft", "stonecutting");
    private static final ResourceLocation SMITHING = id("minecraft", "smithing");
    private static final ResourceLocation ANVIL = id("minecraft", "anvil");
    private static final ResourceLocation CRAFTING = id("minecraft", "crafting");
    private static final ResourceLocation CRAB_TRAP = id("crabbersdelight", "crab_trap_loot");

    private static final ClassValue<EmiFields> EMI_FIELDS = new ClassValue<>() {
        @Override
        protected EmiFields computeValue(Class<?> type) {
            return new EmiFields(
                    findFieldUp(type, "recipe"),
                    findFieldUp(type, "originalId"),
                    findFieldUp(type, "category"));
        }
    };

    private static final ClassValue<Method> JEI_CATEGORY_RECIPE_TYPE = noArgMethodCache("getRecipeType");
    private static final ClassValue<Method> RECIPE_TYPE_UID = noArgMethodCache("getUid");
    private static final ClassValue<Method> GOETY_GET_RITUAL = noArgMethodCache("getRitual");
    private static final ClassValue<Method> YHK_GET_RESULT = noArgMethodCache("getResult");

    private EmiCraftButtonResolver() {}

    static Optional<EmiCraftButtonSpec> resolve(EmiRecipe emiRecipe) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) return Optional.empty();

        Object displayRecipe = emiRecipe instanceof EmiBackedRecipe backed
                ? backed.rsi$sourceRecipe()
                : jemiDisplayRecipe(emiRecipe);
        Recipe<?> backingRecipe = safeBackingRecipe(emiRecipe);
        Object sourceRecipe = displayRecipe != null ? displayRecipe : backingRecipe;
        if (sourceRecipe == null) sourceRecipe = recipeFromManager(emiRecipe.getId());
        if (IronAlchemistJeiBridge.isNativeRecipe(sourceRecipe)) {
            IronSpellBooksRecipe alchemist = IronAlchemistJeiBridge.resolve(sourceRecipe, null, minecraft.level);
            if (alchemist == null) return Optional.empty();
            sourceRecipe = alchemist;
            backingRecipe = alchemist;
        }

        if (sourceRecipe instanceof QuestSubmissionSnapshot quest) {
            ResourceLocation recipeId = QuestSubmissionTargetIds.of(quest.questId());
            Runnable action = () -> QuestSubmissionClient.preview(quest.questId());
            return Optional.of(new EmiCraftButtonSpec(recipeId, null,
                    SharedText.CRAFT_AND_SUBMIT_QUEST.text(), action, null, null, null));
        }
        if (sourceRecipe == null) return Optional.empty();

        ResourceLocation categoryId = originalCategoryId(emiRecipe);
        ResourceLocation recipeId = resolveRecipeId(emiRecipe, sourceRecipe, backingRecipe);
        if (recipeId == null) return Optional.empty();
        Recipe<?> nativeRecipe = sourceRecipe instanceof Recipe<?> source ? source : backingRecipe;
        Recipe<?> targetRecipe = nativeRecipe == null ? null
                : RecipeTargetPicker.selectableRecipe(nativeRecipe, recipeId, minecraft.level.getRecipeManager());
        boolean selectableSmithing = targetRecipe instanceof SmithingRecipe;

        String filter = selectableSmithing ? "block.minecraft.smithing_table"
                : resolveFilter(sourceRecipe, backingRecipe, categoryId);
        boolean generic = isCraftingRecipe(sourceRecipe, backingRecipe, categoryId);
        if (filter == null && generic) filter = "generic";
        if (filter == null) return Optional.empty();

        ModType recipeModType = selectableSmithing ? ModType.byId("smithing")
                : resolveModType(sourceRecipe, backingRecipe);
        boolean virtual = recipeModType != null && recipeModType.isVirtual();
        if (isUnsupportedGoetyRitual(sourceRecipe)) return Optional.empty();

        ResourceLocation dimension;
        BlockPos machinePos;
        BindingStorage.BindingEntry binding = null;
        if (generic || virtual) {
            dimension = minecraft.level.dimension().location();
            machinePos = minecraft.player.blockPosition();
        } else {
            ModType bindingType = ModType.findById(filter);
            if (bindingType == null || bindingType == ModType.GENERIC) {
                bindingType = recipeModType;
            }
            binding = findBinding(
                    filter, selectableSmithing ? targetRecipe : sourceRecipe, backingRecipe, bindingType);
            if (binding == null) {
                var pattern = targetRecipe == null ? PatternRecipeButton.candidate(nativeRecipe, recipeId) : null;
                if (pattern == null) return Optional.empty();
                return Optional.of(new EmiCraftButtonSpec(recipeId, null, pattern.tooltip(),
                        pattern::preview, null, null, pattern));
            }
            dimension = binding.dim();
            machinePos = binding.pos();
        }

        ModType filteredType = ModType.findById(filter);
        ModType modType = filteredType != null ? filteredType : recipeModType;
        boolean selectable = targetRecipe != null;
        ItemStack baseItem = selectable ? ItemStack.EMPTY : smithingBase(emiRecipe, categoryId, recipeId, filter);
        ItemStack targetOutput = selectable ? ItemStack.EMPTY : adapterOutput(emiRecipe, sourceRecipe);
        Runnable craftAction = selectable
                ? RecipeTargetPicker.preview(targetRecipe, recipeId,
                        "generic".equals(filter) ? null : dimension, "generic".equals(filter) ? null : machinePos,
                        () -> emiRecipe.getOutputs().stream().map(EmiStack::getItemStack).toList())
                : createCraftAction(recipeId, dimension, machinePos, filter, baseItem, targetOutput,
                        nativeRecipe, emiRecipe);

        Runnable machineAction = null;
        if (binding != null && modType != null
                && (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                    || BindingBackendResolver.isBeyondDimensionsBinding(dimension, machinePos))
                && supportsGui(binding.blockKey(), binding.blockRegKey())) {
            ResourceLocation actionDimension = dimension;
            BlockPos actionPos = machinePos;
            ItemStack actionBase = baseItem.isEmpty() ? null : baseItem.copy();
            machineAction = () -> openMachine(actionDimension, actionPos, recipeId, actionBase);
        }

        return Optional.of(new EmiCraftButtonSpec(recipeId, modType,
                RecipeCraftTooltip.resolve(filter, recipeModType, binding), craftAction, machineAction,
                selectable ? null : RecipeAvailabilityKey.of(
                        recipeId, dimension, machinePos, baseItem, targetOutput), null));
    }

    @Nullable
    private static Object jemiDisplayRecipe(EmiRecipe recipe) {
        if (!"dev.emi.emi.jemi.JemiRecipe".equals(recipe.getClass().getName())) return null;
        return readField(recipe, EMI_FIELDS.get(recipe.getClass()).recipe());
    }

    @Nullable
    static Recipe<?> safeBackingRecipe(EmiRecipe recipe) {
        try {
            return recipe.getBackingRecipe();
        } catch (RuntimeException exception) {
            RsiCore.LOGGER.debug("[RSI-EMI] Failed to read backing recipe for {}", recipe.getId(), exception);
            return null;
        }
    }

    @Nullable
    private static Recipe<?> recipeFromManager(@Nullable ResourceLocation id) {
        if (id == null || isJemiSyntheticId(id) || Minecraft.getInstance().level == null) return null;
        return Minecraft.getInstance().level.getRecipeManager().byKey(id).orElse(null);
    }

    @Nullable
    public static ResourceLocation recipeId(EmiRecipe recipe) {
        Recipe<?> backing = safeBackingRecipe(recipe);
        Object display = recipe instanceof EmiBackedRecipe backed ? backed.rsi$sourceRecipe() : jemiDisplayRecipe(recipe);
        return resolveRecipeId(recipe, display != null ? display : backing, backing);
    }

    @Nullable
    private static ResourceLocation resolveRecipeId(EmiRecipe emiRecipe, Object source,
                                                      @Nullable Recipe<?> backing) {
        ResourceLocation wishingFountain = WishingFountainRecipeIdResolver.resolve(source);
        if (wishingFountain != null) return wishingFountain;
        ResourceLocation grouped = SophisticatedStorageRecipeIdResolver.resolve(source);
        if (grouped != null) return grouped;
        if (source instanceof PmmoSalvageRecipe salvage) {
            return salvage.recipeId();
        }
        ResourceLocation overridden = StandardRecipeIdResolver.resolveOverride(source);
        if (overridden != null) return RecipeIdNormalizer.normalize(overridden);
        if (backing != null) return backing.getId();

        ResourceLocation standard = StandardRecipeIdResolver.resolve(source);
        if (standard != null) return RecipeIdNormalizer.normalize(standard);

        Object original = readField(emiRecipe, EMI_FIELDS.get(emiRecipe.getClass()).originalId());
        if (original instanceof ResourceLocation id) return RecipeIdNormalizer.normalize(id);

        ResourceLocation emiId = emiRecipe.getId();
        return emiId == null || isJemiSyntheticId(emiId) ? null : emiId;
    }

    @Nullable
    private static ResourceLocation originalCategoryId(EmiRecipe recipe) {
        Object jeiCategory = readField(recipe, EMI_FIELDS.get(recipe.getClass()).category());
        if (jeiCategory != null) {
            try {
                Method getRecipeType = JEI_CATEGORY_RECIPE_TYPE.get(jeiCategory.getClass());
                Object recipeType = getRecipeType == null ? null : getRecipeType.invoke(jeiCategory);
                Method getUid = recipeType == null ? null : RECIPE_TYPE_UID.get(recipeType.getClass());
                Object uid = getUid == null ? null : getUid.invoke(recipeType);
                if (uid instanceof ResourceLocation id) return id;
            } catch (ReflectiveOperationException | RuntimeException exception) {
                RsiCore.LOGGER.debug("[RSI-EMI] Failed to read JEMI category", exception);
            }
        }
        return recipe.getCategory() == null ? null : recipe.getCategory().getId();
    }

    @Nullable
    private static String resolveFilter(Object source, @Nullable Recipe<?> backing,
                                        @Nullable ResourceLocation categoryId) {
        if (source instanceof IronSpellBooksRecipe iron
                && iron.machine() == IronSpellBooksRecipe.Machine.ALCHEMIST_CAULDRON) {
            return IronSpellBooksRSModule.ALCHEMIST_CAULDRON_TYPE;
        }
        if (source instanceof ApotheosisGemCuttingRecipe) {
            return "apotheosis_gem_cutting";
        }
        if (source instanceof PmmoSalvageRecipe
                && ModList.get().isLoaded(ModIds.PMMO) && RSIntegrationConfig.ENABLE_PMMO.get()) {
            return PmmoRSModule.TYPE_ID;
        }

        String className = source.getClass().getName();
        if (isGoetyRitual(className)) return GoetyBindingRules.ALTAR_FILTER;
        if ("com.Polarice3.Goety.common.crafting.BrazierRecipe".equals(className)) {
            return GoetyBindingRules.BRAZIER_FILTER;
        }

        String yhk = classifyYhkCooking(source);
        if (yhk != null) return yhk;

        String botaniaManaPool = ManaPoolBindingFilters.filterForRecipe(source);
        if (botaniaManaPool != null) return botaniaManaPool;

        String categoryFilter = categoryId == null ? null : ModType.filterForJeiUid(categoryId.toString());
        if (!RecipeMachineCategoryPolicy.allowClassFallback(categoryId, className, categoryFilter)) return null;
        if (categoryFilter != null) return categoryFilter;

        if (SMITHING.equals(categoryId)) {
            if (className.startsWith("com.stal111.forbidden_arcanus.")) return "hephaestus_forge";
            if (className.startsWith("committee.nova.mods.avaritia.")) return ModIds.ID_AVARITIA_SMITHING;
            return "block.minecraft.smithing_table";
        }
        if (SMELTING.equals(categoryId)) return "block.minecraft.furnace";
        if (BLASTING.equals(categoryId)) return "block.minecraft.blast_furnace";
        if (SMOKING.equals(categoryId)) return "block.minecraft.smoker";
        if (CAMPFIRE.equals(categoryId)) return "block.minecraft.campfire";
        if (STONECUTTING.equals(categoryId)) return "block.minecraft.stonecutter";
        if (ANVIL.equals(categoryId)) return "block.minecraft.anvil";
        if (CRAB_TRAP.equals(categoryId)) return "crabbersdelight";

        if (className.startsWith("committee.nova.mods.avaritia.common.crafting.recipe.")) {
            if (className.endsWith("CompressorRecipe")) return null;
            return className.endsWith("ExtremeSmithingRecipe")
                    ? ModIds.ID_AVARITIA_SMITHING : ModIds.ID_AVARITIA_CRAFTING;
        }

        String classFilter = ModType.filterForRecipeClass(className);
        if (classFilter != null) return classFilter;
        if (className.startsWith("alabaster.crabbersdelight.")) return "crabbersdelight";

        Recipe<?> nativeRecipe = source instanceof Recipe<?> recipe ? recipe : backing;
        if (nativeRecipe != null
                && ArsRecipeClassifier.isGlyph(
                    ArsTileAccess.recipeTypeId(nativeRecipe))) {
            return ModIds.ID_ARS_SCRIBES_TABLE;
        }
        return null;
    }

    private static boolean isCraftingRecipe(Object source, @Nullable Recipe<?> backing,
                                             @Nullable ResourceLocation categoryId) {
        return source instanceof CraftingRecipe || backing instanceof CraftingRecipe
                || CRAFTING.equals(categoryId);
    }

    private static ModType resolveModType(Object source, @Nullable Recipe<?> backing) {
        if (source instanceof PmmoSalvageRecipe) {
            return ModType.byId(PmmoRSModule.TYPE_ID);
        }
        String className = source.getClass().getName();
        if (className.startsWith("net.blay09.mods.farmingforblockheads.")) {
            return ModType.byId("farmingforblockheads");
        }
        Recipe<?> nativeRecipe = source instanceof Recipe<?> recipe ? recipe : backing;
        if (nativeRecipe != null) {
            ModType type = ModType.classifyRecipe(nativeRecipe);
            if (type != null) return type;
        }
        ModType type = ModType.findByRecipeClass(className);
        return type != null ? type : ModType.GENERIC;
    }

    @Nullable
    private static BindingStorage.BindingEntry findBinding(
            String filter, Object recipe, @Nullable Recipe<?> backingRecipe,
            @Nullable ModType recipeType) {
        var player = Minecraft.getInstance().player;
        if (player == null) return null;
        for (ItemStack stack : PlayerUtils.allCarriedStacks(player)) {
            BindingStorage.BindingEntry found = findBinding(
                    stack, filter, recipe, backingRecipe, recipeType);
            if (found != null) return found;
        }
        return null;
    }

    @Nullable
    private static BindingStorage.BindingEntry findBinding(
            ItemStack stack, String filter, Object recipe,
            @Nullable Recipe<?> backingRecipe, @Nullable ModType recipeType) {
        for (BindingStorage.BindingEntry entry : ClientBindingLookup.getBindings(stack)) {
            if (bindingMatchesFilter(entry, filter)
                    && bindingMatchesRecipe(entry, filter, recipe)
                    && bindingMatchesMachine(entry, recipe, backingRecipe, recipeType)) {
                return entry;
            }
        }
        return null;
    }

    private static boolean bindingMatchesMachine(
            BindingStorage.BindingEntry entry, Object recipe,
            @Nullable Recipe<?> backingRecipe, @Nullable ModType recipeType) {
        if (MachinePreferenceClient.isBlocked(entry)) return false;
        if (recipeType == null || recipeType == ModType.GENERIC) return true;
        Recipe<?> nativeRecipe = recipe instanceof Recipe<?> nativeEntry
                ? nativeEntry : backingRecipe;
        var level = Minecraft.getInstance().level;
        return nativeRecipe == null || AltarBindingRegistry.isRecipeBindingCompatible(
                nativeRecipe, recipeType, entry.blockKey(),
                level != null && level.dimension().location().equals(entry.dim()) ? level : null, entry.pos());
    }

    private static boolean bindingMatchesFilter(BindingStorage.BindingEntry entry, String filter) {
        String blockKey = entry.blockKey();
        if (blockKey == null) return false;
        if (GoetyBindingRules.isGoetyMachineFilter(filter)) {
            return GoetyBindingRules.matches(blockKey, entry.blockRegKey(), filter);
        }
        if (ManaPoolBindingFilters.matches(blockKey, filter)) return true;
        if (blockKey.contains(filter)) return true;
        if ("pmmo_salvage".equals(filter)) {
            ResourceLocation configured = PmmoSalvageAccess.salvageBlockId();
            return configured != null && configured.toString().equals(entry.blockRegKey());
        }
        int separator = blockKey.indexOf("||");
        if (separator < 0) return false;
        String prefix = blockKey.substring(0, separator);
        return switch (filter) {
            case "vanilla_furnace" -> "ironfurnaces_furnace".equals(prefix);
            case "vanilla_blast_furnace" -> "ironfurnaces_blast_furnace".equals(prefix);
            case "vanilla_smoker" -> "ironfurnaces_smoker".equals(prefix);
            default -> false;
        };
    }

    private static boolean bindingMatchesRecipe(BindingStorage.BindingEntry entry,
                                                 String filter, Object recipe) {
        if (!ModIds.ID_AVARITIA_CRAFTING.equals(filter) || !(recipe instanceof Recipe<?> nativeRecipe)) {
            return true;
        }
        int requiredTier = CraftingTableBatchDelegate
                .recipeTier(nativeRecipe);
        if (requiredTier <= 0) return true;
        String blockId = entry.blockRegKey();
        if (blockId == null || blockId.isBlank()) blockId = entry.blockKey();
        int machineTier = CraftingTableBatchDelegate
                .machineTier(ResourceLocation.tryParse(blockId));
        return machineTier <= 0 || machineTier == requiredTier;
    }

    private static Runnable createCraftAction(ResourceLocation recipeId, ResourceLocation dimension,
                                               BlockPos machinePos, String filter, ItemStack base,
                                               ItemStack targetOutput, @Nullable Recipe<?> nativeRecipe,
                                               EmiRecipe emiRecipe) {
        if ("generic".equals(filter)) {
            return () -> {
                if (PlanBackgroundClient.openExisting(recipeId, null, null)) return;
                long requestId = PlanningRequestIds.next();
                GenericCraftPacket packet = ClientPlanningPreferences.apply(
                        new GenericCraftPacket(
                                recipeId, true, Map.of(), null, null, 1, false,
                                null, null, requestId));
                PlanBackgroundClient.startPreview(requestId, packet.recipeId(), null, null);
                BatchCraftNetworkHandler.CHANNEL.sendToServer(
                        packet);
            };
        }
        if ("block.minecraft.anvil".equals(filter)) {
            return () -> openMachine(dimension, machinePos, recipeId, null);
        }
        ItemStack capturedBase = base.isEmpty() ? null : base.copy();
        ItemStack capturedOutput = targetOutput.isEmpty() ? null : targetOutput.copy();
        return () -> {
            ItemStack finalTargetOutput = capturedOutput;
            if (finalTargetOutput == null && nativeRecipe != null) {
                finalTargetOutput = focusedStructuredOutput(nativeRecipe, emiRecipe);
            }
            if (PlanBackgroundClient.openExisting(recipeId, capturedBase, finalTargetOutput)) return;
            long requestId = PlanningRequestIds.next();
            GenericCraftPacket packet = ClientPlanningPreferences.apply(
                    new GenericCraftPacket(
                            recipeId, true, Map.of(), dimension, machinePos, 1, false,
                            capturedBase, finalTargetOutput, requestId));
            PlanBackgroundClient.startPreview(requestId, packet.recipeId(), capturedBase, finalTargetOutput);
            BatchCraftNetworkHandler.CHANNEL.sendToServer(
                    packet);
        };
    }

    @Nullable
    private static ItemStack focusedStructuredOutput(Recipe<?> candidate, EmiRecipe emiRecipe) {
        var handler = ModRecipeHandlers.claimFor(candidate).winner();
        if (handler == null || !handler.hasStructuredOutputContract(candidate)
                || !handler.usesFrozenTerminalPrefix(candidate)) {
            return null;
        }
        try {
            if (!(Minecraft.getInstance().screen instanceof RecipeScreen screen)) {
                return null;
            }
            ItemStack fromResolve = matchingSingleOutput(RecipeScreen.resolve, emiRecipe, candidate, handler);
            if (!fromResolve.isEmpty()) return fromResolve;
            if (EmiSidebars.lookupHistory != null && !EmiSidebars.lookupHistory.isEmpty()) {
                EmiIngredient recent = EmiSidebars.lookupHistory.get(0);
                ItemStack fromHistory = matchingSingleOutput(recent, emiRecipe, candidate, handler);
                if (!fromHistory.isEmpty() && allDisplayedRecipesOutput(screen, recent)) {
                    return fromHistory;
                }
            }
        } catch (LinkageError | RuntimeException exception) {
            RsiCore.LOGGER.debug("[RSI-EMI] Failed to read focused structured output for {}", candidate.getId(), exception);
        }
        return null;
    }

    private static ItemStack matchingSingleOutput(
            @Nullable EmiIngredient focused, EmiRecipe emiRecipe,
            Recipe<?> candidate, ModRecipeHandler handler) {
        if (focused == null || focused.isEmpty()) return ItemStack.EMPTY;
        List<EmiStack> stacks = focused.getEmiStacks();
        if (stacks.size() != 1) return ItemStack.EMPTY;
        EmiStack focusedStack = stacks.get(0);
        ItemStack item = focusedStack.getItemStack();
        if (item.isEmpty()) return ItemStack.EMPTY;
        boolean inOutputs = emiRecipe.getOutputs().stream()
                .anyMatch(output -> output != null && output.isEqual(focusedStack));
        if (!inOutputs) return ItemStack.EMPTY;
        ItemStack single = item.copyWithCount(1);
        return handler.requiresTargetedProduction(candidate, single) ? single : ItemStack.EMPTY;
    }

    private static boolean allDisplayedRecipesOutput(RecipeScreen screen, EmiIngredient focused) {
        Field recipesField = findFieldUp(screen.getClass(), "recipes");
        Object raw = readField(screen, recipesField);
        if (!(raw instanceof Map<?, ?> map) || map.isEmpty()) return false;
        List<EmiStack> focusedStacks = focused.getEmiStacks();
        if (focusedStacks.size() != 1) return false;
        EmiStack target = focusedStacks.get(0);
        boolean sawRecipe = false;
        for (Object value : map.values()) {
            if (!(value instanceof List<?> list)) continue;
            for (Object entry : list) {
                if (!(entry instanceof EmiRecipe displayed)) continue;
                sawRecipe = true;
                boolean produces = displayed.getOutputs().stream()
                        .anyMatch(output -> output != null && output.isEqual(target));
                if (!produces) return false;
            }
        }
        return sawRecipe;
    }

    private static void openMachine(ResourceLocation dimension, BlockPos position,
                                    ResourceLocation recipeId, @Nullable ItemStack baseItem) {
        GuiNavStack.pushCurrent();
        NetworkHandler.CHANNEL.sendToServer(
                new OpenBoundMachineGuiPacket(dimension, position, recipeId.toString(), recipeId, baseItem));
    }

    private static boolean supportsGui(@Nullable String blockKey, @Nullable String blockRegistryKey) {
        if (blockKey == null || !BindingEventHandler.supportsGuiByBlockKey(blockKey)) return false;
        if (blockRegistryKey == null || blockRegistryKey.isBlank()) return true;
        ResourceLocation id = ResourceLocation.tryParse(blockRegistryKey);
        if (id == null) return true;
        var block = ForgeRegistries.BLOCKS.getValue(id);
        if (block == null) return true;
        var target = BindingEventHandler.CLASS_TARGET_MAP.get(block.getClass().getName());
        return target == null || target.supportsGui;
    }

    private static ItemStack smithingBase(EmiRecipe recipe, @Nullable ResourceLocation categoryId,
                                          ResourceLocation recipeId, String filter) {
        boolean smithing = "block.minecraft.smithing_table".equals(filter)
                || "hephaestus_forge".equals(filter);
        if (!smithing || !ModIds.FORBIDDEN_ARCANUS.equals(recipeId.getNamespace())) return ItemStack.EMPTY;
        int index = SMITHING.equals(categoryId) ? 1 : 0;
        return ingredientStack(recipe.getInputs(), index);
    }

    private static ItemStack adapterOutput(EmiRecipe recipe, Object source) {
        if (source instanceof IronSpellBooksRecipe iron) {
            return iron.getResultItem(Minecraft.getInstance().level.registryAccess());
        }
        if (!source.getClass().getName().startsWith("io.redspace.ironsspellbooks.jei.")
                || recipe.getOutputs().isEmpty()) return ItemStack.EMPTY;
        return recipe.getOutputs().get(0).getItemStack().copy();
    }

    private static ItemStack ingredientStack(List<EmiIngredient> ingredients, int index) {
        if (index < 0 || index >= ingredients.size()) return ItemStack.EMPTY;
        List<EmiStack> stacks = ingredients.get(index).getEmiStacks();
        if (stacks.isEmpty()) return ItemStack.EMPTY;
        return stacks.get(0).getItemStack().copy();
    }

    private static boolean isUnsupportedGoetyRitual(Object recipe) {
        if (!isGoetyRitual(recipe.getClass().getName())) return false;
        try {
            Method getRitual = GOETY_GET_RITUAL.get(recipe.getClass());
            if (getRitual == null) return true;
            Object ritual = getRitual.invoke(recipe);
            return GoetyRitualPolicy.classify(recipe, ritual) == GoetyRitualPolicy.Execution.UNSUPPORTED;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return true;
        }
    }

    private static boolean isGoetyRitual(String className) {
        return ModList.get().isLoaded(ModIds.GOETY)
                && "com.Polarice3.Goety.common.crafting.RitualRecipe".equals(className);
    }

    @Nullable
    private static String classifyYhkCooking(Object recipe) {
        if (!recipe.getClass().getName().startsWith("dev.xkmc.youkaishomecoming.content.pot.cooking.")) {
            return null;
        }
        try {
            Method getResult = YHK_GET_RESULT.get(recipe.getClass());
            ItemStack result = getResult == null ? ItemStack.EMPTY : (ItemStack) getResult.invoke(recipe);
            if (!result.isEmpty() && result.hasCraftingRemainingItem()) {
                ResourceLocation id = ForgeRegistries.ITEMS.getKey(result.getCraftingRemainingItem().getItem());
                if (id != null) {
                    return switch (id.getPath()) {
                        case "short_iron_pot" -> "youkaishomecoming_cooking_short";
                        case "stockpot" -> "youkaishomecoming_cooking_large";
                        default -> "youkaishomecoming_cooking_small";
                    };
                }
            }
        } catch (ReflectiveOperationException | RuntimeException exception) {
            RsiCore.LOGGER.debug("[RSI-EMI] Failed to classify YHK cooking recipe", exception);
        }
        return "youkaishomecoming_cooking_small";
    }

    @Nullable
    private static Object readField(Object target, @Nullable Field field) {
        if (field == null) return null;
        try {
            return field.get(target);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return null;
        }
    }

    @Nullable
    private static Field findFieldUp(Class<?> type, String name) {
        for (Class<?> scan = type; scan != null; scan = scan.getSuperclass()) {
            try {
                Field field = scan.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private static ClassValue<Method> noArgMethodCache(String name) {
        return new ClassValue<>() {
            @Override
            protected Method computeValue(Class<?> type) {
                try {
                    return type.getMethod(name);
                } catch (NoSuchMethodException ignored) {
                    return null;
                }
            }
        };
    }

    private record EmiFields(@Nullable Field recipe, @Nullable Field originalId, @Nullable Field category) {}

    private static boolean isJemiSyntheticId(ResourceLocation id) {
        return "emi".equals(id.getNamespace()) && id.getPath().startsWith("jei/");
    }

    private static ResourceLocation id(String namespace, String path) {
        return new ResourceLocation(namespace, path);
    }
}
