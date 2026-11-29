package com.arthur.refineloop.pipeline.runner;

import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.common.ApiException;
import com.arthur.refineloop.data.mapper.TushareLookupMapper;
import com.arthur.refineloop.pipeline.PipelineErrorCode;
import com.arthur.refineloop.pipeline.dsl.StageDefinition;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 标的池推导与池收缩快照：标的池是一等公民，收缩过程本身是流水线的可解释叙事。
 *
 * <p><b>池变更权</b>：只有 {@code screen_*} 单元可改变池成员，{@code calc_*} 单元只附加事实。
 * 阶段输出池 = 输入池经本阶段全部 screen 单元过滤（逐标的 payload 布尔字段 {@code passed}
 * 均为 true 才留池）；无 screen 单元的阶段输出池 = 输入池。
 */
@Slf4j
public class PoolManager {

    /** 全市场初始池名。 */
    public static final String UNIVERSE = "UNIVERSE";

    private final TushareLookupMapper lookupMapper;

    public PoolManager(TushareLookupMapper lookupMapper) {
        this.lookupMapper = lookupMapper;
    }

    /** 全市场初始池（stock_basic 在市清单）。 */
    public StockPool universe() {
        return StockPool.of(UNIVERSE, lookupMapper.selectListedStockCodes());
    }

    /** 最近一个已开盘的交易日（定时触发的默认 tradeDate）。 */
    public String latestOpenTradeDate(String today) {
        String lookback = String.valueOf(Integer.parseInt(today) - 10000);
        List<String> openDates = lookupMapper.selectSseOpenTradeDates(lookback, today);
        if (openDates.isEmpty()) {
            throw ApiException.of(PipelineErrorCode.INVALID_DEFINITION,
                    "交易日历中近 100 天没有开盘日，无法确定默认交易日");
        }
        return openDates.get(openDates.size() - 1);
    }

    /**
     * 推导阶段输出池。
     *
     * @param stage   阶段定义
     * @param input   输入池
     * @param facts   本阶段全部单元产出的事实（本次 run）
     * @return 输出池 + 池收缩快照（写 run.pool_meta）
     */
    public Derivation derive(StageDefinition stage, StockPool input, List<FactResult> facts) {
        Set<String> screenUnits = stage.units().stream()
                .map(spec -> spec.unitId())
                .filter(unitId -> unitId.startsWith("screen_"))
                .collect(Collectors.toUnmodifiableSet());
        if (screenUnits.isEmpty()) {
            return new Derivation(input, new PoolSnapshot(stage.stageId(), input.name(),
                    input.size(), input.size(), List.of()));
        }
        Map<String, Set<String>> passedUnitsByStock = new LinkedHashMap<>();
        for (FactResult fact : facts) {
            if (!screenUnits.contains(fact.unitId()) || !isPassed(fact)) {
                continue;
            }
            passedUnitsByStock.computeIfAbsent(fact.tsCode(), key -> new java.util.LinkedHashSet<>())
                    .add(fact.unitId());
        }
        List<String> kept = input.tsCodes().stream()
                .filter(tsCode -> passedUnitsByStock.getOrDefault(tsCode, Set.of()).containsAll(screenUnits))
                .toList();
        StockPool output = StockPool.of(input.name() + ">" + stage.stageId(), kept);
        PoolSnapshot snapshot = new PoolSnapshot(stage.stageId(), output.name(),
                input.size(), kept.size(), List.copyOf(screenUnits));
        log.info("[pipeline] 池收缩 stage={} {} -> {}（剔除 {}）screen={}",
                stage.stageId(), input.size(), kept.size(), input.size() - kept.size(), screenUnits);
        return new Derivation(output, snapshot);
    }

    /** screen 单元的「通过」约定：payload 布尔字段 passed == true。 */
    private boolean isPassed(FactResult fact) {
        Object passed = fact.payload().get("passed");
        return Boolean.TRUE.equals(passed);
    }

    /**
     * 池推导结果。
     *
     * @param pool     输出池
     * @param snapshot 快照（序列化后记入 pipeline_run.pool_meta）
     */
    public record Derivation(StockPool pool, PoolSnapshot snapshot) {
    }

    /**
     * 池收缩快照（单阶段）。
     *
     * @param stageId     阶段 id
     * @param poolName    输出池名
     * @param inCount     输入数量
     * @param keptCount   留池数量
     * @param screenUnits 参与过滤的 screen 单元
     */
    public record PoolSnapshot(String stageId, String poolName, int inCount, int keptCount,
                               List<String> screenUnits) {

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("stage", stageId);
            map.put("pool", poolName);
            map.put("in", inCount);
            map.put("kept", keptCount);
            map.put("removed", inCount - keptCount);
            map.put("screenUnits", screenUnits);
            return map;
        }
    }
}
