package com.arthur.refineloop.tushare.ingest.service;

import com.arthur.refineloop.config.IngestProperties;
import com.arthur.refineloop.tushare.client.TushareClient;
import com.arthur.refineloop.tushare.ingest.model.TableDef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Tushare offset 分页拉取器（接入域唯一的分页实现）。
 *
 * <p>要点：
 * <ul>
 *   <li>offset/limit 分页，每页一次 {@link TushareClient#call}（限流在 client 内）；</li>
 *   <li>MAX_PAGES 保护：达到上限告警停止（不空转，也不抛错）；</li>
 *   <li>可选 offset 硬上限（suspend_d 专用）：达到即提前停止并返回 true，调用方据此降级策略。</li>
 * </ul>
 *
 * <p>纯类，由 {@link IngestJobService} 手工装配（拉取细节不暴露为 Spring 面）。
 */
public class TablePageFetcher {

    private static final Logger log = LoggerFactory.getLogger(TablePageFetcher.class);

    /** 一次带 offset 上限保护的分页结果：行集 + 是否因超限提前停止。 */
    public record PageFetchResult(List<Map<String, Object>> rows, boolean offsetExceeded) {
    }

    private final TushareClient client;
    private final IngestProperties props;

    public TablePageFetcher(TushareClient client, IngestProperties props) {
        this.client = client;
        this.props = props;
    }

    /** 拉全所有页（区间必须已按行数估算切片，否则可能撞 offset≤100000 上限）。 */
    public List<Map<String, Object>> fetchAll(TableDef def, Map<String, Object> baseParams, AtomicLong fetched) {
        List<Map<String, Object>> all = new ArrayList<>();
        forEachPage(def, baseParams, fetched, all::addAll);
        return all;
    }

    /** 标准 offset 分页：每页回调；超过 MAX_PAGES 告警停止（不空转）。 */
    public void forEachPage(TableDef def, Map<String, Object> baseParams, AtomicLong fetched,
                            Consumer<List<Map<String, Object>>> pageConsumer) {
        forEachPage(def, baseParams, fetched, 0, pageConsumer);
    }

    /**
     * 标准 offset 分页的统一实现：每页回调；{@code offsetLimit > 0} 时 offset 达到上限提前停止并返回 true；
     * MAX_PAGES 保护只告警不抛错。
     */
    public boolean forEachPage(TableDef def, Map<String, Object> baseParams, AtomicLong fetched,
                               int offsetLimit, Consumer<List<Map<String, Object>>> pageConsumer) {
        int offset = 0;
        int pageSize = Math.max(1, def.pageSize());
        int maxPages = Math.max(1, def.maxPages());
        for (int page = 0; page < maxPages; page++) {
            if (offsetLimit > 0 && offset >= offsetLimit) {
                return true;
            }
            Map<String, Object> params = new LinkedHashMap<>(baseParams);
            params.put("offset", String.valueOf(offset));
            params.put("limit", String.valueOf(pageSize));
            List<Map<String, Object>> rows = client.call(def.apiName(), params, def.fields());
            fetched.addAndGet(rows.size());
            if (!rows.isEmpty()) {
                pageConsumer.accept(rows);
            }
            if (rows.size() < pageSize) {
                return false;
            }
            offset += pageSize;
        }
        log.warn("分页达到 MAX_PAGES={} 保护，停止翻页 table={}（可能仍有数据未拉全）", maxPages, def.tableName());
        return false;
    }

    /** 带 offset 上限保护的分页（suspend_d 降级判断用）。 */
    public PageFetchResult fetchWithOffsetLimit(TableDef def, Map<String, Object> baseParams, AtomicLong fetched) {
        List<Map<String, Object>> all = new ArrayList<>();
        boolean offsetExceeded = forEachPage(def, baseParams, fetched, props.getSuspendOffsetLimit(), all::addAll);
        return new PageFetchResult(all, offsetExceeded);
    }
}
