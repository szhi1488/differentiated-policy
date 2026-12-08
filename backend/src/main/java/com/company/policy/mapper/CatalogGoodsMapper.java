package com.company.policy.mapper;

import com.company.policy.dto.CatalogGoodsQuery;
import com.company.policy.dto.CatalogOptionQuery;
import com.company.policy.entity.Brand;
import com.company.policy.entity.CatalogGoods;
import com.company.policy.entity.CatalogGoodsInsert;
import com.company.policy.entity.ColorDict;
import com.company.policy.entity.Series;
import com.company.policy.entity.Spu;
import com.company.policy.vo.ApplicantCatalogResponse;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CatalogGoodsMapper {
    @Select("SELECT id, name, created_at FROM brand WHERE name = #{name} FOR UPDATE")
    Brand lockBrand(String name);

    @Insert("INSERT INTO brand (name) VALUES (#{name})")
    int insertBrand(String name);

    @Select(
            "SELECT id, brand_id, name, created_at FROM series WHERE brand_id = #{brand} AND name ="
                    + " #{name} FOR UPDATE")
    Series lockSeries(long brand, String name);

    @Insert("INSERT INTO series (brand_id, name) VALUES (#{brand}, #{name})")
    int insertSeries(long brand, String name);

    @Select("SELECT id FROM series WHERE id = #{series} AND brand_id = #{brand} FOR UPDATE")
    Long lockSeriesBinding(long brand, long series);

    @Select(
            """
            SELECT p.id, p.series_id, s.name AS series_name FROM spu p
            JOIN series s ON s.id = p.series_id AND s.brand_id = p.brand_id
            WHERE p.brand_id = #{brand} AND p.name = #{name}
            FOR UPDATE
            """)
    Model lockModel(long brand, String name);

    @Insert(
            """
            INSERT INTO spu (brand_id, series_id, name)
            VALUES (#{brandId}, #{seriesId}, #{name})
            """)
    int insertModel(Spu model);

    @Select("SELECT id, color_name FROM color_dict WHERE color_name = #{name} FOR UPDATE")
    ColorDict lockColor(String name);

    @Insert("INSERT INTO color_dict (color_name) VALUES (#{name})")
    int insertColor(String name);

    @Select(
            """
            <script>
            SELECT id FROM goods
            WHERE spu_id = #{spu} AND ram = #{ram} AND rom = #{rom} AND color_id = #{color}
            <if test="excludedId != null">AND id != #{excludedId}</if>
            ORDER BY id LIMIT 1 FOR UPDATE
            </script>
            """)
    Long lockDuplicateGoods(long spu, String ram, String rom, long color, Long excludedId);

    @Select(
            "SELECT id,status,spu_id,ram,rom,color_id,goods_name,policy_name FROM goods WHERE"
                    + " id=#{id} FOR UPDATE")
    Match lockMappedGoods(long id);

    @Insert(
            """
INSERT INTO goods (sku_id, product_no, brand_id, series_id, spu_id, goods_name, policy_name,
                   ram, rom, color_id, status)
VALUES (#{skuId,jdbcType=VARCHAR}, #{productNo}, #{brandId}, #{seriesId}, #{spuId}, #{goodsName}, #{policyName,jdbcType=VARCHAR},
        #{ram}, #{rom}, #{colorId}, #{status})
""")
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    int insertGoods(CatalogGoodsInsert entry);

    @Update(
            """
            UPDATE goods SET goods_name = #{name}, policy_name = #{policyName,jdbcType=VARCHAR},
                             status = COALESCE(status, #{initialStatus})
            WHERE id = #{id}
            """)
    int syncSourceNames(long id, String name, String policyName, int initialStatus);

    @Delete("DELETE FROM goods WHERE id = #{id}")
    int delete(long id);

    @Select("SELECT id FROM goods WHERE id = #{id} FOR UPDATE")
    Long lockById(long id);

    @Select("SELECT id, sku_id FROM goods WHERE id = #{id} FOR UPDATE")
    Sku lockSku(long id);

    @Select(
            """
            SELECT item.sku_id FROM source_goods_item item
            JOIN goods g ON g.id = item.goods_id AND g.brand_id = item.catalog_brand_id
            WHERE g.id = #{id}
            """)
    String boundSourceSku(long id);

    @Update("UPDATE goods SET sku_id = #{sku,jdbcType=VARCHAR} WHERE id = #{id}")
    int updateSku(long id, String sku);

    @Select("SELECT EXISTS(SELECT 1 FROM source_goods_item WHERE goods_id = #{id})")
    boolean hasSourceMapping(long id);

    @Select("SELECT EXISTS(SELECT 1 FROM policy_goods_detail WHERE goods_id = #{id})")
    boolean hasPolicyGoodsReference(long id);

    @Update(
            """
UPDATE goods SET goods_name = #{name}, brand_id = #{brand}, series_id = #{series},
                 spu_id = #{spu}, ram = #{ram}, rom = #{rom}, color_id = #{color},
                 status = #{status,jdbcType=TINYINT}, policy_name = #{policyName,jdbcType=VARCHAR}
WHERE id = #{id}
""")
    int updateGoods(
            long id,
            String name,
            long brand,
            long series,
            long spu,
            String ram,
            String rom,
            long color,
            Integer status,
            String policyName);

    @Select(
            """
SELECT b.id FROM brand b JOIN series s ON s.brand_id = b.id
WHERE s.id = #{series} AND b.name = #{brandName} AND CHAR_LENGTH(b.name) = CHAR_LENGTH(#{brandName})
""")
    Long statusBatchBrand(String brandName, long series);

    @Select(
            """
            SELECT id FROM spu WHERE brand_id = #{brand} AND series_id = #{series}
              AND name = #{modelName} AND CHAR_LENGTH(name) = CHAR_LENGTH(#{modelName})
            ORDER BY id
            """)
    List<Long> statusBatchModels(long brand, long series, String modelName);

    @Select(
            """
<script>
SELECT id, status FROM goods
WHERE brand_id = #{brand} AND series_id = #{series}
<if test="models != null">
  AND spu_id IN <foreach collection="models" item="id" open="(" separator="," close=")">#{id}</foreach>
</if>
<if test="fromStatus != null">AND status = #{fromStatus}</if>
ORDER BY id
<if test="lockRows">FOR UPDATE</if>
</script>
""")
    List<StatusBatchMember> statusBatchMembers(
            long brand, long series, List<Long> models, Integer fromStatus, boolean lockRows);

    record StatusBatchMember(long id, Integer status) {}

    @Update(
            """
            <script>UPDATE goods SET status = #{toStatus}
            WHERE (status IS NULL OR status != #{toStatus}) AND id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    int updateBatchStatus(List<Long> ids, int toStatus);

    String PRODUCT_COLUMNS =
            """
SELECT g.id, g.sku_id, g.product_no, g.goods_name, g.policy_name, g.brand_id, b.name AS brand_name,
  g.series_id, s.name AS series_name, g.spu_id, p.name AS model_name,
  g.ram, g.rom, g.color_id, c.color_name, g.status, g.updated_at
""";
    String COLUMNS =
            PRODUCT_COLUMNS + ", source.sku_id AS source_sku_id, source.goods_name AS source_name ";
    String APPLICANT_COLUMNS = PRODUCT_COLUMNS + ", NULL AS source_sku_id, NULL AS source_name ";
    String JOINED =
            """
            FROM goods g JOIN brand b ON b.id = g.brand_id
            JOIN series s ON s.id = g.series_id
            JOIN spu p ON p.id = g.spu_id
            JOIN color_dict c ON c.id = g.color_id
            """;
    String BOUND_SOURCE =
            """
            LEFT JOIN source_goods_item source ON source.goods_id = g.id
              AND source.catalog_brand_id = g.brand_id
            """;
    // 商品中心以标准商品品牌关联审核分工。无分工时分页、统计和详情都限定为空集。
    String BRAND_SCOPE =
            """
<if test="brandNames != null">
  <choose><when test="brandNames.isEmpty()">AND 1=0</when>
  <otherwise>AND g.brand_id IN (SELECT id FROM brand WHERE name IN
    <foreach collection="brandNames" item="brand" open="(" separator="," close=")">#{brand}</foreach>)
  </otherwise></choose>
</if>
""";

    @Select(
            """
<script>SELECT g.id, g.status FROM goods g
WHERE g.id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
"""
                    + BRAND_SCOPE
                    + " ORDER BY g.id <if test='lockRows'>FOR UPDATE</if></script>")
    List<StatusBatchMember> selectedStatusMembers(
            List<Long> ids, List<String> brandNames, boolean lockRows);

    // 两处 SKU 只存 ASCII 数字，中文搜索词不能传给这两列的 LOCATE。
    String FILTER =
            "<where>"
                    + BRAND_SCOPE
                    + """
  <if test="query.brandId != null">AND g.brand_id = #{query.brandId}</if>
  <if test="query.brandName != null">AND b.name = #{query.brandName}</if>
  <if test="query.seriesName != null">AND LOCATE(#{query.seriesName}, s.name) > 0</if>
  <if test="query.seriesId != null">AND g.series_id = #{query.seriesId}</if>
  <if test="query.spuId != null">AND g.spu_id = #{query.spuId}</if>
  <if test="query.ram != null">AND g.ram = #{query.ram} AND g.rom = #{query.rom}</if>
  <if test="!query.configurations.isEmpty()">
    AND
    <foreach collection="query.configurations" item="config" open="(" separator=" OR " close=")">
      (g.spu_id = #{config.spuId} AND g.ram = #{config.ram} AND g.rom = #{config.rom})
    </foreach>
  </if>
  <if test="query.modelName != null">AND LOCATE(#{query.modelName}, p.name) > 0</if>
  <if test="query.status != null">AND g.status = #{query.status}</if>
  <foreach collection="keywords" item="term">
    AND (LOCATE(#{term}, REPLACE(LOWER(g.goods_name), ' ', '')) > 0
         OR LOCATE(#{term}, REPLACE(REPLACE(LOWER(p.name), '（a）', '(a)'), ' ', '')) > 0
         OR LOCATE(#{term}, LOWER(b.name)) > 0
         OR LOCATE(#{term}, LOWER(s.name)) > 0
         OR LOCATE(#{term}, LOWER(c.color_name)) > 0
         <if test="!applicant">
         OR LOCATE(#{term}, LOWER(g.product_no)) > 0
         <if test="term.matches('[0-9]{1,19}')">
         OR LOCATE(#{term}, g.sku_id) > 0
         OR EXISTS (SELECT 1 FROM source_goods_item item
           WHERE item.goods_id = g.id AND item.catalog_brand_id = g.brand_id
             AND LOCATE(#{term}, item.sku_id) > 0)
         </if>
         </if>
    )
  </foreach>
</where>
""";

    @Select(
            "<script>"
                    + "<choose><when test='applicant'>"
                    + APPLICANT_COLUMNS
                    + "</when><otherwise>"
                    + COLUMNS
                    + "</otherwise></choose>"
                    + JOINED
                    + "<if test='!applicant'>"
                    + BOUND_SOURCE
                    + "</if>"
                    + FILTER
                    + """
                      <choose>
                        <when test="applicant">ORDER BY g.id ASC</when>
                        <when test="query.ascending">ORDER BY g.updated_at ASC, g.id ASC</when>
                        <otherwise>ORDER BY g.updated_at DESC, g.id DESC</otherwise>
                      </choose>
                      LIMIT #{size} OFFSET #{offset}
                      </script>
                      """)
    List<CatalogGoods> page(
            @Param("query") CatalogGoodsQuery query,
            @Param("keywords") List<String> keywords,
            @Param("size") int size,
            @Param("offset") long offset,
            @Param("applicant") boolean applicant,
            @Param("brandNames") List<String> brandNames);

    @Select("<script>SELECT COUNT(*) " + JOINED + FILTER + "</script>")
    long count(
            @Param("query") CatalogGoodsQuery query,
            @Param("keywords") List<String> keywords,
            @Param("applicant") boolean applicant,
            @Param("brandNames") List<String> brandNames);

    @Select(
            "<script>"
                    + APPLICANT_COLUMNS
                    + JOINED
                    + """
WHERE g.id IN
<foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
</script>
""")
    List<CatalogGoods> findForPolicy(@Param("ids") List<Long> ids);

    @Select(
            """
            <script>
            SELECT id FROM goods WHERE status = 1 AND (spu_id, ram, rom) IN
            <foreach collection="configurations" item="c" open="(" separator="," close=")">
              (#{c.spuId}, #{c.ram}, #{c.rom})
            </foreach>
            </script>
            """)
    List<Long> onSaleConfigurationGoods(List<CatalogGoodsQuery.Configuration> configurations);

    @Select(
            """
            <script>
            SELECT id FROM goods WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY id FOR UPDATE
            </script>
            """)
    List<Long> lockSelected(@Param("ids") List<Long> ids);

    String ON_SALE_GOODS =
            """
            FROM goods g
            WHERE g.status = 1
            <if test="brandId != null">AND g.brand_id = #{brandId}</if>
            <if test="seriesId != null">AND g.series_id = #{seriesId}</if>
            <if test="spuId != null">AND g.spu_id = #{spuId}</if>
            """;

    @Select(
            "<script>SELECT b.id, b.name FROM brand b WHERE EXISTS (SELECT 1 "
                    + ON_SALE_GOODS
                    + " AND g.brand_id = b.id) ORDER BY b.id</script>")
    List<ApplicantCatalogResponse.Option> onSaleBrands(CatalogOptionQuery scope);

    @Select(
            "<script>SELECT s.id, s.brand_id, s.name FROM series s WHERE EXISTS (SELECT 1 "
                    + ON_SALE_GOODS
                    + " AND g.series_id = s.id) ORDER BY s.brand_id, s.id</script>")
    List<ApplicantCatalogResponse.SeriesOption> onSaleSeries(CatalogOptionQuery scope);

    @Select(
            "<script>SELECT p.id, p.series_id, p.name FROM spu p WHERE EXISTS (SELECT 1 "
                    + ON_SALE_GOODS
                    + " AND g.spu_id = p.id) ORDER BY p.brand_id, p.series_id, p.id</script>")
    List<ApplicantCatalogResponse.ModelOption> onSaleModels(CatalogOptionQuery scope);

    @Select(
            "<script>SELECT g.spu_id, g.ram, g.rom "
                    + ON_SALE_GOODS
                    + " GROUP BY g.brand_id, g.series_id, g.spu_id, g.ram, g.rom"
                    + " ORDER BY g.brand_id, g.series_id, g.spu_id, g.ram, g.rom</script>")
    List<ApplicantCatalogResponse.Configuration> onSaleConfigurations(CatalogOptionQuery scope);

    @Select(
            """
            <script>
            SELECT DISTINCT b.id AS brand_id, b.name AS brand_name, s.id AS series_id,
                s.name AS series_name, p.id AS spu_id, p.name AS model_name, g.ram, g.rom
            """
                    + JOINED
                    + "<where>"
                    + BRAND_SCOPE
                    + """
                      </where>
                      ORDER BY brand_id, series_id, spu_id, g.ram, g.rom
                      </script>
                      """)
    List<CatalogConfiguration> subsidyConfigurations(@Param("brandNames") List<String> brandNames);

    record CatalogConfiguration(
            long brandId,
            String brandName,
            long seriesId,
            String seriesName,
            long spuId,
            String modelName,
            String ram,
            String rom) {}

    @Select(
            "<script>"
                    + COLUMNS
                    + JOINED
                    + BOUND_SOURCE
                    + " WHERE g.id = #{id} "
                    + BRAND_SCOPE
                    + "</script>")
    CatalogGoods find(long id, @Param("brandNames") List<String> brandNames);

    @Select(
            """
            <script>SELECT b.name AS brand_name, s.id AS series_id, s.name AS series_name,
                   COUNT(*) AS total,
                   COUNT(CASE WHEN g.status = 1 THEN 1 END) AS active,
                   COUNT(CASE WHEN g.status = 4 THEN 1 END) AS stopped
            FROM goods g JOIN brand b ON b.id = g.brand_id JOIN series s ON s.id = g.series_id
            <where>
            """
                    + BRAND_SCOPE
                    + """
                      </where> GROUP BY b.id, b.name, s.id, s.name ORDER BY b.id, s.id</script>
                      """)
    List<SeriesCount> seriesCounts(@Param("brandNames") List<String> brandNames);

    @Select(
            """
            <script>SELECT g.series_id, p.id AS spu_id, p.name AS model_name,
                   COUNT(*) AS total, COUNT(CASE WHEN g.status = 1 THEN 1 END) AS active
            FROM goods g JOIN spu p ON p.id = g.spu_id
            <where>
            """
                    + BRAND_SCOPE
                    + """
</where> GROUP BY g.series_id, p.id, p.name ORDER BY g.series_id, p.name, p.id</script>
""")
    List<ModelCount> modelCounts(@Param("brandNames") List<String> brandNames);

    @Select(
            "<script>SELECT DISTINCT ram, rom FROM goods g <where>"
                    + BRAND_SCOPE
                    + "</where> ORDER BY ram, rom</script>")
    List<Memory> configurations(@Param("brandNames") List<String> brandNames);

    record SeriesCount(
            String brandName,
            long seriesId,
            String seriesName,
            long total,
            long active,
            long stopped) {}

    record Memory(String ram, String rom) {}

    @Select(
            "<script>SELECT DISTINCT spu_id, ram, rom FROM goods g <where>"
                    + BRAND_SCOPE
                    + "</where> ORDER BY spu_id, ram, rom</script>")
    List<ModelConfiguration> modelConfigurations(@Param("brandNames") List<String> brandNames);

    record ModelConfiguration(long spuId, String ram, String rom) {}

    record ModelCount(long seriesId, long spuId, String modelName, long total, long active) {}

    record Model(long id, long seriesId, String seriesName) {}

    record Match(
            long id,
            Integer status,
            long spuId,
            String ram,
            String rom,
            long colorId,
            String goodsName,
            String policyName) {}

    record Sku(long id, String skuId) {}
}
