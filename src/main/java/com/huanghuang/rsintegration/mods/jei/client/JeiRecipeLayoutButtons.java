package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.feature.pattern.client.PatternRecipeButton;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.client.recipe.screen.AltarCraftButtons;
import com.huanghuang.rsintegration.client.recipe.screen.AltarCraftButtons.ButtonBounds;
import com.huanghuang.rsintegration.client.recipe.screen.RecipeTargetPicker;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.availability.RecipeAvailabilityKey;
import com.huanghuang.rsintegration.crafting.external.ExternalIntegrationRuntime;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionSnapshot;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.machine.client.BindingBackendResolver;
import com.huanghuang.rsintegration.mods.goety.GoetyRitualPolicy;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronAlchemistJeiBridge;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe;
import com.huanghuang.rsintegration.mods.jei.support.LongTravailCrownRecipeIdResolver;
import com.huanghuang.rsintegration.mods.lychee.LycheeBlockInteractingRecipeHandler;
import com.huanghuang.rsintegration.mods.lychee.LycheeVirtualRecipeHandler;
import com.huanghuang.rsintegration.mods.malum.MalumVoidFavorVirtualRecipeHandler;
import com.huanghuang.rsintegration.mods.wizardsreborn.WRAlchemyRecipeHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.recipe.viewer.RecipeCraftTooltip;
import com.huanghuang.rsintegration.recipe.viewer.RecipeIdNormalizer;
import com.huanghuang.rsintegration.recipe.viewer.WishingFountainRecipeIdResolver;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.SharedText;

import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.ModList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 协调单个 JEI 布局实例的按钮状态和刷新时机。 */
@OnlyIn(Dist.CLIENT)
public final class JeiRecipeLayoutButtons {
    private final List<Integer> layoutIndices = new ArrayList<>();
    private final List<ButtonBounds> positions = new ArrayList<>();

    private final List<ResourceLocation> recipeIds = new ArrayList<>();
    private final Map<Integer, RecipeAvailabilityKey> availabilityKeys = new HashMap<>();
    private final List<Boolean> hasMachineGui = new ArrayList<>();

    public void onLayoutsSetHead(List<?> layouts) {
        if (layouts != null && !layouts.isEmpty()) {
            RsiCore.debug("[RSI-JEI-DIAG] setRecipeLayoutsWithButtons invoked: layouts={} firstClass={}",
                    layouts.size(), layouts.get(0).getClass().getName());
        }
        if (layouts == null || layouts.isEmpty()) {
            RsiCore.LOGGER.trace("[RSI-JEI-Mixin] setRecipeLayoutsWithButtons HEAD: EMPTY list");
        } else {
            try {
                String catUid = JeiRecipeLayoutAccess.getRecipeLayout(layouts.get(0)).getRecipeCategory()
                        .getRecipeType().getUid().toString();
                RsiCore.LOGGER.trace("[RSI-JEI-Mixin] setRecipeLayoutsWithButtons HEAD: {} recipes, uid={}",
                        layouts.size(), catUid);
            } catch (Exception e) {
                RsiCore.LOGGER.trace("[RSI-JEI-Mixin] setRecipeLayoutsWithButtons HEAD: {} recipes, uid=?",
                        layouts.size(), e);
            }
        }
    }

