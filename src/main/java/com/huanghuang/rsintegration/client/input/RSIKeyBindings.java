package com.huanghuang.rsintegration.client.input;

import java.util.function.Consumer;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.curios.client.CuriosSlotSearch;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBlockMarker;
import com.huanghuang.rsintegration.network.binding.AltarBinding;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.NearbyBindingRequestPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.ModIds;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import com.huanghuang.rsintegration.network.binding.ExplicitMachineBindingPacket;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModList;
import org.lwjgl.glfw.GLFW;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

public final class RSIKeyBindings {

    private RSIKeyBindings() {}

    /** Alt + middle-click in JEI ingredient list → clear search. */
    public static KeyMapping KEY_CLEAR_SEARCH;
    /** Alt + left-click on a JEI ingredient → filter by that mod. */
    public static KeyMapping KEY_MOD_FILTER;
    /** Ctrl + T in JEI recipe view → transfer recipe to RS. */
    public static KeyMapping KEY_TRANSFER_RECIPE;
    /** Ctrl + left-drag on RS grid → extract one of each swiped item. */
    public static KeyMapping KEY_SWIPE_EXTRACT;
    /** One-shot tick-budgeted scan that binds nearby supported machines. */
    public static KeyMapping KEY_BIND_NEARBY;
    /** Configurable Alt + right-click chord for binding the held network terminal to a machine. */
    public static KeyMapping KEY_BIND_MACHINE;
    public static KeyMapping KEY_JEI_GIVE_ONE;
    public static KeyMapping KEY_JEI_GIVE_STACK;
    public static KeyMapping KEY_SEARCH_CURIO_SLOT;
    public static KeyMapping KEY_JEI_DROP;
    /** Middle-click a JEI ingredient to pull one stack from the active storage network. */
    public static KeyMapping KEY_JEI_PULL_STORAGE;
    /** Fills the active RS/BD storage terminal search field from JEI or EMI. */
    public static KeyMapping KEY_FILL_STORAGE_SEARCH;
    public static KeyMapping KEY_RS_BULK_TRANSFER;

    private static int bulkTransferScancode = -1;

    private static volatile boolean registered;

    public static void registerKeyMappings() {
        if (registered) return;
        registered = true;

        KEY_CLEAR_SEARCH = new KeyMapping(
                "key.rsi.clear_search",
                KeyConflictContext.GUI,
                KeyModifier.ALT,
                InputConstants.Type.MOUSE,
                2,
                "key.categories.rsi"
        );
        KEY_MOD_FILTER = new KeyMapping(
                "key.rsi.mod_filter",
                KeyConflictContext.GUI,
                KeyModifier.ALT,
                InputConstants.Type.MOUSE,
                0,
                "key.categories.rsi"
        );
        KEY_TRANSFER_RECIPE = new KeyMapping(
                "key.rsi.transfer_recipe",
                KeyConflictContext.GUI,
                KeyModifier.CONTROL,
                InputConstants.Type.KEYSYM,
                InputConstants.KEY_T,
                "key.categories.rsi"
        );
        KEY_SWIPE_EXTRACT = new KeyMapping(
                "key.rsi.swipe_extract",
                KeyConflictContext.GUI,
                KeyModifier.CONTROL,
                InputConstants.Type.MOUSE,
                0,
                "key.categories.rsi"
        );
        KEY_BIND_NEARBY = new KeyMapping(
                "key.rsi.bind_nearby",
                KeyConflictContext.IN_GAME,
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_SEMICOLON,
                "key.categories.rsi"
        );
        KEY_BIND_MACHINE = new KeyMapping(
                "key.rsi.bind_machine",
                KeyConflictContext.IN_GAME,
                KeyModifier.ALT,
                InputConstants.Type.MOUSE,
                1,
                "key.categories.rsi"
        );

        KEY_JEI_GIVE_ONE = new KeyMapping(
                "key.rsi.jei_give_one", KeyConflictContext.GUI, KeyModifier.CONTROL,
                InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_LEFT, "key.categories.rsi");
        KEY_JEI_GIVE_STACK = new KeyMapping(
                "key.rsi.jei_give_stack", KeyConflictContext.GUI, KeyModifier.CONTROL,
                InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_RIGHT, "key.categories.rsi");
        if (ModList.get().isLoaded(ModIds.CURIOS) && ModList.get().isLoaded(ModIds.JEI)) {
            KEY_SEARCH_CURIO_SLOT = new KeyMapping(
                    "key.rsi.search_curio_slot", CuriosSlotSearch.CONTEXT, KeyModifier.CONTROL,
                    InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_RIGHT, "key.categories.rsi");
            MinecraftForge.EVENT_BUS.register(new CuriosSlotSearch(KEY_SEARCH_CURIO_SLOT));
        }
        KEY_JEI_DROP = new KeyMapping(
                "key.rsi.jei_drop", KeyConflictContext.GUI, KeyModifier.CONTROL,
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_Q, "key.categories.rsi");
        KEY_JEI_PULL_STORAGE = new KeyMapping(
                "key.rsi.jei_pull_storage", KeyConflictContext.GUI,
                InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_MIDDLE,
                "key.categories.rsi");
        KEY_FILL_STORAGE_SEARCH = new KeyMapping(
                "key.rsi.fill_storage_search", KeyConflictContext.GUI,
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F, "key.categories.rsi");
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            KEY_RS_BULK_TRANSFER = new KeyMapping(
                    "key.rsi.rs_bulk_transfer", KeyConflictContext.GUI,
                    InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_SPACE, "key.categories.rsi");
        }

