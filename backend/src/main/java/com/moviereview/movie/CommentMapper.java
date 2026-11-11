package com.moviereview.movie;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface CommentMapper extends BaseMapper<CommentEntity> {

    /**
     * 一次查出所有电影的好评率统计（替代 N+1）。
     *
     * 原实现在 MovieService.list() 里对每部电影调 positiveRate()，
     * 而 positiveRate() 会把该片**全部评论**加载进内存再 stream 统计：
     * 20 部 × 200 条 = 4000 行全量加载，只为算 20 个百分比。
     *
     * 这个查询用 SQL 聚合一次算完，返回行数 = 电影数（20 行）。
     */
    @Select("""
            SELECT movie_id                                    AS movieId,
                   COUNT(*)                                    AS total,
                   SUM(CASE WHEN rating >= 4 THEN 1 ELSE 0 END) AS positive
            FROM comment
            WHERE rating IS NOT NULL
            GROUP BY movie_id
            """)
    List<RatingStat> ratingStats();

    /** 单部电影的好评统计。 */
    @Select("""
            SELECT movie_id                                    AS movieId,
                   COUNT(*)                                    AS total,
                   SUM(CASE WHEN rating >= 4 THEN 1 ELSE 0 END) AS positive
            FROM comment
            WHERE movie_id = #{movieId} AND rating IS NOT NULL
            GROUP BY movie_id
            """)
    RatingStat ratingStatOf(@Param("movieId") String movieId);

    /**
     * 单部电影的情感分布（按星级映射口径）。
     *
     * 口径与 MovieService 原实现一致：4-5 星=正面、3 星=中性、1-2 星=负面。
     * rating 为空的评论按中性计（与原 polarityOf 的行为一致）。
     */
    @Select("""
            SELECT SUM(CASE WHEN rating >= 4 THEN 1 ELSE 0 END)  AS positive,
                   SUM(CASE WHEN rating = 3 OR rating IS NULL THEN 1 ELSE 0 END) AS neutral,
                   SUM(CASE WHEN rating < 3 THEN 1 ELSE 0 END)   AS negative
            FROM comment
            WHERE movie_id = #{movieId}
            """)
    List<Map<String, Object>> sentimentDistributionOf(@Param("movieId") String movieId);

    /** 好评统计行。字段用包装类型，避免聚合返回 null 时拆箱 NPE。 */
    class RatingStat {
        private String movieId;
        private Long total;
        private Long positive;

        public String getMovieId() {
            return movieId;
        }

        public void setMovieId(String movieId) {
            this.movieId = movieId;
        }

        public Long getTotal() {
            return total;
        }

        public void setTotal(Long total) {
            this.total = total;
        }

        public Long getPositive() {
            return positive;
        }

        public void setPositive(Long positive) {
            this.positive = positive;
        }
    }
}
