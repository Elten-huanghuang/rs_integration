package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.client.recipe.FluidContainerClientCatalog;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidSupport;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.SharedText;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.forge.ForgeEmiStack;
import dev.emi.emi.api.recipe.BasicEmiRecipe;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.render.EmiRenderable;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.widget.WidgetHolder;
import dev.emi.emi.runtime.EmiReloadManager;
import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;

/** 纯 EMI（未安装 JEI）模式下的自定义配方页：流体容器互转、Iron's Spellbooks 炼金釜与 FTB 任务提交。 */
public final class EmiCustomCategories {
    static final ResourceLocation FLUID_CONTAINER_ID =
            new ResourceLocation(RsiCore.MOD_ID, "fluid_container");
    static final ResourceLocation ALCHEMIST_CAULDRON_ID =
            new ResourceLocation(RsiCore.MOD_ID, "alchemist_cauldron");

    private static volatile EmiCatalogSession session = new EmiCatalogSession();

    private EmiCustomCategories() {}

    static void register(EmiRegistry registry) {
        if (ModList.get().isLoaded(ModIds.JEI)) return;
        EmiCatalogSession current = session;
        EmiRecipeCategory fluid = namedCategory(FLUID_CONTAINER_ID, EmiStack.of(Items.BUCKET),
                SharedText.machineTypeKey(ModType.FLUID_CONTAINER.id()));
        registry.addCategory(fluid);
        EmiRecipeCategory quests = ModList.get().isLoaded(ModIds.FTB_QUESTS)
                ? registerQuestCategory(registry) : null;
        registry.addDeferredRecipes(consumer -> {
            var snapshot = current.forIndexing();
            for (var recipe : snapshot.fluids()) consumer.accept(new FluidContainerEmiRecipe(fluid, recipe));
            if (quests != null) {
                for (var quest : snapshot.quests()) {
                    consumer.accept(new EmiFtbQuestSupport.FtbQuestEmiRecipe(quests, quest));
                }
            }
        });
        if (RSIntegrationConfig.ENABLE_IRONS_SPELLBOOKS.get()
                && ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)) {
            registerAlchemistCauldron(registry);
        }
        if (RSIntegrationConfig.ENABLE_THAUMCRAFT.get()
                && ModList.get().isLoaded(ModIds.THAUMCRAFT)) {
            registerThaumcraftStandalone(registry);
        }
    }

    private static void registerThaumcraftStandalone(EmiRegistry registry) {
        try {
            Class<?> support = Class.forName(
                    "com.huanghuang.rsintegration.mods.thaumcraft.client.TcEmiSupport");
            support.getMethod("register", EmiRegistry.class).invoke(null, registry);
        } catch (ReflectiveOperationException | LinkageError exception) {
            RsiCore.LOGGER.debug("[RSI-EMI] Thaumcraft standalone EMI support unavailable", exception);
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        var current = session;
        var quests = current.latest().quests();
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) quests = EmiFtbQuestSupport.update(quests);
        current.publish(FluidContainerClientCatalog.requestRecipes(mc.level), quests);
        if (current.needsReload(EmiReloadManager.isLoaded())) EmiReloadManager.reload();
    }

    public static void clearSessionState() {
        session = new EmiCatalogSession();
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) EmiFtbQuestSupport.resetSession();
    }

    public static boolean openSubmission(long questId, long taskId) {
        var snapshot = session.submission(questId, taskId);
        return snapshot != null && EmiFtbQuestSupport.openSubmission(snapshot);
    }

    private static EmiRecipeCategory registerQuestCategory(EmiRegistry registry) {
        Item book = BuiltInRegistries.ITEM.get(new ResourceLocation("ftbquests", "book"));
        EmiRecipeCategory category = namedCategory(
                EmiFtbQuestSupport.CATEGORY_ID,
                EmiStack.of(book == Items.AIR ? Items.BOOK : book),
                "rsi.jei.ftb_quest_submission");
        registry.addCategory(category);
        return category;
    }

    private static EmiRecipeCategory namedCategory(ResourceLocation id, EmiRenderable icon, String translationKey) {
        return new EmiRecipeCategory(id, icon) {
            @Override
            public Component getName() {
                return Component.translatable(translationKey);
            }
        };
    }

    private static void registerAlchemistCauldron(EmiRegistry registry) {
        Item cauldronItem = ForgeRegistries.ITEMS.getValue(
                new ResourceLocation("irons_spellbooks", "alchemist_cauldron"));
        ItemStack iconStack = cauldronItem == null || cauldronItem == Items.AIR
                ? new ItemStack(Items.CAULDRON) : new ItemStack(cauldronItem);
        EmiRecipeCategory category = namedCategory(
                ALCHEMIST_CAULDRON_ID, EmiStack.of(iconStack),
                "gui.rs_integration.jei.irons_spellbooks_alchemist_cauldron");
        registry.addCategory(category);
        registry.addWorkstation(category, EmiStack.of(iconStack));
        registry.addDeferredRecipes(consumer -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) return;
            for (IronSpellBooksRecipe recipe : IronSpellBooksRecipeCatalog.allRecipes(mc.level)) {
                if (recipe.machine() == IronSpellBooksRecipe.Machine.ALCHEMIST_CAULDRON) {
                    consumer.accept(new AlchemistCauldronEmiRecipe(category, recipe));
                }
            }
        });
    }

    static final class FluidContainerEmiRecipe extends BasicEmiRecipe implements EmiBackedRecipe {
        private final FluidContainerRecipe recipe;
        private final EmiStack emptyContainer;
        private final EmiStack filledContainer;
        private final EmiStack fluid;

        FluidContainerEmiRecipe(EmiRecipeCategory category, FluidContainerRecipe recipe) {
            super(category, recipe.getId(), 150, 40);
            this.recipe = recipe;
            this.emptyContainer = EmiStack.of(recipe.emptyContainer());
            this.filledContainer = EmiStack.of(recipe.filledContainer());
            this.fluid = ForgeEmiStack.of(recipe.fluid());
            if (recipe.filling()) {
                this.inputs.add(emptyContainer);
                this.inputs.add(fluid);
                this.outputs.add(filledContainer);
            } else {
                this.inputs.add(filledContainer);
                this.outputs.add(fluid);
                this.outputs.add(emptyContainer);
            }
        }

        @Override
        public Object rsi$sourceRecipe() {
            return recipe;
        }

        @Override
        public void addWidgets(WidgetHolder widgets) {
            int amount = Math.max(1, recipe.fluid().getAmount());
            if (recipe.filling()) {
                widgets.addSlot(emptyContainer, 8, 10);
                widgets.addTank(fluid, 36, 10, 18, 18, amount);
                widgets.addSlot(filledContainer, 118, 10).recipeContext(this);
            } else {
                widgets.addSlot(filledContainer, 8, 10);
                widgets.addTank(fluid, 90, 10, 18, 18, amount).recipeContext(this);
                widgets.addSlot(emptyContainer, 118, 10).recipeContext(this);
            }
            widgets.addText(Component.literal("->"), 65, 14, 0x404040, false);
        }
    }

    static final class AlchemistCauldronEmiRecipe extends BasicEmiRecipe implements EmiBackedRecipe {
        private final IronSpellBooksRecipe recipe;
        private final List<EmiIngredient> visualInputs = new ArrayList<>();
        private final List<EmiStack> visualOutputs = new ArrayList<>();
        private final List<Integer> inputFluidCapacities = new ArrayList<>();
        private final List<Integer> outputFluidCapacities = new ArrayList<>();

        AlchemistCauldronEmiRecipe(EmiRecipeCategory category, IronSpellBooksRecipe recipe) {
            super(category, recipe.getId(), 150, 78);
            this.recipe = recipe;
            var rawInputs = recipe.inputs();
            for (int i = 0; i < rawInputs.size(); i++) {
                ItemStack input = rawInputs.get(i);
                if (FluidTokenItem.isToken(input)) {
                    FluidStack fluid = FluidTokenItem.fluid(input);
                    EmiStack fluidStack = ForgeEmiStack.of(fluid);
                    visualInputs.add(fluidStack);
                    inputFluidCapacities.add(Math.max(1, input.getCount()));
                    this.inputs.add(fluidStack);
                } else {
                    EmiIngredient ingredient = EmiIngredient.of(recipe.inputIngredients().get(i), input.getCount());
                    visualInputs.add(ingredient);
                    inputFluidCapacities.add(0);
                    this.inputs.add(ingredient);
                }
            }
            if (recipe.isScrollRecycling()) {
                FluidStack water = new FluidStack(Fluids.WATER, InkFluidSupport.BOTTLE_AMOUNT);
                EmiStack waterStack = ForgeEmiStack.of(water);
                visualInputs.add(waterStack);
                inputFluidCapacities.add(InkFluidSupport.BOTTLE_AMOUNT);
                this.inputs.add(waterStack);
            }
            List<ItemStack> rawOutputs = new ArrayList<>();
            rawOutputs.add(recipe.getResultItem(RegistryAccess.EMPTY));
            rawOutputs.addAll(recipe.secondaryOutputs());
            for (ItemStack output : rawOutputs) {
                if (FluidTokenItem.isToken(output)) {
                    FluidStack fluid = FluidTokenItem.fluid(output);
                    EmiStack fluidStack = ForgeEmiStack.of(fluid);
                    visualOutputs.add(fluidStack);
                    outputFluidCapacities.add(Math.max(1, output.getCount()));
                    this.outputs.add(fluidStack);
                } else {
                    EmiStack itemStack = EmiStack.of(output);
                    visualOutputs.add(itemStack);
                    outputFluidCapacities.add(0);
                    this.outputs.add(itemStack);
                }
            }
        }

        @Override
        public Object rsi$sourceRecipe() {
            return recipe;
        }

        @Override
        public void addWidgets(WidgetHolder widgets) {
            for (int i = 0; i < visualInputs.size(); i++) {
                int x = 8 + i * 28;
                int capacity = inputFluidCapacities.get(i);
                if (capacity > 0) {
                    widgets.addTank(visualInputs.get(i), x, 8, 18, 18, capacity);
                } else {
                    widgets.addSlot(visualInputs.get(i), x, 8);
                }
            }
            for (int i = 0; i < visualOutputs.size(); i++) {
                int x = i == 0 ? 118 : 90 + ((i - 1) % 2) * 28;
                int y = i == 0 ? 8 : 30 + ((i - 1) / 2) * 22;
                int capacity = outputFluidCapacities.get(i);
                if (capacity > 0) {
                    widgets.addTank(visualOutputs.get(i), x, y, 18, 18, capacity).recipeContext(this);
                } else {
                    widgets.addSlot(visualOutputs.get(i), x, y).recipeContext(this);
                }
            }
            widgets.addText(Component.literal("→"), 83, 12, 0x404040, false);
            widgets.addText(Component.translatable(recipe.isScrollRecycling()
                    ? "rsi.alchemist.recycle_hint" : recipe.isBrewing()
                    ? "rsi.alchemist.brew_hint" : "rsi.alchemist.bottle_hint"), 4, 63, 0x606060, false);
        }
    }
}
