package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.FinaMainbzEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code fina_mainbz} 的只读查询：{@code interpret_business_overview} 的主营业务构成口径。
 *
 * <p>该接口按报告期整块披露（一行 = 一个主营项目），且只有最近若干报告期有数据；
 * 「最近两个报告期」由 {@link #selectRecentPeriods} 先取期次、再按期次整块取行，
 * 避免 LIMIT 截断把某一期的行切一半。只读，不用于写入。
 */
@Mapper
public interface FinaMainbzMapper {

    /**
     * 某标的在报告期 {@code endDate}（含）之前最近的 N 个<b>有数据</b>的报告期，降序。
     *
     * @param tsCode   股票代码
     * @param endDate  报告期上限（含），通常取 FactBundle 的 trade_date
     * @param limit    期数上限（如 2 = 最近期 + 上一期）
     * @return 报告期列表，按 end_date 降序；无数据返回空表
     */
    @Select("SELECT DISTINCT end_date FROM fina_mainbz "
            + "WHERE ts_code = #{tsCode} AND end_date <= #{endDate} "
            + "ORDER BY end_date DESC LIMIT #{limit}")
    List<String> selectRecentPeriods(@Param("tsCode") String tsCode,
                                     @Param("endDate") String endDate,
                                     @Param("limit") int limit);

    /**
     * 某标的某几个报告期的全部主营构成行（按 bz_sales 降序由调用方在内存完成，SQL 保持稳定顺序）。
     *
     * @return 按 (end_date 降序, bz_item 升序) 的行
     */
    @Select("<script>"
            + "SELECT ts_code, end_date, bz_item, bz_code, bz_sales, bz_profit, bz_cost "
            + "FROM fina_mainbz "
            + "WHERE ts_code = #{tsCode} AND end_date IN "
            + "<foreach item='period' collection='periods' open='(' separator=',' close=')'>#{period}</foreach> "
            + "ORDER BY end_date DESC, bz_item"
            + "</script>")
    List<FinaMainbzEntity> selectByPeriods(@Param("tsCode") String tsCode,
                                           @Param("periods") List<String> periods);
}
