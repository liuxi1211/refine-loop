package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.DailyBarEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code daily}（+{@code adj_factor}）的只读查询：T13 日线类计算单元的固定取数路径。
 *
 * <p>不变量（沿 {@link DailyBasicMapper}）：
 * <ul>
 *   <li>只读：写入仍走 {@code TushareTableMapper} 的幂等 upsert；</li>
 *   <li>窗口查询必须按 {@code ts_code} 传页内代码集合（≤ {@code PAGE_SIZE}），禁止一次性读全市场历史；</li>
 *   <li>结果按 {@code (ts_code, trade_date)} 升序，调用方据此顺序聚合。</li>
 * </ul>
 *
 * <p>复权口径：{@code selectWindow} 用 {@code LEFT JOIN adj_factor} 带回复权因子，
 * 「是否复权、缺因子如何降级」由调用方决定——{@code calc_trend_strength} 用后复权价
 * （{@code close × adj_factor}），{@code calc_key_levels} 用未复权价（忽略因子列）。
 */
@Mapper
public interface DailyMapper {

    /**
     * 某一页标的在 {@code [startDate, endDate]} 窗口内的日线序列（含复权因子，可能为 null）。
     *
     * @param tsCodes   页内股票代码（非空，建议 ≤50 个）
     * @param startDate 窗口起（含）{@code yyyyMMdd}
     * @param endDate   窗口止（含）{@code yyyyMMdd}
     * @return 按 (ts_code, trade_date) 升序的行
     */
    @Select("<script>"
            + "SELECT d.ts_code, d.trade_date, d.open, d.high, d.low, d.close, d.pre_close, d.amount, "
            + "a.adj_factor AS adj_factor "
            + "FROM daily d "
            + "LEFT JOIN adj_factor a ON a.ts_code = d.ts_code AND a.trade_date = d.trade_date "
            + "WHERE d.trade_date &gt;= #{startDate} AND d.trade_date &lt;= #{endDate} "
            + "AND d.ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY d.ts_code, d.trade_date"
            + "</script>")
    List<DailyBarEntity> selectWindow(@Param("tsCodes") List<String> tsCodes,
                                      @Param("startDate") String startDate,
                                      @Param("endDate") String endDate);

    /**
     * 某一交易日（整池横截面）的成交额——只供 {@code screen_universe_baseline} 的当日流动性过滤。
     *
     * <p>单日全市场约 5000~5500 行，属可接受的单日横截面读数（同 {@code DailyBasicMapper.selectByTradeDate}
     * 的口径）；历史序列绝不允许这样读。
     *
     * @param tradeDate 交易日 {@code yyyyMMdd}
     * @return 当日全部行（按 ts_code 升序）
     */
    @Select("SELECT ts_code, trade_date, amount FROM daily "
            + "WHERE trade_date = #{tradeDate} ORDER BY ts_code")
    List<DailyBarEntity> selectByTradeDate(@Param("tradeDate") String tradeDate);
}
