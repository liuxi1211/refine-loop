package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.FinaAuditEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code fina_audit} 的只读查询：{@code screen_financial_redflag} 的审计非标口径。
 *
 * <p>「最新一期审计意见」= 按 {@code (end_date, ann_date)} 降序的第一行——在 SQL 里对每只股票
 * 取最新需要窗口函数（SQLite 可用但难审阅），这里返回降序全量、由调用方取每只股票的首行，
 * 单页 ≤50 只的行数（年频数据约 50 行）完全可接受。只读，不用于写入。
 */
@Mapper
public interface FinaAuditMapper {

    /**
     * 某一页标的的全部审计意见行（按 ts_code, end_date DESC, ann_date DESC）。
     *
     * @param tsCodes 页内股票代码（非空，建议 ≤50 个）
     * @return 降序行，调用方按 ts_code 分组取首行
     */
    @Select("<script>"
            + "SELECT ts_code, end_date, ann_date, audit_result "
            + "FROM fina_audit "
            + "WHERE ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY ts_code, end_date DESC, ann_date DESC"
            + "</script>")
    List<FinaAuditEntity> selectByCodes(@Param("tsCodes") List<String> tsCodes);

    /**
     * 覆盖率查询：报告期在 {@code sinceDate}（含）之后有审计记录的代码集合。
     *
     * <p>供「部分覆盖降级」判定：池内代码不在此集合 → 该标的的审计检查无法执行（partial）。
     */
    @Select("<script>"
            + "SELECT DISTINCT ts_code FROM fina_audit "
            + "WHERE end_date &gt;= #{sinceDate} AND ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach>"
            + "</script>")
    List<String> selectCodesWithData(@Param("tsCodes") List<String> tsCodes,
                                     @Param("sinceDate") String sinceDate);
}
