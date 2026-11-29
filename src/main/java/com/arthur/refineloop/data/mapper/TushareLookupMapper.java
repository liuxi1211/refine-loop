package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.JudgmentPriceEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 数据接入所需的「维表查找」查询（固定表、固定列，类型化 Mapper）。
 *
 * <p>与 {@link TushareTableMapper}（41 张镜像表的动态 SQL）分工：这里只放业务语义明确的固定查询，
 * SQL 可在编译期审阅；动态表/列一律走 Provider。
 */
@Mapper
public interface TushareLookupMapper {

    /** SSE 交易日列表（trade_cal）。 */
    @Select("SELECT cal_date FROM trade_cal WHERE exchange = 'SSE' AND is_open = '1' "
            + "AND cal_date >= #{start} AND cal_date <= #{end} ORDER BY cal_date")
    List<String> selectSseOpenTradeDates(@Param("start") String start, @Param("end") String end);

    /** 任意交易所的交易日列表（SSE 缺失时兜底）。 */
    @Select("SELECT DISTINCT cal_date FROM trade_cal WHERE is_open = '1' "
            + "AND cal_date >= #{start} AND cal_date <= #{end} ORDER BY cal_date")
    List<String> selectAnyOpenTradeDates(@Param("start") String start, @Param("end") String end);

    /** 在市股票清单（stock_basic.list_status = 'L'），per-stock 策略的股票池。 */
    @Select("SELECT ts_code FROM stock_basic WHERE list_status = 'L' ORDER BY ts_code")
    List<String> selectListedStockCodes();

    /** 指数清单（index_basic），per-index 策略（index_daily / index_weight）的代码来源。 */
    @Select("SELECT ts_code FROM index_basic ORDER BY ts_code")
    List<String> selectIndexCodes();

    /** L1 行业代码清单（sw_industry），index_member_all 按 L1 循环拉取。 */
    @Select("SELECT index_code FROM sw_industry WHERE level = 'L1' ORDER BY index_code")
    List<String> selectL1IndustryCodes();

    /** 股票名称（stock_basic）；未知代码返回 null（自选股写入时做名称快照）。 */
    @Select("SELECT name FROM stock_basic WHERE ts_code = #{tsCode} LIMIT 1")
    String selectStockName(@Param("tsCode") String tsCode);

    /** 判断起点：个股不复权 close + 当日复权因子；缺任一行即返回 null。 */
    @Select("SELECT d.close AS close, a.adj_factor AS adjFactor FROM daily d "
            + "JOIN adj_factor a ON a.ts_code = d.ts_code AND a.trade_date = d.trade_date "
            + "WHERE d.ts_code = #{tsCode} AND d.trade_date = #{tradeDate} LIMIT 1")
    JudgmentPriceEntity selectJudgmentStockPrice(@Param("tsCode") String tsCode,
                                                  @Param("tradeDate") String tradeDate);

    /** 判断起点：基准指数 close；指数不做复权，adjFactor 固定 1。 */
    @Select("SELECT close, 1 AS adjFactor FROM index_daily "
            + "WHERE ts_code = #{indexCode} AND trade_date = #{tradeDate} LIMIT 1")
    JudgmentPriceEntity selectJudgmentIndexPrice(@Param("indexCode") String indexCode,
                                                  @Param("tradeDate") String tradeDate);

    /**
     * 某一交易日的停牌股票清单（{@code suspend_type='S'} 停牌；'R' 为复牌记录）。
     *
     * <p>供 {@code screen_universe_baseline} 的当日停牌硬过滤。单日全市场停牌通常几十到几百行，
     * 一次读取属可接受的横截面量级。
     *
     * @param tradeDate 交易日 {@code yyyyMMdd}
     * @return 停牌代码（按 ts_code 升序）
     */
    @Select("SELECT ts_code FROM stock_suspend_d "
            + "WHERE trade_date = #{tradeDate} AND suspend_type = 'S' ORDER BY ts_code")
    List<String> selectSuspendedCodes(@Param("tradeDate") String tradeDate);
}
