package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.client.input.GuiNavStack;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.client.recipe.RecipeTargetPicker;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.batch.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.plan.client.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.plan.client.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.planning.PlanningRequestIds;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionRequestPacket;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionSnapshot;
import com.huanghuang.rsintegration.mods.jei.LongTravailCrownRecipeIdResolver;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.ModIds;

import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import java.util.Map;
import javax.annotation.Nullable;

/** 构造合成预览、任务提交和远程机器界面的点击动作。 */
final class JeiRecipeButtonActions {
    private JeiRecipeButtonActions() {}

    static Runnable createLongTravailCrownHandler(
            CraftingRecipe display, IRecipeLayoutDrawable<?> layout,
            ResourceLocation displayId, ResourceLocation dim,
            BlockPos machinePos, String filter) {
        return () -> {
            ResourceLocation selected = LongTravailCrownRecipeIdResolver.resolve(display, layout);
            var player = Minecraft.getInstance().player;
            var level = Minecraft.getInstance().level;
            if (selected == null || level == null
                    || level.getRecipeManager().byKey(selected).isEmpty()) {
                if (player != null) {
                    player.sendSystemMessage(Component.translatable(
                            "rsi.generic.error.recipe_not_found",
                            selected == null ? displayId.toString() : selected.toString()));
                }
                return;
            }
            Runnable realHandler = createHandler(display, selected, dim, machinePos,
                    filter, null, null);
            if (realHandler != null) realHandler.run();
        };
    }

    static Runnable createHandler(Object recipe, ResourceLocation recipeId,
                                           ResourceLocation dim, BlockPos machinePos, String filter,
                                           @Nullable ItemStack faSmithingBase,
                                           @Nullable ItemStack targetOutput) {
        if (filter.equals("generic")) {
            return () -> {
                if (PlanBackgroundClient.openExisting(recipeId, null, null)) return;
                GenericCraftPacket pkt;
                long requestId = PlanningRequestIds.next();
                try {
                    pkt = new GenericCraftPacket(recipeId, true, Map.of(),
                            null, null, 1, false, null, null, requestId);
                } catch (Exception e) {
                    RSIntegrationMod.LOGGER.error("[RSI-JEI] Failed to create GenericCraftPacket (generic): recipeId={}", recipeId, e);
                    return;
                }
                pkt = ClientPlanningPreferences.apply(pkt);
                RSIntegrationMod.LOGGER.debug(
                        "[RSI-JEI] Sending GenericCraftPacket (generic): recipeId={}", pkt.recipeId());
                PlanBackgroundClient.startPreview(requestId, pkt.recipeId(), null, null);
                BatchCraftNetworkHandler.CHANNEL.sendToServer(pkt);
            };
        }
        // Anvil recipes can't be auto-crafted (no persistent inventory, XP cost).
        // Open the remote anvil GUI directly instead of building a plan.
        if (filter.equals("block.minecraft.anvil")) {
            ResourceLocation anvilDim = dim;
            BlockPos anvilPos = machinePos;
            ResourceLocation anvilRecipeId = recipeId;
            return () -> {
                GuiNavStack.pushCurrent();
                NetworkHandler.CHANNEL.sendToServer(
                        new OpenBoundMachineGuiPacket(anvilDim, anvilPos,
                                anvilRecipeId.toString(), anvilRecipeId));
            };
        }
        // All mod recipes (including Aether) route through the plan-preview flow.
        // GenericCraftPacket now falls back to FARegistries.RITUAL when a recipe
        // is not found in RecipeManager, so FA rituals show the plan tree too.
        // FA smithing base item: prefer JEI visual-slot extraction (handles both
        // hephaestus_smithing and vanilla smithing layouts); fall back to
        // getIngredients() for synthetic SmithingTransformRecipe objects.
        ItemStack capturedBase = faSmithingBase;
        if (capturedBase == null
                && recipe instanceof Recipe<?> r
                && recipeId.getNamespace().equals(ModIds.FORBIDDEN_ARCANUS)
                && r.getIngredients().size() >= 3) {
            Ingredient baseIng = r.getIngredients().get(1);
            if (!baseIng.isEmpty()) {
                ItemStack[] stacks = baseIng.getItems();
                if (stacks.length > 0 && !stacks[0].isEmpty()) capturedBase = stacks[0].copy();
            }
        }
        final ItemStack finalCapturedBase = capturedBase;
        return () -> {
            ItemStack finalTargetOutput = targetOutput;
            if (finalTargetOutput == null && recipe instanceof Recipe<?> candidate) {
                var handler = ModRecipeHandlers.claimFor(candidate).winner();
                if (handler != null && handler.hasStructuredOutputContract(candidate)
                        && handler.usesFrozenTerminalPrefix(candidate)) {
                    finalTargetOutput = RecipeBrowserBridge.focusedJeiOutput(
                            stack -> handler.requiresTargetedProduction(candidate, stack)).orElse(null);
                }
            }
            if (PlanBackgroundClient.openExisting(recipeId, finalCapturedBase, finalTargetOutput)) return;
            GenericCraftPacket pkt;
            long requestId = PlanningRequestIds.next();
            try {
                pkt = new GenericCraftPacket(recipeId, true, Map.of(), dim,
                        machinePos, 1, false, finalCapturedBase, finalTargetOutput, requestId);
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.error("[RSI-JEI] Failed to create GenericCraftPacket: recipeId={} dim={} pos={}", recipeId, dim, machinePos, e);
                return;
            }
            pkt = ClientPlanningPreferences.apply(pkt);
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-JEI] Sending GenericCraftPacket: recipeId={} dim={} pos={} baseItem={} targetOutput={}",
                    pkt.recipeId(), dim, machinePos,
                    finalCapturedBase != null ? finalCapturedBase.getHoverName().getString() : "null",
                    finalTargetOutput != null ? finalTargetOutput.getHoverName().getString() : "null");
            PlanBackgroundClient.startPreview(requestId, pkt.recipeId(), finalCapturedBase, finalTargetOutput);
            BatchCraftNetworkHandler.CHANNEL.sendToServer(pkt);
        };
    }

    static Runnable selectable(Recipe<?> recipe, ResourceLocation recipeId, ResourceLocation dim,
                               BlockPos machinePos, String filter, IRecipeLayoutDrawable<?> layout) {
        return RecipeTargetPicker.preview(recipe, recipeId,
                "generic".equals(filter) ? null : dim,
                "generic".equals(filter) ? null : machinePos,
                () -> layout.getRecipeSlotsView().getSlotViews(RecipeIngredientRole.OUTPUT).stream()
                        .flatMap(slot -> slot.getItemStacks()).toList(),
                () -> RecipeBrowserBridge.focusedJeiOutput(stack -> true).orElse(ItemStack.EMPTY));
    }

    static Runnable openMachine(ResourceLocation dim, BlockPos pos, ResourceLocation recipeId,
                                @Nullable ItemStack base) {
        return () -> {
            GuiNavStack.pushCurrent();
            NetworkHandler.CHANNEL.sendToServer(
                    new OpenBoundMachineGuiPacket(dim, pos, recipeId.toString(), recipeId, base));
        };
    }

    static Runnable submitQuest(QuestSubmissionSnapshot quest) {
        return () -> BatchCraftNetworkHandler.CHANNEL.sendToServer(
                new QuestSubmissionRequestPacket(quest.questId()));
    }
}
