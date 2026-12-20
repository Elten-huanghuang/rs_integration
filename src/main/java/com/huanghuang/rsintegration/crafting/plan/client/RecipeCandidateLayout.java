package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.crafting.plan.client.RecipeCandidatePickerModel.Bounds;

/** Shared render and hit regions, measured in scaled GUI pixels. */
record RecipeCandidateLayout(UiRect search, UiRect single, UiRect batch, UiRect stock, int cardsTop) {
    static RecipeCandidateLayout embedded(Bounds bounds, boolean canStock, int count) {
        int top = bounds.y() + 1;
        int height = bounds.height() < 66 ? 15 : 18;
        int end = bounds.x() + bounds.width() - 6;
        boolean wide = bounds.width() >= 213;
        UiRect stock = UiRect.EMPTY;
        if (canStock) {
            int width = wide ? 47 : bounds.width() >= 145 ? 37 : 32;
            stock = new UiRect(end - width, top, width, height);
            end = stock.x() - 3;
        }
        UiRect single = UiRect.EMPTY, batch = UiRect.EMPTY;
        if (count > 0) {
            int width = wide ? 40 : bounds.width() >= 145 ? 37 : 32;
            batch = new UiRect(end - width, top, width, height);
            if (wide) single = new UiRect(batch.x() - width - 1, top, width, height);
            end = (wide ? single : batch).x() - 3;
        }
        int left = bounds.x() + 5;
        UiRect search = new UiRect(left, top, Math.max(1, end - left), height);
        return new RecipeCandidateLayout(search, single, batch, stock, search.bottom() + 3);
    }

    UiRect clearButton() { return search.right(15); }

    static int columns(int width, int matched) { return width >= 240 && matched > 1 ? 2 : 1; }
}
