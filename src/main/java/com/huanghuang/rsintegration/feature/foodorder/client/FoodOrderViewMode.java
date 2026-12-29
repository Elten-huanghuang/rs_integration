package com.huanghuang.rsintegration.feature.foodorder.client;

import net.minecraft.network.chat.Component;

public enum FoodOrderViewMode {
    ALL("rsi.food_order.filter.normal"),
    EFFECTS("rsi.food_order.filter.effects"),
    HISTORY("rsi.food_order.filter.history"),
    ORDERABLE("rsi.food_order.filter.orderable"),
    FAVORITES("rsi.food_order.filter.favorites"),
    NUTRITION("rsi.food_order.filter.nutrition");

    private final String key;

    FoodOrderViewMode(String key) {
        this.key = key;
    }

    Component label() {
        return Component.translatable(key);
    }
}
