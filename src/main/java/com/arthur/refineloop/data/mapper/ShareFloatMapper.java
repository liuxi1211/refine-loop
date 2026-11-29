package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.ShareFloatEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code share_float} 的只读查询：{@code screen_financial_redflag} 的解禁口径
 * （未来 N 日解禁占比合计超阈值）。
 *
 * <p>同一标的同一解禁日可能有多行（不同 holder_name），汇总（求和）由单元逐页执行。
 * 只读，不用于写入。
 */
@Mapper
public interface ShareFloatMapper {

    /**
     * 某一页标的在解禁日 {@code [startDate, endDate]} 内的解禁行。
     *
     * @param tsCodes   页内股票代码（非空，建议 ≤50 个）
     * @param startDate 解禁日起（含）{@code yyyyMMdd}（通常 = 交易日次日，当日解禁已无法规避）
     * @param endDate   解禁日止（含）{@code yyyyMMdd}（通常 = 交易日 + 展望天数）
     * @return 按 (ts_code, float_date) 升序的行
     */
    @Select("<script>"
            + "SELECT ts_code, float_date, float_ratio "
            + "FROM share_float "
            + "WHERE float_date &gt;= #{startDate} AND float_date &lt;= #{endDate} "
            + "AND ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY ts_code, float_date"
            + "</script>")
    List<ShareFloatEntity> selectUpcoming(@Param("tsCodes") List<String> tsCodes,
                                          @Param("startDate") String startDate,
                                          @Param("endDate") String endDate);

    /**
     * 覆盖率查询：解禁日在 {@code sinceDate}（含）之后有解禁记录的代码集合。
     *
     * <p>解禁是「未来事件」型数据：既有记录最新只到过去某天也说明数据在更新，
     * 因此覆盖率看「近窗口内有任何行」而不是「未来窗口内有行」。
     */
    @Select("<script>"
            + "SELECT DISTINCT ts_code FROM share_float "
            + "WHERE float_date &gt;= #{sinceDate} AND ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach>"
            + "</script>")
    List<String> selectCodesWithData(@Param("tsCodes") List<String> tsCodes,
                                     @Param("sinceDate") String sinceDate);
}
