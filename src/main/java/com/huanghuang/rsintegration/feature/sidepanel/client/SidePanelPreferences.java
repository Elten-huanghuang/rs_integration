package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.huanghuang.rsintegration.core.RsiCore;

import java.io.FileReader;
import java.io.FileWriter;
import java.nio.file.Path;

/** 侧栏界面偏好的持久化：排序方式、方向、搜索模式、网格尺寸与显示过滤。 */
public final class SidePanelPreferences {

    private static final Gson GSON = new Gson();

    private SidePanelPreferences() {}

    // ── 数据结构 ───────────────────────────────────────────────

    /** 所有持久化的界面偏好值。 */
    public static final class Data {
        public int sortMode;
        public boolean sortAsc;
        public int searchMode;
        public int gridSize;
        public int viewType;

        public Data() {
            this.sortMode = 0;
            this.sortAsc = true;
            this.searchMode = 0;
            this.gridSize = 3;
            this.viewType = 0;
        }

        public Data(int sortMode, boolean sortAsc, int searchMode, int gridSize, int viewType) {
            this.sortMode = sortMode;
            this.sortAsc = sortAsc;
            this.searchMode = searchMode;
            this.gridSize = gridSize;
            this.viewType = viewType;
        }

        /** 将所有取值限制在有效范围内。 */
        public void clamp() {
            if (sortMode < 0 || sortMode > 3) sortMode = 0;
            if (searchMode < 0 || searchMode > 5) searchMode = 0;
            if (gridSize < 0 || gridSize > 3) gridSize = 3;
            if (viewType < 0 || viewType > 2) viewType = 0;
        }
    }

    // ── 读取与保存 ──────────────────────────────────────────────

    /**
     * 从指定 JSON 文件读取偏好。
     *
     * @param path 偏好文件路径
     * @return 读取到的偏好；文件不存在时返回默认值
     */
    public static Data load(Path path) {
        Data data = new Data();
        try {
            var file = path.toFile();
            if (!file.exists()) return data;
            var json = GSON.fromJson(new FileReader(file), JsonObject.class);
            if (json == null) return data;
            if (json.has("sm")) data.sortMode = json.get("sm").getAsInt();
            if (json.has("sa")) data.sortAsc = json.get("sa").getAsBoolean();
            if (json.has("qm")) data.searchMode = json.get("qm").getAsInt();
            if (json.has("gs")) data.gridSize = json.get("gs").getAsInt();
            if (json.has("vt")) data.viewType = json.get("vt").getAsInt();
            data.clamp();
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-SidePanel] Failed to load prefs", e);
        }
        return data;
    }

    /**
     * 将偏好保存到指定 JSON 文件。
     *
     * @param path 偏好文件路径
     * @param data 要持久化的当前偏好
     */
    public static void save(Path path, Data data) {
        try {
            var json = new JsonObject();
            json.addProperty("sm", data.sortMode);
            json.addProperty("sa", data.sortAsc);
            json.addProperty("qm", data.searchMode);
            json.addProperty("gs", data.gridSize);
            json.addProperty("vt", data.viewType);
            var parent = path.getParent().toFile();
            if (!parent.exists()) parent.mkdirs();
            try (var w = new FileWriter(path.toFile())) {
                GSON.toJson(json, w);
            }
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-SidePanel] Failed to save prefs", e);
        }
    }
}
