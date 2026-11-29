package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.StockBasicEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code stock_basic} 的只读查询：{@code screen_universe_baseline} 的 ST 识别与上市天数口径。
 *
 * <p>全市场在市清单已有 {@code TushareLookupMapper.selectListedStockCodes()}（只返回代码）；
 * 本 Mapper 服务于「按池取维表列」的第二种形态。只读，不用于写入。
 */
@Mapper
public interface StockBasicMapper {

    /**
     * 按代码集合取股票基础信息（name/list_status/list_date）。
     *
     * @param tsCodes 股票代码集合（非空，建议 ≤50 个）
     * @return 按 ts_code 升序的行；池内不存在的代码不出现在结果中
     */
    @Select("<script>"
            + "SELECT ts_code, name, list_status, list_date "
            + "FROM stock_basic "
            + "WHERE ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY ts_code"
            + "</script>")
    List<StockBasicEntity> selectByCodes(@Param("tsCodes") List<String> tsCodes);
}
