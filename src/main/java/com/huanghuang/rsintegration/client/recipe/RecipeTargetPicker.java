package com.huanghuang.rsintegration.client.recipe;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.batch.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.plan.client.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.plan.client.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.Variant;
import com.huanghuang.rsintegration.crafting.planning.PlanningRequestIds;
import com.huanghuang.rsintegration.util.PlayerUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.SmithingRecipe;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 两个配方浏览器共用的合成目标选择入口。 */
public final class RecipeTargetPicker {
    private RecipeTargetPicker() {}

    /** 浏览器可以给锻造配方包装一份展示对象；优先取配方管理器里的真正配方。 */
    @Nullable
    public static Recipe<?> selectableRecipe(Recipe<?> shown, ResourceLocation id, RecipeManager recipes) {
        if (shown instanceof SmithingRecipe) {
            Recipe<?> canonical = recipes.byKey(id).orElse(null);
            if (canonical == null) {
                canonical = recipes.byKey(ResourceLocation.fromNamespaceAndPath(
                        id.getNamespace(), "smithing/" + id.getPath())).orElse(null);
            }
            if (canonical != null && DynamicTargetRecipeProvider.hasVariantSelection(canonical)) return canonical;
        }
        return DynamicTargetRecipeProvider.hasVariantSelection(shown) ? shown : null;
    }

    public static Runnable preview(Recipe<?> recipe, ResourceLocation recipeId,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position,
            Supplier<List<ItemStack>> outputs) {
        return preview(recipe, recipeId, dimension, position, outputs, () -> ItemStack.EMPTY);
    }

    public static Runnable preview(Recipe<?> recipe, ResourceLocation recipeId,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position,
            Supplier<List<ItemStack>> outputs, Supplier<ItemStack> selectedOutput) {
        return () -> {
            Minecraft client = Minecraft.getInstance();
            if (client.level == null || client.player == null) return;
            List<Variant> options;
            try {
                options = DynamicTargetRecipeProvider.displayVariants(recipe, client.level.registryAccess(),
                        outputs.get(), PlayerUtils.allCarriedStacks(client.player));
            } catch (RuntimeException failure) {
                RSIntegrationMod.LOGGER.debug("无法读取配方 {} 的成品选项", recipeId, failure);
                options = List.of();
            }
            Consumer<Variant> submit = option -> request(recipeId, dimension, position, option);
            if (options.size() == 1) {
                submit.accept(options.get(0));
                return;
            }
            ItemStack selected = selectedOutput.get();
            if (!selected.isEmpty()) {
                // 只有配方浏览器明确选中的成品才能跳过列表。轮播槽只是一个例子。
                var matching = options.stream()
                        .filter(option -> ItemStack.isSameItemSameTags(option.output(), selected))
                        .limit(2).toList();
                if (matching.size() == 1) {
                    submit.accept(matching.get(0));
                    return;
                }
            }
            client.setScreen(new PickerScreen(client.screen, options, submit));
        };
    }

    private static void request(ResourceLocation recipeId, @Nullable ResourceLocation dimension,
                                @Nullable BlockPos position, Variant option) {
        ItemStack base = option.base().isEmpty() ? null : option.base();
        ItemStack output = option.output();
        if (PlanBackgroundClient.openExisting(recipeId, base, output)) return;
        long requestId = PlanningRequestIds.next();
        var packet = ClientPlanningPreferences.apply(new GenericCraftPacket(recipeId, true, Map.of(),
                dimension, position, 1, false, base, output, requestId));
        PlanBackgroundClient.startPreview(requestId, packet.recipeId(), base, output);
        BatchCraftNetworkHandler.CHANNEL.sendToServer(packet);
    }

    private static final class PickerScreen extends Screen {
        private static final int ROW_HEIGHT = 23;
        @Nullable private final Screen parent;
        private final List<Variant> options;
        private final Consumer<Variant> submit;
        private int first;
        private int rows;
        private int left;
        private int rowWidth;

        private PickerScreen(@Nullable Screen parent, List<Variant> options, Consumer<Variant> submit) {
            super(Component.translatable("rsi.recipe.target.title"));
            this.parent = parent;
            this.options = options;
            this.submit = submit;
        }

