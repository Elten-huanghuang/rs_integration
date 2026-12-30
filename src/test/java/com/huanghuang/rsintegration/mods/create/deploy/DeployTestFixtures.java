package com.huanghuang.rsintegration.mods.create.deploy;

import com.simibubi.create.content.equipment.clipboard.ClipboardBlockItem;
import com.simibubi.create.content.equipment.sandPaper.SandPaperItem;
import com.simibubi.create.content.equipment.toolbox.ToolboxBlock;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerFakePlayer;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import com.simibubi.create.content.logistics.filter.AttributeFilterItem;
import com.simibubi.create.content.logistics.filter.ListFilterItem;
import com.simibubi.create.content.logistics.filter.PackageFilterItem;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.processing.recipe.ProcessingRecipeBuilder;
import com.simibubi.create.content.trains.schedule.ScheduleItem;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Pure-JUnit test fixtures for Create 6.0.8 classes that either carry {@code @Mod.EventBusSubscriber}
 * (which crashes Mockito's annotation scan when {@code FMLLoader} is absent) or extend vanilla
 * {@link Item}/{@link Block} (whose constructors reject allocation after {@code Bootstrap} freezes
 * Forge's {@code NamespacedWrapper} registries).
 */
final class DeployTestFixtures {
    private static final Unsafe UNSAFE = obtainUnsafe();

    private DeployTestFixtures() {}

    private static Unsafe obtainUnsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unable to access sun.misc.Unsafe for headless test fixtures", e);
        }
    }

    @SuppressWarnings("unchecked")
    static <T> T allocate(Class<T> type) {
        try {
            return (T) UNSAFE.allocateInstance(type);
        } catch (InstantiationException e) {
            throw new IllegalStateException("Failed to allocate headless fixture " + type.getName(), e);
        }
    }

    static void setField(Object target, String name, Object value) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Failed to set field " + name + " on " + target.getClass().getName(), e);
            }
        }
        throw new IllegalStateException("Field not found: " + name + " on " + target.getClass().getName());
    }

    static Object getField(Object target, String name) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Failed to read field " + name + " on " + target.getClass().getName(), e);
            }
        }
        throw new IllegalStateException("Field not found: " + name + " on " + target.getClass().getName());
    }

    // -------------------------------------------------------------------------
    // @Mod.EventBusSubscriber-safe fixtures (never pass these classes to Mockito.mock)
    // -------------------------------------------------------------------------

    static DeployerFakePlayer createFakePlayer(Inventory inventory, Supplier<ItemStack> mainHandSupplier) {
        StubDeployerFakePlayer fake = allocate(StubDeployerFakePlayer.class);
        fake.stubInventory = inventory;
        fake.stubMainHand = mainHandSupplier;
        setField(fake, "inventory", inventory);
        return fake;
    }

    static final class StubDeployerFakePlayer extends DeployerFakePlayer {
        private Inventory stubInventory;
        private Supplier<ItemStack> stubMainHand;

        private StubDeployerFakePlayer() {
            super(null, null);
        }

        @Override
        public Inventory getInventory() {
            return stubInventory;
        }

        @Override
        public ItemStack getMainHandItem() {
            return stubMainHand != null ? stubMainHand.get() : ItemStack.EMPTY;
        }
    }

    /**
     * Allocates a real {@link ManualApplicationRecipe} (preserving exact class name for
     * {@code ModType.classifyRecipe}) without running Forge {@code AllRecipeTypes} lookup
     * or Mockito's annotation scan.
     */
    static ManualApplicationRecipe createManualRecipe(
            String id,
            Ingredient base,
            Ingredient held,
            boolean keepHeld,
            List<ProcessingOutput> results) {
        ManualApplicationRecipe recipe = allocate(ManualApplicationRecipe.class);
        setField(recipe, "id", ResourceLocation.parse(id));
        setField(recipe, "ingredients", NonNullList.of(Ingredient.EMPTY, base, held));
        NonNullList<ProcessingOutput> outList = NonNullList.create();
        outList.addAll(results);
        setField(recipe, "results", outList);
        setField(recipe, "fluidIngredients", NonNullList.create());
        setField(recipe, "fluidResults", NonNullList.create());
        setField(recipe, "processingDuration", 0);
        setField(recipe, "requiredHeat", HeatCondition.NONE);
        setField(recipe, "keepHeldItem", keepHeld);
        return recipe;
    }

    /**
     * Test factory for {@link ProcessingRecipeBuilder} that constructs a real
     * {@link DeployerApplicationRecipe} from {@link ProcessingRecipeBuilder.ProcessingRecipeParams}
     * without touching uninitialized {@code AllRecipeTypes.DEPLOYING.getSerializer()}.
     */
    @SuppressWarnings("unchecked")
    static DeployerApplicationRecipe createDeployerRecipeFromParams(
            ProcessingRecipeBuilder.ProcessingRecipeParams params) {
        DeployerApplicationRecipe recipe = allocate(DeployerApplicationRecipe.class);
        setField(recipe, "id", getField(params, "id"));
        setField(recipe, "ingredients", getField(params, "ingredients"));
        setField(recipe, "results", getField(params, "results"));
        setField(recipe, "fluidIngredients", getField(params, "fluidIngredients"));
        setField(recipe, "fluidResults", getField(params, "fluidResults"));
        setField(recipe, "processingDuration", getField(params, "processingDuration"));
        setField(recipe, "requiredHeat", getField(params, "requiredHeat"));
        setField(recipe, "keepHeldItem", params.keepHeldItem);
        return recipe;
    }

    static final class CountingProcessingOutput extends ProcessingOutput {
        private final AtomicInteger rolls = new AtomicInteger(0);
        private final ItemStack fixedResult;

        CountingProcessingOutput(ItemStack displayStack, float chance, ItemStack fixedResult) {
            super(displayStack, chance);
            this.fixedResult = fixedResult.copy();
        }

        @Override
        public ItemStack rollOutput() {
            rolls.incrementAndGet();
            return fixedResult.copy();
        }

        int rollCount() {
            return rolls.get();
        }
    }

    // -------------------------------------------------------------------------
    // Frozen-registry-safe Create 6.0.8 Item / Block fixtures
    // -------------------------------------------------------------------------

    private static <T extends Item> T initItemFields(
            T item, String createPath, int maxStackSize, int maxDamage, String descriptionId) {
        Holder.Reference<Item> holder = Holder.Reference.createStandAlone(
                BuiltInRegistries.ITEM.holderOwner(),
                ResourceKey.create(Registries.ITEM, new ResourceLocation("create", createPath)));
        holder.bindValue(item);
        holder.bindTags(List.of());
        setField(item, "builtInRegistryHolder", holder);
        setField(item, "rarity", Rarity.COMMON);
        setField(item, "maxStackSize", maxStackSize);
        setField(item, "maxDamage", maxDamage);
        setField(item, "isFireResistant", false);
        setField(item, "descriptionId", descriptionId);
        setField(item, "requiredFeatures", FeatureFlags.VANILLA_SET);
        setField(item, "canRepair", maxDamage > 0);
        return item;
    }

    static SandPaperItem createSandPaperItem(int durability) {
        SandPaperItem item = allocate(SandPaperItem.class);
        return initItemFields(item, "sand_paper", 1, durability, "item.create.sand_paper");
    }

    static BlockItem createToolboxBlockItem(DyeColor color) {
        ToolboxBlock block = allocate(ToolboxBlock.class);
        setField(block, "color", color);
        setField(block, "descriptionId", "block.create." + color.getName() + "_toolbox");

        StubToolboxBlockItem item = allocate(StubToolboxBlockItem.class);
        item.stubBlock = block;
        setField(item, "block", block);
        return initItemFields(
                item,
                color.getName() + "_toolbox",
                1,
                0,
                "block.create." + color.getName() + "_toolbox");
    }

    static final class StubToolboxBlockItem extends BlockItem {
        private ToolboxBlock stubBlock;

        private StubToolboxBlockItem() {
            super(null, null);
        }

        @Override
        public Block getBlock() {
            return stubBlock;
        }
    }

    static ClipboardBlockItem createClipboardItem() {
        ClipboardBlockItem item = allocate(ClipboardBlockItem.class);
        setField(item, "block", Blocks.OAK_PLANKS);
        return initItemFields(item, "clipboard", 1, 0, "block.create.clipboard");
    }

    static ListFilterItem createListFilterItem() {
        ListFilterItem item = allocate(ListFilterItem.class);
        return initItemFields(item, "filter", 64, 0, "item.create.filter");
    }

    static AttributeFilterItem createAttributeFilterItem() {
        AttributeFilterItem item = allocate(AttributeFilterItem.class);
        return initItemFields(item, "attribute_filter", 64, 0, "item.create.attribute_filter");
    }

    static PackageFilterItem createPackageFilterItem() {
        PackageFilterItem item = allocate(PackageFilterItem.class);
        return initItemFields(item, "package_filter", 64, 0, "item.create.package_filter");
    }

    static ScheduleItem createScheduleItem() {
        ScheduleItem item = allocate(ScheduleItem.class);
        return initItemFields(item, "schedule", 64, 0, "item.create.schedule");
    }
}
