package com.moviereview.user;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.moviereview.movie.CommentMapper;
import com.moviereview.movie.Movie;
import com.moviereview.movie.MovieMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 收藏服务。
 */
@Service
@RequiredArgsConstructor
public class FavoriteService {

    private final FavoriteMapper favoriteMapper;
    private final MovieMapper movieMapper;
    private final CommentMapper commentMapper;

    /**
     * 收藏电影。
     */
    public void addFavorite(Long userId, String movieId) {
        // 检查是否已收藏
        Long count = favoriteMapper.selectCount(
                new LambdaQueryWrapper<Favorite>()
                        .eq(Favorite::getUserId, userId)
                        .eq(Favorite::getMovieId, movieId));
        if (count > 0) {
            throw new IllegalArgumentException("已收藏该电影");
        }
        favoriteMapper.insert(new Favorite(userId, movieId));
    }

    /**
     * 取消收藏。
     */
    public void removeFavorite(Long userId, String movieId) {
        favoriteMapper.delete(
                new LambdaQueryWrapper<Favorite>()
                        .eq(Favorite::getUserId, userId)
                        .eq(Favorite::getMovieId, movieId));
    }

    /**
     * 查看用户的收藏列表。
     *
     * ⚠️ 直接返回 {@link Favorite} 实体是不够的 —— 它只有 movieId / userId / createdAt，
     * 前端拿不到片名与海报，「我的收藏」页面就只剩一串 ID。
     * 这里补上展示所需的字段：标题、海报、评论数、好评率。
     *
     * 性能：一次 selectBatchIds + 一次 ratingStats 聚合，不在循环里查单片（N+1）。
     */
    public List<Map<String, Object>> listFavorites(Long userId) {
        List<Favorite> favorites = favoriteMapper.selectList(
                new LambdaQueryWrapper<Favorite>()
                        .eq(Favorite::getUserId, userId)
                        .orderByDesc(Favorite::getCreatedAt));
        if (favorites.isEmpty()) {
            return List.of();
        }

        // 一次取出全部影片
        Map<String, Movie> movieById = new HashMap<>();
        for (Movie m : movieMapper.selectBatchIds(
                favorites.stream().map(Favorite::getMovieId).toList())) {
            movieById.put(m.getId(), m);
        }

        // 一次取出全库好评统计（复用已有聚合，避免逐部查）
        Map<String, CommentMapper.RatingStat> stats = new HashMap<>();
        for (CommentMapper.RatingStat s : commentMapper.ratingStats()) {
            stats.put(s.getMovieId(), s);
        }

        List<Map<String, Object>> out = new ArrayList<>(favorites.size());
        for (Favorite f : favorites) {
            Movie m = movieById.get(f.getMovieId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("movieId", f.getMovieId());
            row.put("createdAt", f.getCreatedAt());
            // 影片可能已被删（数据重置过），此时仍保留收藏记录，
            // 让前端能显示「该影片已不存在」而不是整页 500。
            row.put("title", m == null ? null : m.getTitle());
            row.put("posterUrl", m == null ? null : m.getPosterUrl());
            row.put("commentCount", m == null || m.getCommentCount() == null ? 0 : m.getCommentCount());
            row.put("positiveRate", positiveRateOf(stats.get(f.getMovieId())));
            row.put("available", m != null);
            out.add(row);
        }
        return out;
    }

    /** 好评率 = rating >= 4 的占比；无数据返回 0。口径与 MovieService 一致。 */
    private static double positiveRateOf(CommentMapper.RatingStat stat) {
        if (stat == null || stat.getTotal() == null || stat.getTotal() == 0) {
            return 0.0;
        }
        long positive = stat.getPositive() == null ? 0 : stat.getPositive();
        return (double) positive / stat.getTotal();
    }

    /**
     * 检查是否已收藏。
     */
    public boolean isFavorited(Long userId, String movieId) {
        return favoriteMapper.selectCount(
                new LambdaQueryWrapper<Favorite>()
                        .eq(Favorite::getUserId, userId)
                        .eq(Favorite::getMovieId, movieId)) > 0;
    }
}
