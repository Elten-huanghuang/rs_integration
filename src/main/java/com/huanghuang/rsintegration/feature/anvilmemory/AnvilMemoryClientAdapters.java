package com.huanghuang.rsintegration.feature.anvilmemory;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.inventory.AbstractContainerMenu;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class AnvilMemoryClientAdapters {
    private static final List<AnvilMemoryClientAdapter> ADAPTERS = new CopyOnWriteArrayList<>();

    static {
        register(new AnvilMemoryClientAdapter() {
            public String id() { return "minecraft_anvil"; }
            public boolean supports(AbstractContainerScreen<?> screen) { return screen instanceof AnvilScreen; }
            public Bounds swapButton(AbstractContainerScreen<?> screen) {
                return standardBounds(screen, 52, 46, 16, 16);
            }
            public Bounds memoryPanel(AbstractContainerScreen<?> screen) {
                return sidebar(screen);
            }
            public Bounds resultSlot(AbstractContainerScreen<?> screen) {
                return standardBounds(screen, 134, 47, 16, 16);
            }
        });
        register(menuAdapter("goety_dark_anvil", "goety:dark_anvil"));
        register(menuAdapter("irons_spellbooks_arcane_anvil", "irons_spellbooks:arcane_anvil_menu"));
    }

    private AnvilMemoryClientAdapters() {}

    private static AnvilMemoryClientAdapter menuAdapter(String id, String menuId) {
        return new AnvilMemoryClientAdapter() {
            public String id() { return id; }
            public boolean supports(AbstractContainerScreen<?> screen) {
                return menuId.equals(menuTypeId(screen.getMenu()));
            }
            public Bounds swapButton(AbstractContainerScreen<?> screen) {
                return standardBounds(screen, 52, 46, 16, 16);
            }
            public Bounds memoryPanel(AbstractContainerScreen<?> screen) {
                return sidebar(screen);
            }
            public Bounds resultSlot(AbstractContainerScreen<?> screen) {
                return standardBounds(screen, 134, 47, 16, 16);
            }
        };
    }

    private static AnvilMemoryClientAdapter.Bounds sidebar(AbstractContainerScreen<?> screen) {
        return sidebar(screen.width, screen.height, screen.getGuiLeft(), screen.getGuiTop(), screen.getXSize());
    }

    // Reserve the right edge for effect icons even between effects, so a click never changes target.
    static AnvilMemoryClientAdapter.Bounds sidebar(int screenWidth, int screenHeight, int left, int top, int hostWidth) {
        int gap = 4;
        int right = left + hostWidth;
        int leftSpace = left - gap, rightSpace = screenWidth - right - gap;
        boolean onLeft = leftSpace >= 22 || leftSpace >= rightSpace;
        int width = (onLeft ? leftSpace : rightSpace) >= 48 ? 48 : 22;
        int height = (width == 48 ? 8 : 2) + 20 * AnvilMemoryData.LIMIT;
        int x = onLeft ? left - gap - width : right + gap;
        return new AnvilMemoryClientAdapter.Bounds(Math.max(0, Math.min(x, screenWidth - width)),
                Math.max(0, Math.min(top, screenHeight - height)), width, height);
    }

    private static String menuTypeId(AbstractContainerMenu menu) {
        try {
            var key = ForgeRegistries.MENU_TYPES.getKey(menu.getType());
            return key == null ? null : key.toString();
        } catch (UnsupportedOperationException ignored) {
            return null;
        }
    }

    private static AnvilMemoryClientAdapter.Bounds standardBounds(AbstractContainerScreen<?> screen,
                                                                   int x, int y, int width, int height) {
        return new AnvilMemoryClientAdapter.Bounds(screen.getGuiLeft() + x, screen.getGuiTop() + y, width, height);
    }

    public static void register(AnvilMemoryClientAdapter adapter) {
        if (adapter == null || adapter.id() == null || adapter.id().isBlank()) {
            throw new IllegalArgumentException("Anvil memory client adapter must have an id");
        }
        if (ADAPTERS.stream().anyMatch(existing -> existing.id().equals(adapter.id()))) {
            throw new IllegalArgumentException("Duplicate anvil memory client adapter: " + adapter.id());
        }
        ADAPTERS.add(adapter);
    }

    public static AnvilMemoryClientAdapter find(AbstractContainerScreen<?> screen) {
        return ADAPTERS.stream().filter(adapter -> adapter.supports(screen)).findFirst().orElse(null);
    }
}