        RsiCore.modBus().addListener(
                (RegisterKeyMappingsEvent e) -> {
                    e.register(KEY_CLEAR_SEARCH);
                    e.register(KEY_MOD_FILTER);
                    e.register(KEY_TRANSFER_RECIPE);
                    e.register(KEY_SWIPE_EXTRACT);
                    e.register(KEY_BIND_NEARBY);
                    e.register(KEY_BIND_MACHINE);
                    e.register(KEY_JEI_GIVE_ONE);
                    e.register(KEY_JEI_GIVE_STACK);
                    if (KEY_SEARCH_CURIO_SLOT != null) e.register(KEY_SEARCH_CURIO_SLOT);
                    e.register(KEY_JEI_DROP);
                    e.register(KEY_JEI_PULL_STORAGE);
                    e.register(KEY_FILL_STORAGE_SEARCH);
                    if (KEY_RS_BULK_TRANSFER != null) e.register(KEY_RS_BULK_TRANSFER);
                });
        MinecraftForge.EVENT_BUS.addListener(RSIKeyBindings::onKeyInput);
        MinecraftForge.EVENT_BUS.addListener(RSIKeyBindings::onMouseInput);
    }

    public static boolean isBulkTransferHeld() {
        KeyMapping binding = KEY_RS_BULK_TRANSFER;
        if (binding == null || binding.isUnbound() || !binding.getKeyConflictContext().isActive()) return false;
        KeyModifier modifier = binding.getKeyModifier();
        if (modifier != KeyModifier.NONE && !modifier.isActive(binding.getKeyConflictContext())) return false;
        Minecraft minecraft = Minecraft.getInstance();
        if (!minecraft.isWindowActive()) {
            bulkTransferScancode = -1;
            return false;
        }
        // 界面打开时，原版不会像游戏内移动那样维护 KeyMapping.isDown()。
        long window = minecraft.getWindow().getWindow();
        InputConstants.Key key = binding.getKey();
        return switch (key.getType()) {
            case KEYSYM -> InputConstants.isKeyDown(window, key.getValue());
            case MOUSE -> GLFW.glfwGetMouseButton(window, key.getValue()) == GLFW.GLFW_PRESS;
            case SCANCODE -> bulkTransferScancode == key.getValue();
        };
    }

    private static void onKeyInput(InputEvent.Key event) {
        KeyMapping bulk = KEY_RS_BULK_TRANSFER;
        if (bulk != null && bulk.getKey().getType() == InputConstants.Type.SCANCODE
                && event.getScanCode() == bulk.getKey().getValue()) {
            bulkTransferScancode = event.getAction() == GLFW.GLFW_RELEASE ? -1 : event.getScanCode();
        }
        if (KEY_BIND_NEARBY == null || event.getAction() != GLFW.GLFW_PRESS) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.screen != null) return;
        while (KEY_BIND_NEARBY.consumeClick()) {
            NetworkHandler.CHANNEL.sendToServer(new NearbyBindingRequestPacket());
        }
    }

    private static void onMouseInput(InputEvent.MouseButton.Pre event) {
        handleBindingMouseInput(event, Minecraft.getInstance(),
                packet -> NetworkHandler.CHANNEL.sendToServer(packet));
    }

    static void handleBindingMouseInput(InputEvent.MouseButton.Pre event, Minecraft minecraft,
                                         Consumer<ExplicitMachineBindingPacket> sender) {
        if (event.getAction() != GLFW.GLFW_PRESS) return;
        if (minecraft.player == null || minecraft.screen != null) return;
        InputConstants.Key mouseKey = InputConstants.Type.MOUSE.getOrCreate(event.getButton());
        boolean explicit = KEY_BIND_MACHINE != null
                && KEY_BIND_MACHINE.isActiveAndMatches(mouseKey);
        boolean legacy = event.getButton() == GLFW.GLFW_MOUSE_BUTTON_RIGHT
                && minecraft.player.isShiftKeyDown() && RSIntegrationConfig.ENABLE_BINDING.get();
        if (!explicit && !legacy) return;
        if (!(minecraft.hitResult instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK) return;
        InteractionHand hand = isBindableConnector(minecraft.player.getMainHandItem())
                ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        if (!isBindableConnector(minecraft.player.getItemInHand(hand))) return;
        if (!explicit) {
            // 旧版 Shift 手势也只发送一次请求，不能再落入原版长按右键及副手流程。
            boolean rsConnector = AltarBindingRegistry.findHook(minecraft.player.getItemInHand(hand))
                    .flatMap(hook -> hook.createBinding(minecraft.player.getItemInHand(hand)))
                    .filter(binding -> AltarBinding.RS_NETWORK.equals(binding.type())).isPresent();
            if (!rsConnector) return;
            var block = minecraft.player.level().getBlockState(hit.getBlockPos()).getBlock();
            if (!(block instanceof ResonantMagicBlockMarker)
                    && !BindingEventHandler.isPotentialBindingTarget(block)) return;
        }
        // 在 Pre 阶段消费点击：Post 不再重发，也不会同时打开终端或触发第二次解绑。
        event.setCanceled(true);
        sender.accept(
                new ExplicitMachineBindingPacket(hit.getBlockPos(),
                        hand));
    }

    private static boolean isBindableConnector(ItemStack stack) {
        if (stack.isEmpty()) return false;
        var id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (id == null) return false;
        if (ModIds.BEYOND_DIMENSIONS.equals(id.getNamespace())
                && ModIds.BEYOND_DIMENSIONS_TERMINAL_ITEM_PATH.equals(id.getPath())) return true;
        return ("refinedstorage".equals(id.getNamespace())
                && (id.getPath().contains("wireless") || id.getPath().contains("network")))
                || AltarBindingRegistry.findHook(stack).isPresent();
    }
}
