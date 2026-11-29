package com.arthur.refineloop.data.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * S0 数据就绪门禁的覆盖度检查（固定表、固定列的类型化查询）。
 *
 * <p>只回答「某交易日的关键行情表是否有数据」，供 {@code DataReadinessGate} 判定整线是否放行；
 * 深度质量校验仍属 {@code tushare.quality} 质量门职责，这里不重复。
 */
@Mapper
public interface PipelineReadinessMapper {

    /** 个股日线当日行数（daily）。 */
    @Select("SELECT COUNT(*) FROM daily WHERE trade_date = #{tradeDate}")
    long countDaily(@Param("tradeDate") String tradeDate);

    /** 每日指标当日行数（daily_basic，S1 估值/市值过滤的输入）。 */
    @Select("SELECT COUNT(*) FROM daily_basic WHERE trade_date = #{tradeDate}")
    long countDailyBasic(@Param("tradeDate") String tradeDate);

    /** 复权因子当日行数（adj_factor，判断行情起点的必要输入）。 */
    @Select("SELECT COUNT(*) FROM adj_factor WHERE trade_date = #{tradeDate}")
    long countAdjFactor(@Param("tradeDate") String tradeDate);

    /** 指数日线当日行数（index_daily，基准/行业指数）。 */
    @Select("SELECT COUNT(*) FROM index_daily WHERE trade_date = #{tradeDate} AND ts_code = #{tsCode}")
    long countIndexDaily(@Param("tradeDate") String tradeDate, @Param("tsCode") String tsCode);
}
