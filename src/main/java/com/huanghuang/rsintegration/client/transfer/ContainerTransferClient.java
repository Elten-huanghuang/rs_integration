package com.huanghuang.rsintegration.client.transfer;


import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Modifier;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Target;
import com.huanghuang.rsintegration.network.transfer.ContainerTransferNetworkHandler;
import com.huanghuang.rsintegration.network.transfer.StoreAllPacket;
import com.huanghuang.rsintegration.storage.service.ContainerTransferLogic;
import com.huanghuang.rsintegration.util.ModIds;
import java.lang.reflect.Method;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.jei.RSJeiPlugin;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.world.inventory.Slot;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.registries.ForgeRegistries;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;

import net.minecraftforge.fml.loading.FMLPaths;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@OnlyIn(Dist.CLIENT)
public final class ContainerTransferClient {

    public static KeyMapping KEY_STORE_ALL;
    public static KeyMapping KEY_TOGGLE_MODE;

    private static final String SAVED_RS = "RS_NETWORK";
    private static final String SAVED_BD = "BEYOND_DIMENSIONS";
    private static final String SAVED_BACKPACK = "BACKPACK";
    private static Target currentMode = Target.SOPHISTICATED_BACKPACK;
    private static Component modeMessage;
    private static long modeMessageUntil;

    private static final Path MODE_FILE =
            FMLPaths.CONFIGDIR.get().resolve("rs_integration_transfer_mode.txt");

    // 缓存 EMI 焦点检查；未安装 EMI 时也只探测一次。
    private static Optional<Method> emiSearchFocusedMethod;

    private static Method resolveEmiSearchFocused() {
        if (emiSearchFocusedMethod == null) {
            try {
                Class<?> emiApi = Class.forName("dev.emi.emi.api.EmiApi");
                emiSearchFocusedMethod =
                        Optional.of(emiApi.getMethod("isSearchFocused"));
            } catch (ReflectiveOperationException | LinkageError e) {
                emiSearchFocusedMethod = Optional.empty();
            }
        }
        return emiSearchFocusedMethod.orElse(null);
    }

    private ContainerTransferClient() {}

    /** 在模组构造时挂接监听，早于按键注册事件。 */
    private static volatile boolean keyMappingsRegistered;

    private static Target normalizeMode(Target mode) {
        if (StoreAllPacket.isAvailable(mode)) return mode;
        return StoreAllPacket.availableTargets().stream().findFirst().orElse(Target.SOPHISTICATED_BACKPACK);
    }

    public static void registerKeyMappings() {
        if (keyMappingsRegistered) return;
        keyMappingsRegistered = true;
        KEY_STORE_ALL = new KeyMapping(
                "key.rsi.store_all",
                KeyConflictContext.GUI,
                InputConstants.Type.KEYSYM,
                RSIntegrationConfig.keyCode(RSIntegrationConfig.SERVER_SPEC,
                        RSIntegrationConfig.CONTAINER_TRANSFER_KEY),
                "key.categories.rsi"
        );

        KEY_TOGGLE_MODE = new KeyMapping(
                "key.rsi.toggle_mode",
                KeyConflictContext.UNIVERSAL,
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_G,
                "key.categories.rsi"
        );

        RsiCore.modBus().addListener(
                (RegisterKeyMappingsEvent event) -> {
            event.register(KEY_STORE_ALL);
            event.register(KEY_TOGGLE_MODE);
        });
    }

    public static void init() {
        registerKeyMappings();
        MinecraftForge.EVENT_BUS.addListener(ContainerTransferClient::onScreenKeyPressed);
        MinecraftForge.EVENT_BUS.addListener(ContainerTransferClient::onKeyInput);
        MinecraftForge.EVENT_BUS.addListener(ContainerTransferClient::onRenderGui);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, false,
                ScreenEvent.Render.Post.class, ContainerTransferClient::onRenderScreen);

