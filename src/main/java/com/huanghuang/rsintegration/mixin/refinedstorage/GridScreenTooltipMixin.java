package com.huanghuang.rsintegration.mixin.refinedstorage;


import com.huanghuang.rsintegration.machine.client.MachineHub;
import com.huanghuang.rsintegration.mods.rs.recentsearch.RecentSearchClient;
import com.huanghuang.rsintegration.machine.client.MachineTabHandler;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.refinedmods.refinedstorage.screen.grid.stack.IGridStack;
import com.refinedmods.refinedstorage.screen.grid.stack.ItemGridStack;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Mixin(value = com.refinedmods.refinedstorage.screen.grid.GridScreen.class, remap = false)
public abstract class GridScreenTooltipMixin {
    @Unique
    private static final Field RSI$TOOLTIP_STACK_FIELD = rsi$resolveTooltipStackField();

    @Unique
    private ItemStack rsi$previousTooltipStack;

    @Unique
    private boolean rsi$appliedTooltipStack;

    @Unique
    private static Field rsi$resolveTooltipStackField() {
        try {
            Field field = GuiGraphics.class.getDeclaredField("tooltipStack");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    @Inject(method = "m_280003_", at = @At("HEAD"), cancellable = true, remap = false)
    private void rsi$suppressGridTooltip(GuiGraphics gfx, int mouseX, int mouseY, CallbackInfo ci) {
        if (((GridScreen) (Object) this).getGrid().getGridType() == GridType.PATTERN) return;
        if (MachineHub.isVisible()) {
            ci.cancel();
            return;
        }

        if (RecentSearchClient.shouldSuppressGridTooltip(
                (GridScreen) (Object) this, mouseX, mouseY)) {
            ci.cancel();
            return;
        }

        if (MachineTabHandler.isMachineCenterHovered()) {
            int machineCount = MachineTabHandler.getAllMachines().size();
            List<Component> lines = new ArrayList<>();
            lines.add(Component.translatable("rsi.machine_center.title"));
            if (machineCount > 0) {
                lines.add(Component.translatable("rsi.machine_center.machine_count", machineCount)
                        .withStyle(ChatFormatting.GRAY));
            } else {
                lines.add(Component.translatable("rsi.machine_center.no_machines")
                        .withStyle(ChatFormatting.GRAY));
            }
            lines.add(Component.translatable("rsi.machine_center.tooltip_click")
                    .withStyle(ChatFormatting.AQUA));
            gfx.renderTooltip(Minecraft.getInstance().font, lines, Optional.empty(), mouseX, mouseY);
            ci.cancel();
            return;
        }

    }

    @Inject(method = "drawGridTooltip", at = @At("HEAD"), cancellable = true, remap = false)
    private void rsi$suppressGridStackTooltip(GuiGraphics gfx, IGridStack stack,
                                               int mouseX, int mouseY, CallbackInfo ci) {
        if (RecentSearchClient.shouldSuppressGridTooltip(
                (GridScreen) (Object) this, mouseX, mouseY)) {
            ci.cancel();
            return;
        }
        // RS 网格直接调用 renderTooltipInternal 而未写入 GuiGraphics.tooltipStack，
        // 导致 RenderTooltipEvent.Pre/Color 中 ItemStack 为空，使自定义底板与 ModernUI 避让失效。
        rsi$appliedTooltipStack = false;
        rsi$previousTooltipStack = null;
        if (RSI$TOOLTIP_STACK_FIELD != null && stack instanceof ItemGridStack itemStack) {
            ItemStack actual = itemStack.getStack();
            if (!actual.isEmpty()) {
                try {
                    rsi$previousTooltipStack = (ItemStack) RSI$TOOLTIP_STACK_FIELD.get(gfx);
                    RSI$TOOLTIP_STACK_FIELD.set(gfx, actual);
                    rsi$appliedTooltipStack = true;
                } catch (IllegalAccessException | RuntimeException ignored) {
                    rsi$previousTooltipStack = null;
                }
            }
        }
    }

    @Inject(method = "drawGridTooltip", at = @At("RETURN"), remap = false)
    private void rsi$restoreGridTooltipStack(GuiGraphics gfx, IGridStack stack,
                                             int mouseX, int mouseY, CallbackInfo ci) {
        if (!rsi$appliedTooltipStack || RSI$TOOLTIP_STACK_FIELD == null) return;
        rsi$appliedTooltipStack = false;
        ItemStack previous = rsi$previousTooltipStack;
        rsi$previousTooltipStack = null;
        try {
            RSI$TOOLTIP_STACK_FIELD.set(gfx, previous == null ? ItemStack.EMPTY : previous);
        } catch (IllegalAccessException | RuntimeException ignored) {
            // 仅恢复上下文，失败不影响网格渲染
        }
    }
}
