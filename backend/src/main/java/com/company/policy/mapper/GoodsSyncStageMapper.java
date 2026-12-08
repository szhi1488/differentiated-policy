package com.company.policy.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/** 同一任务的分页暂存、按原顺序发布和清除均受任务行锁保护。 */
@Mapper
public interface GoodsSyncStageMapper {
    record Row(int pageNo, int rowNo, String skuId, String payload) {}

    @Select(
            """
        <script>
        SELECT COUNT(DISTINCT sku_id) FROM goods_sync_stage_item
        WHERE job_id = #{jobId} AND sku_id IN
          <foreach collection="skuIds" item="sku" open="(" separator="," close=")">#{sku}</foreach>
        </script>
        """)
    int countKnown(long jobId, List<String> skuIds);

    @Insert(
            """
        <script>
        INSERT INTO goods_sync_stage_item (job_id, page_no, row_no, sku_id, payload) VALUES
          <foreach collection="rows" item="row" separator=",">
            (#{jobId}, #{row.pageNo}, #{row.rowNo}, #{row.skuId}, #{row.payload})
          </foreach>
        </script>
        """)
    int insertPage(long jobId, List<Row> rows);

    @Select(
            """
        SELECT page_no, row_no, sku_id, payload FROM goods_sync_stage_item
        WHERE job_id = #{jobId} AND page_no >= #{pageNo}
          AND (page_no > #{pageNo} OR row_no > #{rowNo})
        ORDER BY page_no, row_no LIMIT #{limit}
        """)
    List<Row> nextRows(long jobId, int pageNo, int rowNo, int limit);

    @Delete("DELETE FROM goods_sync_stage_item WHERE job_id = #{jobId}")
    int discard(long jobId);
}