    public void onLayoutsSet(List<?> layouts) {
        AltarCraftButtons.clear();
        layoutIndices.clear();
        positions.clear();
        recipeIds.clear();
        availabilityKeys.clear();
        hasMachineGui.clear();

        if (!RSIntegrationConfig.ENABLE_JEI.get()) return;

        var player = Minecraft.getInstance().player;
        if (player == null) return;  // Unlikely but possible during screen transitions

        int totalRecipes = 0;
        int buttonsAdded = 0;
        int skippedNoRecipe = 0;
        int skippedNoFilter = 0;
        int skippedNoRecipeId = 0;
        int skippedNoBinding = 0;
        int faSeen = 0;
        int faNoRecipe = 0;
        int faNoFilter = 0;
        int faNoRecipeId = 0;
        int faNoBinding = 0;
        String categoryUid = "unknown";
        if (!layouts.isEmpty()) {
            try {
                categoryUid = JeiRecipeLayoutAccess.safeCategoryUid(
                        JeiRecipeLayoutAccess.getRecipeLayout(
                                layouts.get(0)));
            } catch (RuntimeException ignored) {
                categoryUid = "unknown";
            }
        }

        for (int i = 0; i < layouts.size(); i++) {
            Object layout = layouts.get(i);
            IRecipeLayoutDrawable<?> recipeLayout = JeiRecipeLayoutAccess.getRecipeLayout(layout);
            if (recipeLayout == null) {
                skippedNoRecipe++;
                continue;
            }
            Object recipe = JeiRecipeLayoutAccess.getRecipeFromLayout(recipeLayout);
            if (recipe == null) {
                try {
                    String catUid = recipeLayout.getRecipeCategory().getRecipeType().getUid().toString();
                    if (catUid.startsWith(ModIds.FORBIDDEN_ARCANUS)) {
                        faNoRecipe++;
                        RsiCore.LOGGER.warn("[RSI-JEI-Mixin] FA category {} returned null recipe from getRecipe()", catUid);
                    }
                } catch (Exception e) { RsiCore.LOGGER.debug("[RSI-JEI-Mixin] category uid check failed", e); }
                skippedNoRecipe++; continue;
            }

            if (recipe instanceof QuestSubmissionSnapshot quest) {
                ResourceLocation questRecipeId =
                        QuestSubmissionTargetIds
                                .of(quest.questId());
                Runnable handler = JeiRecipeButtonActions.submitQuest(quest);
                layoutIndices.add(i);
                positions.add(new ButtonBounds(0, 0, 10, 10));
                recipeIds.add(questRecipeId);
                AltarCraftButtons.add(0, 0, 10, 10, handler,
                        SharedText.CRAFT_AND_SUBMIT_QUEST.text(), questRecipeId,
                        player.level().dimension().location(), player.blockPosition(), null);
                hasMachineGui.add(false);
                buttonsAdded++;
                totalRecipes++;
                continue;
            }

            ItemStack resolverDisplayed =
                    JeiRecipeLayoutAccess.extractResolverDisplayedInput(recipeLayout);
            Recipe<?> apiRecipe =
                    ExternalIntegrationRuntime.resolveJeiRecipe(
                            recipe,
                            resolverDisplayed,
                            player.level().registryAccess()
                    );
            if (apiRecipe != null) {
                recipe = apiRecipe;
            } else if (IronAlchemistJeiBridge.isNativeRecipe(recipe)) {
                ItemStack ironDisplayed = recipeLayout.getRecipeSlotsView()
                        .findSlotByName("itemIn")
                        .flatMap(IRecipeSlotView::getDisplayedItemStack)
                        .orElse(resolverDisplayed);
                recipe = IronAlchemistJeiBridge.resolve(
                        recipe, ironDisplayed, player.level());
                if (recipe == null) {
                    skippedNoRecipe++;
                    continue;
                }
            }
            String recipeClassName = recipe.getClass().getName();
            if (WishingFountainRecipeIdResolver.isWrapper(recipe)
                    && WishingFountainRecipeIdResolver.resolve(recipe) == null) {
                continue;
            }
            if (recipeClassName.equals("snownee.lychee.item_inside.ItemInsideRecipe")
                    && !LycheeVirtualRecipeHandler
                    .isSupported(recipe)) {
                RsiCore.LOGGER.warn("[RSI-JEI-Mixin] Lychee recipe rejected: id={} reason={}",
                        JeiRecipeIdentity.getRecipeIdSafe(recipe),
                        LycheeVirtualRecipeHandler
                                .unsupportedReason(recipe));
                skippedNoRecipe++;
                continue;
            }
            if (recipeClassName.equals("snownee.lychee.interaction.BlockInteractingRecipe")
                    && !LycheeBlockInteractingRecipeHandler
                    .isSupported(recipe)) {
                RsiCore.LOGGER.debug(
                        "[RSI-JEI-Mixin] Lychee block interaction rejected: id={} reason={}",
                        JeiRecipeIdentity.getRecipeIdSafe(recipe),
                        LycheeBlockInteractingRecipeHandler
                                .unsupportedReason(recipe));
                skippedNoRecipe++;
                continue;
            }
            if (recipeClassName.equals("com.sammy.malum.common.recipe.FavorOfTheVoidRecipe")
                    && !MalumVoidFavorVirtualRecipeHandler.isSupported(recipe)) {
                skippedNoRecipe++;
                continue;
            }
            boolean isFa = recipeClassName.startsWith("com.stal111.forbidden_arcanus");
            boolean isFaOrTlm = isFa
                    || recipeClassName.startsWith("com.github.tartaricacid.touhoulittlemaid.");
            if (isFa) {
                faSeen++;
                RsiCore.LOGGER.debug("[RSI-JEI-Mixin] FA recipe detected: class={}, uid={}",
                        recipeClassName, JeiRecipeLayoutAccess.safeCategoryUid(recipeLayout));
            }

            String filter = JeiRecipeMachineBinding.getBindingFilter(recipe, recipeLayout);
            boolean isGeneric = false;
            if (filter == null) {
                // Keep the generic crafting button visible without RS. The
                // storage backend determines whether clicking it can execute;
                // RS availability must not suppress the JEI affordance.
                if (recipe instanceof CraftingRecipe) {
                    filter = "generic";
                    isGeneric = true;
                } else {
                    if (isFa) faNoFilter++;
                    if (isFaOrTlm) {
                        RsiCore.LOGGER.warn("[RSI-JEI-Mixin] FA/TLM recipe '{}' (class={}) got null filter — skipped",
                                JeiRecipeIdentity.getRecipeIdSafe(recipe), recipeClassName);
                    }
                    skippedNoFilter++;
                    continue;
                }
            }

            totalRecipes++;

            ItemStack ironSpellBooksTarget = null;
            ResourceLocation recipeId;
            if (JeiRecipeIdentity.isIronSpellBooksJeiRecipe(recipeClassName)) {
                ironSpellBooksTarget = JeiRecipeLayoutAccess.extractOutputStack(recipeLayout);
                recipeId = JeiRecipeIdentity.ironSpellBooksRecipeId(recipeClassName, ironSpellBooksTarget);
            } else {
                recipeId = JeiRecipeIdentity.getRecipeId(recipe);
            }
            if (!RecipeIdNormalizer.canRequestJeiRecipe(recipeId)) {
                if (isFa) faNoRecipeId++;
                if (isFaOrTlm) {
                    RsiCore.LOGGER.warn("[RSI-JEI-Mixin] FA/TLM recipe class={} unusable recipe ID={} — skipped",
                            recipeClassName, recipeId);
                }
                skippedNoRecipeId++;
                continue;
            }
            boolean longTravailCrown = LongTravailCrownRecipeIdResolver.isDisplay(recipe, recipeId);
            Recipe<?> selectable = recipe instanceof Recipe<?> nativeRecipe
                    ? RecipeTargetPicker.selectableRecipe(nativeRecipe, recipeId, player.level().getRecipeManager()) : null;
            boolean selectableSmithing = selectable instanceof SmithingRecipe;
            if (selectableSmithing) filter = "block.minecraft.smithing_table";
            ModType recipeModType = selectableSmithing ? ModType.byId("smithing") : JeiRecipeMachineBinding.computeModType(recipe);
            boolean isVirtual = recipeModType != null && recipeModType.isVirtual();
            ResourceLocation externalProcessId =
                    recipe instanceof Recipe<?> nativeRecipe
                            && player.level() != null
                            ? ExternalIntegrationRuntime.recipeProcessId(
                            nativeRecipe,
                            player.level().registryAccess())
                            : null;

            // Keep manual-confirmation rituals visible in JEI. Their handler
            // prepares the altar and returns the activation item to the player.
            // Only explicitly unsupported variants (currently teleport) are hidden.
            if (JeiRecipeMachineBinding.isGoetyRitual(recipe)
                    && JeiRecipeMachineBinding.goetyExecution(recipe) == GoetyRitualPolicy.Execution.UNSUPPORTED) {
                RsiCore.LOGGER.debug(
                        "[RSI-JEI-Mixin] Goety ritual hidden by policy: id={} category={} class={}",
                        recipeId, JeiRecipeLayoutAccess.safeCategoryUid(recipeLayout), recipeClassName);
                continue;
            }

            ResourceLocation bindingDim;
            BlockPos machinePos;
            BindingStorage.BindingEntry binding = null;
            if (isGeneric || isVirtual) {
                bindingDim = player.level().dimension().location();
                machinePos = player.blockPosition();
            } else {
                ModType bindingType = ModType.findById(filter);
                if (bindingType == null || bindingType == ModType.GENERIC) {
                    bindingType = recipeModType;
                }
                ModType recipeMachineType =
                        recipeModType != null
                                && recipeModType != ModType.GENERIC
                                ? recipeModType : bindingType;
                binding = JeiRecipeMachineBinding.findBinding(
                        filter, selectableSmithing ? selectable : recipe, recipeMachineType,
                        externalProcessId);
                if (binding == null) {
                    var pattern = selectable == null ? PatternRecipeButton.candidate(recipe, recipeId) : null;
                    if (pattern != null) {
                        layoutIndices.add(i);
                        positions.add(new ButtonBounds(0, 0, 10, 10));
                        recipeIds.add(recipeId);
                        AltarCraftButtons.addConditional(recipeId, pattern::preview, pattern.tooltip(), pattern::visible);
                        hasMachineGui.add(false);
                        buttonsAdded++;
                        continue;
                    }
                    if (isFa) faNoBinding++;
                    if (isFaOrTlm) {
                        RsiCore.LOGGER.warn("[RSI-JEI-Mixin] FA/TLM recipe {} (filter={}) findBinding returned null — no bound item in inventory?",
                                recipeId, filter);
                    }
                    skippedNoBinding++;
                    continue;
                }
                bindingDim = binding.dim();
                machinePos = binding.pos();
            }

            // 禁忌魔法的旧界面入口仍需携带底材。
            ItemStack faSmithingBase = null;
            boolean isSmithingFilter = filter.equals("block.minecraft.smithing_table");
            boolean isForgeFilter = filter.equals("hephaestus_forge");
            boolean faSmithing = (isSmithingFilter || isForgeFilter) && (isFa
                    || recipeId.getNamespace().equals(ModIds.FORBIDDEN_ARCANUS));
            if (faSmithing && selectable == null) {
                faSmithingBase = JeiRecipeLayoutAccess.extractFaSmithingBaseItem(recipeLayout);
                RsiCore.LOGGER.debug("[RSI-JEI-Mixin] FA smithing base extraction: result={} isFa={} class={}",
                        faSmithingBase != null ? faSmithingBase.getHoverName().getString() : "null",
                        isFa, recipeClassName);
            } else if (isSmithingFilter && !faSmithing) {
                RsiCore.LOGGER.debug("[RSI-JEI-Mixin] Non-FA smithing filter matched, class={}", recipeClassName);
            }
            ItemStack concreteTargetOutput = recipe instanceof IronSpellBooksRecipe ironRecipe
                    ? ironRecipe.getResultItem(player.level().registryAccess()) : ironSpellBooksTarget;
            if (ironSpellBooksTarget != null && !ironSpellBooksTarget.isEmpty()) {
                RsiCore.LOGGER.debug(
                        "[RSI-JEI-Mixin] Iron's Spell Books output capture: recipeId={} output={}",
                        recipeId, ironSpellBooksTarget.getHoverName().getString());
            } else if (recipe instanceof Recipe<?> alchemyRecipe
                    && new WRAlchemyRecipeHandler().canHandle(alchemyRecipe)) {
                concreteTargetOutput = new WRAlchemyRecipeHandler()
                        .getResultItem(alchemyRecipe, player.level().registryAccess());
            }
            Runnable handler;
            if (longTravailCrown) {
                handler = JeiRecipeButtonActions.createLongTravailCrownHandler((CraftingRecipe) recipe,
                        recipeLayout, recipeId, bindingDim, machinePos, filter);
            } else if (selectable != null) {
                handler = JeiRecipeButtonActions.selectable(selectable, recipeId,
                        bindingDim, machinePos, filter, recipeLayout);
            } else {
                handler = JeiRecipeButtonActions.createHandler(recipe, recipeId, bindingDim, machinePos, filter,
                        faSmithingBase, concreteTargetOutput);
            }
            if (handler == null) continue;

            ModType filteredType = ModType.findById(filter);
            ModType modType = recipeModType != null
                    && recipeModType != ModType.GENERIC
                    ? recipeModType
                    : filteredType;

            Component tooltip = RecipeCraftTooltip.resolve(filter, recipeModType, binding);

            layoutIndices.add(i);
            positions.add(new ButtonBounds(0, 0, 10, 10));

            recipeIds.add(recipeId);
            if (!longTravailCrown && selectable == null) {
                availabilityKeys.put(positions.size() - 1,
                        RecipeAvailabilityKey.of(recipeId, bindingDim, machinePos,
                                faSmithingBase, concreteTargetOutput));
            }
            AltarCraftButtons.add(0, 0, 10, 10, handler, tooltip, recipeId,
                    bindingDim, machinePos, modType);

            // Register machine GUI button for non-generic (bound) recipes
            // when the bound machine supports remote GUI.
            if (binding != null && bindingDim != null && machinePos != null
                    && modType != null
                    && (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                        || BindingBackendResolver.isBeyondDimensionsBinding(bindingDim, machinePos))
                    && JeiRecipeMachineBinding.supportsGuiWithRegCheck(binding.blockKey(), binding.blockRegKey())) {
                AltarCraftButtons.addMachineGui(0, 0, 10, 10,
                        JeiRecipeButtonActions.openMachine(bindingDim, machinePos, recipeId, faSmithingBase));
                hasMachineGui.add(true);
            } else {
                hasMachineGui.add(false);
            }

            buttonsAdded++;

        }

        refreshButtonPositions(layouts);
        RsiCore.debug("[RSI-JEI-DIAG] Layouts processed: category={} layouts={} totalRecipes={} buttonsAdded={} positions={} "
                        + "skipped(filter={} recipeId={} binding={} noRecipe={})",
                categoryUid,
                layouts.size(),
                totalRecipes, buttonsAdded, positions.size(),
                skippedNoFilter, skippedNoRecipeId, skippedNoBinding, skippedNoRecipe);
        RsiCore.LOGGER.trace("[RSI-JEI-Mixin] Layouts processed: totalRecipes={} buttonsAdded={} "
                        + "skipped(filter={} recipeId={} binding={} noRecipe={}) "
                        + "| FA: seen={} noRecipe={} noFilter={} noRecipeId={} noBinding={}",
                totalRecipes, buttonsAdded,
                skippedNoFilter, skippedNoRecipeId, skippedNoBinding, skippedNoRecipe,
                faSeen, faNoRecipe, faNoFilter, faNoRecipeId, faNoBinding);
    }

