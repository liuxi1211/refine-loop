package com.arthur.refineloop.tushare.ingest.service;

import com.arthur.refineloop.data.mapper.TushareLookupMapper;
import com.arthur.refineloop.tushare.ingest.model.TableDef;
import com.arthur.refineloop.tushare.ingest.registry.TushareTableRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * per-stock / per-index 循环代码清单解析器：按注册表 {@code codeSource} 选项分流。
 *
 * <ul>
 *   <li>core_index：核心宽基（{@link TushareTableRegistry#CORE_INDEX_CODES}）+ 申万一级行业指数；</li>
 *   <li>index_basic：全量指数清单（为空时回退核心宽基）；</li>
 *   <li>sw_industry：申万一级行业指数；</li>
 *   <li>未注册 codeSource：全市场上市股票。</li>
 * </ul>
 *
 * <p>纯类，由 {@link IngestJobService} 手工装配。
 */
public class StockCodeResolver {

    private static final Logger log = LoggerFactory.getLogger(StockCodeResolver.class);

    private final TushareLookupMapper lookupMapper;

    public StockCodeResolver(TushareLookupMapper lookupMapper) {
        this.lookupMapper = lookupMapper;
    }

    /** 按注册表 codeSource 解析循环代码清单；无代码可拉时返回空列表（调用方告警跳过）。 */
    public List<String> resolve(TableDef def) {
        String source = def.codeSource().orElse(null);
        List<String> codes;
        if ("core_index".equals(source)) {
            // 核心宽基 + 申万一级行业指数：全市场 1.2w+ 指数逐只拉日线数据量不可控，只保留分析所需子集
            codes = new ArrayList<>(TushareTableRegistry.CORE_INDEX_CODES);
            for (String swCode : l1IndustryCodes()) {
                if (!codes.contains(swCode)) {
                    codes.add(swCode);
                }
            }
        } else if ("index_basic".equals(source)) {
            codes = lookupMapper.selectIndexCodes();
        } else if ("sw_industry".equals(source)) {
            codes = l1IndustryCodes();
        } else {
            codes = lookupMapper.selectListedStockCodes();
        }
        if (!codes.isEmpty()) {
            return codes;
        }
        if ("index_basic".equals(source)) {
            log.warn("index_basic 为空，回退内置核心宽基指数清单（{} 只）",
                    TushareTableRegistry.CORE_INDEX_CODES.size());
            return TushareTableRegistry.CORE_INDEX_CODES;
        }
        return List.of();
    }

    /** 申万一级行业指数代码（读取失败降级为空并告警，不让上游作业直接崩）。 */
    public List<String> l1IndustryCodes() {
        try {
            return lookupMapper.selectL1IndustryCodes();
        } catch (Exception e) {
            log.warn("读取 sw_industry L1 代码失败: {}", e.getMessage());
            return List.of();
        }
    }
}