        loadMode();
    }

    private static void loadMode() {
        try {
            if (Files.exists(MODE_FILE)) {
                String content = Files.readString(MODE_FILE).trim();
                currentMode = switch (content) {
                    case SAVED_RS -> Target.REFINED_STORAGE;
                    case SAVED_BD -> Target.BEYOND_DIMENSIONS;
                    default -> Target.SOPHISTICATED_BACKPACK;
                };
            }
            currentMode = normalizeMode(currentMode);
        } catch (IOException e) {
            RsiCore.LOGGER.warn("[RSI] Failed to read transfer mode file", e);
            currentMode = normalizeMode(currentMode);
        }
    }

    private static void saveMode() {
        try {
            Files.createDirectories(MODE_FILE.getParent());
            String value = switch (currentMode) {
                case REFINED_STORAGE -> SAVED_RS;
                case BEYOND_DIMENSIONS -> SAVED_BD;
                case SOPHISTICATED_BACKPACK -> SAVED_BACKPACK;
            };
            Files.writeString(MODE_FILE, value);
        } catch (IOException e) {
            RsiCore.LOGGER.warn("[RSI] Failed to write transfer mode file", e);
        }
    }

    private static void onKeyInput(InputEvent.Key event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;
        if (event.getAction() != GLFW.GLFW_PRESS) return;
        // 保留原版 F3+G 的区块边界切换。
        if (isDebugKeyChordActive(mc)) return;
        if (mc.screen != null
                && (isAnyTextInputFocusedSafe(mc.screen) || isRecipeViewerFocused())) return;

        if (KEY_TOGGLE_MODE.isActiveAndMatches(
                InputConstants.getKey(event.getKey(), event.getScanCode()))) {

            var modes = StoreAllPacket.availableTargets();
            if (modes.isEmpty()) return;
            currentMode = modes.get((modes.indexOf(currentMode) + 1) % modes.size());
            saveMode();

            String key = switch (currentMode) {
                case REFINED_STORAGE -> "rsi.transfer.mode.rs";
                case BEYOND_DIMENSIONS -> "rsi.transfer.mode.bd";
                case SOPHISTICATED_BACKPACK -> "rsi.transfer.mode.backpack";
            };
            modeMessage = Component.translatable(key);
            modeMessageUntil = System.currentTimeMillis() + 1800L;
            mc.player.displayClientMessage(modeMessage, true);
        }
    }

    private static boolean isDebugKeyChordActive(Minecraft mc) {
        long window = mc.getWindow().getWindow();
        return GLFW.glfwGetKey(window, GLFW.GLFW_KEY_F3) == GLFW.GLFW_PRESS;
    }

    private static void onRenderGui(RenderGuiEvent.Post event) {
        if (modeMessage == null || System.currentTimeMillis() > modeMessageUntil) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) return;
        renderModeBanner(event.getGuiGraphics(), mc.getWindow().getGuiScaledWidth());
    }

    private static void onRenderScreen(ScreenEvent.Render.Post event) {
        if (modeMessage == null || System.currentTimeMillis() > modeMessageUntil) return;
        renderModeBanner(event.getGuiGraphics(), event.getScreen().width);
    }

    private static void renderModeBanner(GuiGraphics graphics, int screenWidth) {
        Minecraft mc = Minecraft.getInstance();
        ItemStack icon = modeIcon();
        int width = Math.max(180, mc.font.width(modeMessage) + (icon.isEmpty() ? 28 : 48));
        int x = (screenWidth - width) / 2;
        int y = 8;
        int background = currentMode == Target.REFINED_STORAGE ? 0xE01E4778 : 0xE01C6038;
        int accent = currentMode == Target.REFINED_STORAGE ? 0xFF55A8FF : 0xFF67E096;

        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 1000);
        RenderSystem.disableDepthTest();
        graphics.fill(x - 1, y - 1, x + width + 1, y + 29, 0xFF000000);
        graphics.fill(x, y, x + width, y + 28, background);
        graphics.fill(x, y, x + 4, y + 28, accent);
        int textX = x + 12;
        if (!icon.isEmpty()) {
            graphics.renderItem(icon, textX, y + 6);
            textX += 22;
        }
        graphics.drawString(mc.font, modeMessage, textX, y + 10, 0xFFFFFFFF, true);
        RenderSystem.enableDepthTest();
        graphics.pose().popPose();
    }

    private static ItemStack modeIcon() {
        currentMode = normalizeMode(currentMode);
        String id = switch (currentMode) {
            case REFINED_STORAGE -> "refinedstorage:grid";
            case BEYOND_DIMENSIONS -> ModIds.BEYOND_DIMENSIONS + ":"
                    + ModIds.BEYOND_DIMENSIONS_TERMINAL_ITEM_PATH;
            case SOPHISTICATED_BACKPACK -> "sophisticatedbackpacks:backpack";
        };
        var item = ForgeRegistries.ITEMS.getValue(new ResourceLocation(id));
        return item == null ? ItemStack.EMPTY : new ItemStack(item);
    }

    /** 检查原版输入框和模组包装组件的焦点。 */
    private static boolean isAnyTextInputFocusedSafe(Screen screen) {
        try {
            return isAnyTextInputFocused(screen);
        } catch (LinkageError | SecurityException e) {
            // 第三方组件的类信息可能不完整，避免中断键盘事件。
            RsiCore.LOGGER.debug("[RSI-Transfer] text-input probe skipped", e);
            return false;
        }
    }

    private static boolean isAnyTextInputFocused(Screen screen) {
        var focused = screen.getFocused();
        if (focused != null && isTextInputWidget(focused)) return true;

        // 有些输入框藏在容器组件中，顶层焦点只能看到外层。
        for (var child : screen.children()) {
            if (isTextInputInTree(child)) return true;
        }
        return false;
    }

    private static boolean isTextInputInTree(Object widget) {
        if (widget == null) return false;
        if (isTextInputWidget(widget)) return true;
        if (widget instanceof ContainerEventHandler ceh) {
            for (var child : ceh.children()) {
                if (isTextInputInTree(child)) return true;
            }
        }
        return false;
    }

    private static boolean isTextInputWidget(Object widget) {
        if (widget instanceof EditBox box && box.isFocused())
            return true;
        // 按类型名识别可选模组的自定义输入框。
        Class<?> clazz = widget.getClass();
        do {
            String fqn = clazz.getName().toLowerCase();
            int separator = Math.max(fqn.lastIndexOf('.'), fqn.lastIndexOf('$'));
            String name = separator >= 0 ? fqn.substring(separator + 1) : fqn;
            if (name.contains("editbox") || name.contains("textfield")
                    || name.contains("textinput") || name.contains("searchbox")
                    || name.contains("searchbar") || name.contains("textbox")
                    || name.contains("textwidget") || name.contains("inputbox")
                    || (fqn.contains("jei") && (name.contains("search") || name.contains("input") || name.contains("text") || name.contains("field")))
                    || (fqn.contains("emi.") && (name.contains("search") || name.contains("input") || name.contains("text") || name.contains("field")))
                    || (fqn.contains("roughlyenoughitems") && (name.contains("search") || name.contains("input") || name.contains("text") || name.contains("field")))) {
                // 直接通过接口查询焦点，避免反射受运行时重映射影响。
                if (widget instanceof GuiEventListener listener
                        && listener.isFocused()) {
                    return true;
                }
            }
            clazz = clazz.getSuperclass();
        } while (clazz != null && clazz != Object.class);
        return false;
    }

    /** 配方覆盖层不属于当前界面的组件树，需单独查询搜索框焦点。 */
    private static boolean isRecipeViewerFocused() {
        try {
            var runtime = RSJeiPlugin.getRuntime();
            if (runtime != null) {
                var overlay = runtime.getIngredientListOverlay();
                if (overlay != null && overlay.hasKeyboardFocus()) return true;
            }
        } catch (LinkageError | RuntimeException e) {
            RsiCore.LOGGER.debug("[RSI-Transfer] JEI focus probe skipped", e);
        }

        Method emiSearchFocused = resolveEmiSearchFocused();
        if (emiSearchFocused != null) {
            try {
                if (Boolean.TRUE.equals(emiSearchFocused.invoke(null))) return true;
            } catch (ReflectiveOperationException | LinkageError e) {
                RsiCore.LOGGER.debug("[RSI-Transfer] EMI focus probe skipped", e);
            }
        }

        // REI 会先处理搜索框输入，此处无需再查询。

        return false;
    }

    private static void onScreenKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        var mc = Minecraft.getInstance();
        Screen screen = mc.screen;
        if (!(screen instanceof AbstractContainerScreen<?>)) return;
        // 玩家物品栏和合成界面保留原版副手交换键。
        if (isPlayerInventoryOrCraftingScreen(screen)) return;

        // 饰品等随身物品界面没有外部库存可转移。
        String screenClassName = screen.getClass().getName().toLowerCase();
        if (screenClassName.contains("curios") || screenClassName.contains("cosmeticarmor")
                || screenClassName.contains("accessories") || screenClassName.contains("trinkets")) {
            return;
        }

        if (isRecipeViewerFocused()) return;

        InputConstants.Key key = InputConstants.getKey(event.getKeyCode(), event.getScanCode());
        var conflictContext = KEY_STORE_ALL.getKeyConflictContext();
        KeyModifier requiredModifier = KEY_STORE_ALL.getKeyModifier();
        // 无修饰键绑定也允许组合按键；显式绑定仍须满足自身的修饰键条件。
        if (key == InputConstants.UNKNOWN || !key.equals(KEY_STORE_ALL.getKey())
                || !conflictContext.isActive()
                || (requiredModifier != KeyModifier.NONE && !requiredModifier.isActive(conflictContext))) return;

        // 悬停在有物品的槽上时，优先保留原版槽位交互。
        Slot hovered = ((AbstractContainerScreen<?>) screen).getSlotUnderMouse();
        if (hovered != null && hovered.isActive() && hovered.hasItem()) return;

        // 末影箱不参与批量转移。
        if (ContainerTransferLogic.isEnderChestMenu(
                ((AbstractContainerScreen<?>) screen).getMenu())) return;

        if (isAnyTextInputFocused(screen)) return;

        if (!RSIntegrationConfig.ENABLE_CONTAINER_TRANSFER.get()) {
            mc.player.displayClientMessage(
                    Component.translatable("rsi.transfer.disabled"), true);
            return;
        }

        int flags = event.getModifiers();
        var modifiers = EnumSet.noneOf(Modifier.class);
        if ((flags & GLFW.GLFW_MOD_SHIFT) != 0) modifiers.add(Modifier.SHIFT);
        if ((flags & GLFW.GLFW_MOD_CONTROL) != 0) modifiers.add(Modifier.CONTROL);
        if ((flags & GLFW.GLFW_MOD_ALT) != 0) modifiers.add(Modifier.ALT);
        if ((flags & GLFW.GLFW_MOD_SUPER) != 0) modifiers.add(Modifier.SUPER);
        if (event.getKeyCode() != GLFW.GLFW_KEY_SPACE
                && InputConstants.isKeyDown(mc.getWindow().getWindow(), GLFW.GLFW_KEY_SPACE)) {
            modifiers.add(Modifier.SPACE);
        }
        ContainerTransferNetworkHandler.send(new StoreAllPacket(currentMode, modifiers));
        event.setCanceled(true);
    }

    private static boolean isPlayerInventoryOrCraftingScreen(Screen screen) {
        if (screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen) {
            return true;
        }

        String className = screen.getClass().getName().toLowerCase(Locale.ROOT);
        int separator = Math.max(className.lastIndexOf('.'), className.lastIndexOf('$'));
        String simpleName = separator >= 0 ? className.substring(separator + 1) : className;
        return simpleName.equals("gridscreen")
                || simpleName.equals("craftingscreen")
                // 汇流工坊的新旧版本使用不同界面类型。
                || simpleName.equals("workshopscreen")
                || simpleName.contains("craftingaccessor")
                || simpleName.contains("crafting_accessor")
                || simpleName.contains("craftinggrid")
                || simpleName.contains("crafting_grid");
    }
}