    private void refreshLongTravailAvailability(List<?> layouts, int index) {
        if (index >= recipeIds.size()) return;
        ResourceLocation displayId = recipeIds.get(index);
        if (!LongTravailCrownRecipeIdResolver.isDisplayId(displayId)) {
            // 非合并展示的按钮无需逐帧重算。
            return;
        }
        availabilityKeys.remove(index);
        AltarCraftButtons.setRecipeId(index, displayId);
        if (index >= layoutIndices.size()) return;
        int layoutIndex = layoutIndices.get(index);
        if (layoutIndex >= layouts.size()) return;
        IRecipeLayoutDrawable<?> layout = JeiRecipeLayoutAccess.getRecipeLayout(
                layouts.get(layoutIndex));
        if (layout == null || !(JeiRecipeLayoutAccess.getRecipeFromLayout(layout) instanceof CraftingRecipe recipe)) return;
        ResourceLocation selected = LongTravailCrownRecipeIdResolver.resolve(recipe, layout);
        var level = Minecraft.getInstance().level;
        if (selected == null || level == null
                || level.getRecipeManager().byKey(selected).isEmpty()) return;
        var button = AltarCraftButtons.getButtonData(index);
        if (button == null || button.dim() == null || button.machinePos() == null) return;
        AltarCraftButtons.setRecipeId(index, selected);
        availabilityKeys.put(index, RecipeAvailabilityKey.of(
                selected, button.dim(), button.machinePos(), null, null));
    }

    public void refreshButtonPositions(List<?> layouts) {
        JeiRecipeButtonLayout.refreshButtonPositions(layouts, layoutIndices, positions, hasMachineGui);
    }

    public void drawButtons(List<?> layouts, GuiGraphics graphics, int mouseX, int mouseY) {
        // JEI 调整尺寸或切换分类后，绘制前按当前配方区域刷新按钮。
        refreshButtonPositions(layouts);
        JeiRecipeButtonRenderer.drawButtons(graphics, mouseX, mouseY, positions,
                availabilityKeys, index -> refreshLongTravailAvailability(layouts, index));
    }
}