        @Override
        protected void init() {
            rows = Math.max(1, (height - 72) / ROW_HEIGHT);
            first = Math.min(first, Math.max(0, (pageCount() - 1) * rows));
            rowWidth = Math.min(370, width - 24);
            left = (width - rowWidth) / 2;
            for (int i = 0; i < visibleRows(); i++) {
                Variant option = options.get(first + i);
                var label = optionLabel(option);
                var button = Button.builder(label, ignored -> {
                    onClose();
                    submit.accept(option);
                }).bounds(left + 41, rowTop(i), rowWidth - 41, 20).build();
                if (font.width(label) > button.getWidth() - 8) {
                    button.setMessage(Component.literal(font.plainSubstrByWidth(label.getString(), button.getWidth() - 16) + "…"));
                }
                addRenderableWidget(button);
            }
            if (pageCount() > 1) {
                Button previous = addRenderableWidget(Button.builder(Component.literal("‹"), ignored -> page(-1))
                        .bounds(left, height - 47, 26, 20).build());
                previous.active = first > 0;
                Button next = addRenderableWidget(Button.builder(Component.literal("›"), ignored -> page(1))
                        .bounds(left + rowWidth - 26, height - 47, 26, 20).build());
                next.active = first + rows < options.size();
            }
            addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, ignored -> onClose())
                    .bounds(width / 2 - 48, height - 23, 96, 20).build());
        }

        private Component optionLabel(Variant variant) {
            ItemStack output = variant.output();
            if (minecraft.level != null) {
                var trim = ArmorTrim.getTrim(minecraft.level.registryAccess(), output);
                if (trim.isPresent()) {
                    var selected = trim.get();
                    return Component.translatable("rsi.recipe.target.trim", output.getHoverName(),
                            selected.material().value().description(), selected.pattern().value().description());
                }
            }
            List<Component> tooltip = getTooltipFromItem(minecraft, output);
            if (tooltip.size() > 1 && !tooltip.get(1).getString().isBlank()) {
                return Component.translatable("rsi.recipe.target.detail", output.getHoverName(), tooltip.get(1));
            }
            return output.getHoverName();
        }

        private int pageCount() { return Math.max(1, (options.size() + rows - 1) / rows); }

        private int visibleRows() { return Math.min(rows, options.size() - first); }

        private static int rowTop(int index) { return 24 + index * ROW_HEIGHT; }

        private void page(int delta) {
            int next = Math.max(0, Math.min(pageCount() - 1, first / rows + delta)) * rows;
            if (next != first) {
                first = next;
                rebuildWidgets();
            }
        }

        @Override
        public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
            if (delta != 0 && pageCount() > 1) {
                page(delta > 0 ? -1 : 1);
                return true;
            }
            return super.mouseScrolled(mouseX, mouseY, delta);
        }

        @Override
        public void onClose() { minecraft.setScreen(parent); }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            renderBackground(graphics);
            super.render(graphics, mouseX, mouseY, partialTick);
            graphics.drawCenteredString(font, title, width / 2, 9, 0xffffff);
            if (options.isEmpty()) {
                var lines = font.split(Component.translatable("rsi.recipe.target.none"), rowWidth);
                for (int i = 0; i < lines.size(); i++) {
                    graphics.drawCenteredString(font, lines.get(i), width / 2, height / 2 + i * 11, 0xe0e0e0);
                }
                return;
            }
            if (pageCount() > 1) {
                graphics.drawCenteredString(font, (first / rows + 1) + " / " + pageCount(),
                        width / 2, height - 41, 0xe0e0e0);
            }
            ItemStack hovered = ItemStack.EMPTY;
            for (int i = 0; i < visibleRows(); i++) {
                Variant option = options.get(first + i);
                int y = rowTop(i);
                if (!option.base().isEmpty()) {
                    graphics.renderItem(option.base(), left + 1, y + 2);
                    graphics.drawString(font, "›", left + 18, y + 5, 0xe0e0e0);
                }
                graphics.renderItem(option.output(), left + 23, y + 2);
                if (mouseY >= y && mouseY < y + 20 && mouseX >= left && mouseX < left + rowWidth) {
                    hovered = mouseX < left + 18 && !option.base().isEmpty() ? option.base() : option.output();
                }
            }
            if (!hovered.isEmpty()) graphics.renderTooltip(font, hovered, mouseX, mouseY);
        }
    }
}
