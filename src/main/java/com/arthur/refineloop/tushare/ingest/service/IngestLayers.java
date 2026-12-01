package com.arthur.refineloop.tushare.ingest.service;

import com.arthur.refineloop.tushare.ingest.model.TableDef;
import com.arthur.refineloop.tushare.ingest.model.TableGroup;
import com.arthur.refineloop.tushare.ingest.registry.TushareTableRegistry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 每日接入编排的分层定义（依赖顺序：维表层 → 行情层 → 财务与事件层）。
 *
 * <p>分层顺序的唯一事实源：编排调度（{@link IngestOrchestrator}）与运维 API 的分层展示
 * （{@code IngestFacadeImpl.layerTableNames}）都从这里取，避免两处各拼一遍分组清单后漂移。
 */
public final class IngestLayers {

    public static final String DIMENSION = "维表层";
    public static final String QUOTE = "行情层";
    public static final String FINANCE_EVENT = "财务与事件层";

    private IngestLayers() {
    }

    /** 单个编排层：展示名 + 该层的表清单（注册表顺序）。 */
    public record Layer(String name, List<TableDef> defs) {
    }

    /** 全部编排层（按依赖顺序）。第三层 = 财务 + 事件 + 指数行情三组合并。 */
    public static List<Layer> all() {
        List<TableDef> financeEvent = new ArrayList<>();
        financeEvent.addAll(TushareTableRegistry.byGroup(TableGroup.FINANCE));
        financeEvent.addAll(TushareTableRegistry.byGroup(TableGroup.EVENT));
        financeEvent.addAll(TushareTableRegistry.byGroup(TableGroup.INDEX_MARKET));
        return List.of(
                new Layer(DIMENSION, TushareTableRegistry.byGroup(TableGroup.DIMENSION)),
                new Layer(QUOTE, TushareTableRegistry.byGroup(TableGroup.QUOTE)),
                new Layer(FINANCE_EVENT, List.copyOf(financeEvent)));
    }

    /** 层名 → 表名清单（运维 API 展示用，顺序同 {@link #all()}）。 */
    public static Map<String, List<String>> tableNameMap() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        for (Layer layer : all()) {
            List<String> names = new ArrayList<>(layer.defs().size());
            for (TableDef def : layer.defs()) {
                names.add(def.tableName());
            }
            map.put(layer.name(), names);
        }
        return map;
    }
}
