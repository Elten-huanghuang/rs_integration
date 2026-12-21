package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.crafting.monitor.MonitorLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.mods.rs.monitor.MonitorNavigationAccess;
import com.huanghuang.rsintegration.mods.rs.monitor.client.CraftingMonitorScreenController;
import com.refinedmods.refinedstorage.api.network.grid.IGridTab;
import com.refinedmods.refinedstorage.api.render.IElementDrawers;
import com.refinedmods.refinedstorage.blockentity.craftingmonitor.ICraftingMonitor;
import com.refinedmods.refinedstorage.container.CraftingMonitorContainerMenu;
import com.refinedmods.refinedstorage.screen.BaseScreen;
import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import com.refinedmods.refinedstorage.screen.widget.ScrollbarWidget;
import com.refinedmods.refinedstorage.screen.widget.TabListWidget;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.GlobalPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** RS 合成监控界面混入；布局、状态同步与交互逻辑已收口到 {@link CraftingMonitorScreenController}。 */
@Mixin(value = CraftingMonitorScreen.class, remap = false)
public abstract class CraftingMonitorScreenMixin extends BaseScreen<CraftingMonitorContainerMenu>
        implements PlanScreenHost, MonitorNavigationAccess {
    @Shadow private List<IGridTab> tasks;
    @Shadow @Final private ICraftingMonitor craftingMonitor;
    @Shadow private Button cancelButton;
    @Shadow private Button cancelAllButton;
    @Shadow private IGridTab getCurrentTab() { throw new AssertionError(); }
    @Shadow private void updateScrollbar() { throw new AssertionError(); }
    @Shadow @Final @Mutable private ScrollbarWidget scrollbar;
    @Shadow @Final private IElementDrawers drawers;

    @Unique private final CraftingMonitorScreenController rsi$controller = new CraftingMonitorScreenController();
    @Unique private CraftingMonitorScreenController.Host rsi$host;

    protected CraftingMonitorScreenMixin(CraftingMonitorContainerMenu menu, int width, int height,
                                         Inventory inventory, Component title) {
        super(menu, width, height, inventory, title);
    }

    @Unique
    private CraftingMonitorScreen rsi$screen() {
        return (CraftingMonitorScreen) (Object) this;
    }

    @Unique
    private CraftingMonitorScreenController.Host rsi$host() {
        if (rsi$host == null) {
            rsi$host = new CraftingMonitorScreenController.Host(
                    rsi$screen(), this, this,
                    () -> tasks, value -> tasks = value,
                    () -> craftingMonitor, this::getCurrentTab,
                    () -> scrollbar, value -> scrollbar = value,
                    () -> drawers, this::updateScrollbar,
                    () -> cancelButton, () -> cancelAllButton,
                    (selected, all) -> {
                        cancelButton = selected;
                        cancelAllButton = all;
                    },
                    this::addRenderableWidget, this::removeWidget,
                    sideX -> {
                        for (var side : getSideButtons()) side.setX(sideX);
                    },
                    this::onClose);
        }
        return rsi$host;
    }

    /** BaseScreen 在计算居中位置前调用此钩子；统一单窗体尺寸，窄视口原地切换材料/步骤。 */
    @Override
    protected void onPreInit() {
        MonitorLayout layout = rsi$controller.prepareLayout(width, height);
        imageWidth = layout.width();
        imageHeight = layout.height();
    }

    @ModifyVariable(method = "setTasks", at = @At("HEAD"), argsOnly = true, require = 1)
    private List<IGridTab> rsi$mergeNativeUpdate(List<IGridTab> incoming) {
        return rsi$controller.mergeNativeUpdate(rsi$screen(), incoming);
    }

    @ModifyVariable(method = "onPostInit", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 1)
    private int rsi$centerMonitorWithTaskList(int x) {
        leftPos = rsi$controller.mainLeft(width);
        return leftPos;
    }

    @Inject(method = "onPostInit", at = @At("TAIL"), require = 1)
    private void rsi$addPlans(int x, int y, CallbackInfo ci) {
        rsi$controller.onPostInit(rsi$host(), x, y, width, height);
    }

    @Inject(method = "updateScrollbar", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$updateMaterialScrollbar(CallbackInfo ci) {
        if (rsi$controller.updateMaterialScrollbar(rsi$screen(), scrollbar)) {
            ci.cancel();
        }
    }

    @Inject(method = "tick", at = @At("TAIL"), require = 1)
    private void rsi$refreshTasks(int x, int y, CallbackInfo ci) {
        rsi$controller.tick(rsi$host());
    }

    @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$renderMonitorPanel(GuiGraphics graphics, int x, int y, int mouseX, int mouseY, CallbackInfo ci) {
        ci.cancel();
        rsi$controller.renderBackground(graphics, mouseX, mouseY, scrollbar, drawers);
    }

    @Inject(method = {"mouseScrolled", "m_6050_"}, at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$scrollSteps(double mouseX, double mouseY, double delta, CallbackInfoReturnable<Boolean> cir) {
        Boolean handled = rsi$controller.mouseScrolled(mouseX, mouseY, delta, leftPos, topPos, scrollbar);
        if (handled == null) {
            cir.setReturnValue(super.mouseScrolled(mouseX, mouseY, delta));
        } else if (handled) {
            cir.setReturnValue(true);
        }
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if (rsi$controller.mouseDragged(mouseX, mouseY, button, dx, dy)) return true;
        return super.mouseDragged(mouseX, mouseY, button, dx, dy);
    }

    @Inject(method = {"mouseReleased", "m_6348_"}, at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$releaseLists(double mouseX, double mouseY, int button, CallbackInfoReturnable<Boolean> cir) {
        if (rsi$controller.mouseReleased(mouseX, mouseY, button)) {
            setDragging(false);
            cir.setReturnValue(true);
        }
    }

    // 纵向列表完全替代顶部标签，包括隐藏标签的点击、提示和翻页按钮。
    @Redirect(method = "onPostInit", at = @At(value = "INVOKE", target =
            "Lcom/refinedmods/refinedstorage/screen/widget/TabListWidget;init(I)V"), require = 1)
    private void rsi$skipTopTabsInit(TabListWidget<?> widget, int width) {}

    @Redirect(method = "tick", at = @At(value = "INVOKE", target =
            "Lcom/refinedmods/refinedstorage/screen/widget/TabListWidget;update()V"), require = 1)
    private void rsi$skipTopTabsUpdate(TabListWidget<?> widget) {}

    @Redirect(method = {"mouseClicked", "m_6375_"}, at = @At(value = "INVOKE", target =
            "Lcom/refinedmods/refinedstorage/screen/widget/TabListWidget;mouseClicked()Z"), require = 1)
    private boolean rsi$skipTopTabsClick(TabListWidget<?> widget) { return false; }

    @Inject(method = {"mouseClicked", "m_6375_"}, at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$selectStep(double mouseX, double mouseY, int button, CallbackInfoReturnable<Boolean> cir) {
        if (rsi$controller.mouseClicked(mouseX, mouseY, button)) {
            cir.setReturnValue(true);
        } else if (rsi$controller.detailsReplaceGrid()) {
            cir.setReturnValue(super.mouseClicked(mouseX, mouseY, button));
        }
    }

    @Inject(method = "renderForeground", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$renderMaterials(GuiGraphics graphics, int mouseX, int mouseY, CallbackInfo ci) {
        ci.cancel();
        rsi$controller.renderForeground(graphics, font, mouseX, mouseY, scrollbar, leftPos, topPos);
    }

    @Inject(method = "lambda$onPostInit$3", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$cancelSelected(Button button, CallbackInfo ci) {
        if (rsi$controller.cancelSelected(rsi$screen(), getCurrentTab())) {
            ci.cancel();
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        rsi$controller.beginRender(partialTick);
        boolean wheel = rsi$controller.wheelOpen();
        rsi$controller.renderScreen(graphics, width, height, g -> {
            super.render(g, wheel ? -10000 : mouseX, wheel ? -10000 : mouseY, partialTick);
            rsi$controller.renderWheel(g, font, width, height, mouseX, mouseY);
        });
    }

    @Override
    public void renderBackground(GuiGraphics graphics) {
        if (rsi$controller.renderBackdrop(graphics)) {
            // 与原版保持一致：全屏背景完成后、容器窗口绘制前，给 JEI 等叠层一次绘制机会。
            MinecraftForge.EVENT_BUS.post(new ScreenEvent.BackgroundRendered(this, graphics));
        } else {
            super.renderBackground(graphics);
        }
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        return rsi$controller.keyPressed(key, scan, modifiers) || super.keyPressed(key, scan, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        return rsi$controller.charTyped(character, modifiers) || super.charTyped(character, modifiers);
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (rsi$controller.onFilesDrop(paths)) return;
        super.onFilesDrop(paths);
    }

    @Override public Screen rsi$planPage() { return rsi$controller.planPage(); }
    @Override public GlobalPos rsi$returnTerminal() { return rsi$controller.returnTerminal(); }
    @Override public void rsi$returnTerminal(@Nullable GlobalPos terminal) { rsi$controller.returnTerminal(terminal); }
    @Override public boolean rsi$canOpenPlans() { return rsi$controller.canOpenPlans(rsi$screen()); }
    @Override public void rsi$openPlans() { rsi$controller.showPlans(rsi$host()); }
    @Override public int rsi$monitorTaskCount() { return rsi$controller.monitorTaskCount(); }
    @Override public boolean rsi$monitorNeedsAttention() { return rsi$controller.monitorNeedsAttention(); }
    @Override public void rsi$setPlanPage(@Nullable Screen page) { rsi$controller.setPlanPage(rsi$screen(), page); }
    @Override public void rsi$planSubmitted(long requestId) { rsi$controller.planSubmitted(requestId); }
    @Override public void rsi$planAccepted(long requestId, UUID craftId) { rsi$controller.planAccepted(rsi$screen(), requestId, craftId); }
}
