package com.moviereview.movie;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface CommentAspectMapper extends BaseMapper<CommentAspect> {

    /**
     * 批量插入（一条 SQL 多行 VALUES）。
     *
     * 纵表一条评论最多 6 行，4000 条评论约 24000 行，逐条插入同样拖慢重跑。
     *
     * @param list 待插入记录，非空
     * @return 受影响行数
     */
    int insertBatch(@Param("list") List<CommentAspect> list);

    /**
     * 全库「影片 × 维度」的提及与极性计数（首页维度矩阵用）。
     *
     * ⚠️ 必须一条 SQL 出全表，禁止在 Service 里循环调 movieAspects()。
     * 那是 20 次「先查该片全部评论 ID、再按 IN 查 aspect」的双重 N+1，
     * 首页一打开就要跑 40 条查询 —— 正是 2026-11 已修过的那类问题（MovieService.list 236ms）。
     * 这里用 JOIN + GROUP BY 一次返回 ≤20×6 行。
     *
     * 只统计 mentioned = 1 的行：未提及的行不该拉低维度分数的分母。
     * polarity 为 NULL 的按中性计（与 AnalysisService.movieAspects 的口径一致）。
     */
    @Select("""
            SELECT c.movie_id                                        AS movieId,
                   a.aspect_name                                     AS aspectName,
                   COUNT(*)                                          AS total,
                   SUM(CASE WHEN a.polarity = 'POSITIVE' THEN 1 ELSE 0 END) AS positive,
                   SUM(CASE WHEN a.polarity = 'NEGATIVE' THEN 1 ELSE 0 END) AS negative
            FROM comment_aspect a
            JOIN comment c ON c.id = a.comment_id
            WHERE a.mentioned = TRUE
            GROUP BY c.movie_id, a.aspect_name
            """)
    List<AspectCountRow> aspectCountsByMovie();

    /** 一个「影片 × 维度」的计数行。包装类型，避免聚合返回 null 时拆箱 NPE。 */
    class AspectCountRow {
        private String movieId;
        private String aspectName;
        private Long total;
        private Long positive;
        private Long negative;

        public String getMovieId() {
            return movieId;
        }

        public void setMovieId(String movieId) {
            this.movieId = movieId;
        }

        public String getAspectName() {
            return aspectName;
        }

        public void setAspectName(String aspectName) {
            this.aspectName = aspectName;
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

        public Long getNegative() {
            return negative;
        }

        public void setNegative(Long negative) {
            this.negative = negative;
        }
    }
}
