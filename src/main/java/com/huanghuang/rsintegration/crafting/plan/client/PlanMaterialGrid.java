package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.plan.client.PlanMaterialTableModel.Cell;
import com.huanghuang.rsintegration.crafting.plan.client.PlanMaterialTableModel.Kind;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** All offsets below are relative to the scrollable body. Never create hit boxes for hidden rows. */
final class PlanMaterialGrid {
    record Section(Kind kind, List<Cell> items, int top, int start, int rows) {
        int size() { return rows == 0 ? 0 : items.size(); }
        boolean contains(int index) { return index >= start && index < start + size(); }
    }

    final int columns, cellWidth, cellHeight, gap, header, padding;
    final Rect body;
    final List<Section> sections = new ArrayList<>(4);
    final int count, height;

    PlanMaterialGrid(Rect body, boolean notes, Map<Kind, List<Cell>> groups, Set<Kind> folded) {
        this.body = body;
        boolean compact = body.width() < 310 || body.height() < 130;
        gap = compact ? 3 : 5;
        padding = compact ? 4 : 6;
        header = compact ? 16 : 18;
        cellHeight = (compact ? 34 : 38) + (notes ? 11 : 0);
        // Leave the scrollbar its own strip, even when one more item appears after a stock update.
        int width = Math.max(1, body.width() - padding * 2 - 3);
        columns = Math.max(1, (width + gap) / ((compact ? 125 : 145) + gap));
        cellWidth = Math.max(1, (width - (columns - 1) * gap) / columns);
        int y = padding, index = 0;
        for (Kind kind : Kind.values()) {
            List<Cell> list = groups.get(kind);
            if (list == null || list.isEmpty()) continue;
            int rows = folded.contains(kind) ? 0 : (list.size() + columns - 1) / columns;
            Section section = new Section(kind, list, y, index, rows);
            sections.add(section);
            y += header + rows * stride() + gap;
            index += section.size();
        }
        count = index;
        height = y + padding;
    }

    int stride() { return cellHeight + gap; }
    int rowY(Section group, int row) { return group.top() + header + stride() * row; }

    private Section groupAt(int index) {
        for (Section group : sections) if (group.contains(index)) return group;
        throw new IndexOutOfBoundsException(index);
    }

    int cellY(int index) {
        Section group = groupAt(index);
        return rowY(group, (index - group.start()) / columns);
    }

    Cell cell(int index) {
        Section group = groupAt(index);
        return group.items().get(index - group.start());
    }

    /** Crossing a final partial row should not skip the first row of the next section. */
    int vertical(int index, int direction) {
        if (count == 0) return -1;
        if (index < 0 || index >= count) return direction > 0 ? 0 : count - 1;
        Section from = groupAt(index);
        int col = (index - from.start()) % columns;
        int nearest = direction < 0 ? index - col - 1 : index - col + columns;
        if (direction > 0) nearest = Math.min(nearest, from.start() + from.size());
        if (nearest < 0 || nearest >= count) return index;
        Section into = groupAt(nearest);
        int start = nearest - (nearest - into.start()) % columns;
        return Math.min(start + col, into.start() + into.size() - 1);
    }
}
