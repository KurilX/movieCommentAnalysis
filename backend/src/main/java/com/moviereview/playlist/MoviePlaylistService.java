package com.moviereview.playlist;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.moviereview.movie.AnalysisService;
import com.moviereview.movie.CommentMapper;
import com.moviereview.movie.Movie;
import com.moviereview.movie.MovieMapper;
import com.moviereview.movie.MovieService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 片单服务。
 *
 * <p><b>集合分析为什么不能循环调 movieAspects</b>：那个方法是
 * 「先查该片全部评论 ID、再按 IN 查 aspect」的双重查询。
 * 一个 8 部片的片单就是 16 条查询 —— 与 AGENTS.md 第 23 条
 * 「列表类查询禁止在循环里调单条查询」是同一类问题。
 * 这里改为一次 aspectCountsByMovie() 拿全库计数，再在内存里按片组装。
 */
@Service
@RequiredArgsConstructor
public class MoviePlaylistService {

    private final MoviePlaylistMapper playlistMapper;
    private final MoviePlaylistItemMapper itemMapper;
    private final MovieMapper movieMapper;
    private final CommentMapper commentMapper;
    private final AnalysisService analysisService;

    private static final int MAX_NAME = 100;
    private static final int MAX_DESC = 500;
    private static final int MAX_ITEMS = 50;

    // ========== 片单 CRUD ==========

    /** 我的片单列表（含条目数，一次查完，不在循环里查）。 */
    public List<Map<String, Object>> listOf(Long userId) {
        List<MoviePlaylist> lists = playlistMapper.selectList(
                new LambdaQueryWrapper<MoviePlaylist>()
                        .eq(MoviePlaylist::getUserId, userId)
                        .orderByDesc(MoviePlaylist::getUpdatedAt));

        // 一次取出这些片单的全部条目，内存里分组计数
        Map<Long, Integer> counts = new HashMap<>();
        if (!lists.isEmpty()) {
            List<Long> ids = lists.stream().map(MoviePlaylist::getId).toList();
            for (MoviePlaylistItem it : itemMapper.selectList(
                    new LambdaQueryWrapper<MoviePlaylistItem>()
                            .in(MoviePlaylistItem::getPlaylistId, ids))) {
                counts.merge(it.getPlaylistId(), 1, Integer::sum);
            }
        }

        List<Map<String, Object>> out = new ArrayList<>(lists.size());
        for (MoviePlaylist p : lists) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("name", p.getName());
            m.put("description", p.getDescription());
            m.put("itemCount", counts.getOrDefault(p.getId(), 0));
            m.put("createdAt", p.getCreatedAt());
            m.put("updatedAt", p.getUpdatedAt());
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> create(Long userId, String name, String description) {
        String n = requireName(name);
        MoviePlaylist p = new MoviePlaylist();
        p.setUserId(userId);
        p.setName(n);
        p.setDescription(trimTo(description, MAX_DESC));
        p.setCreatedAt(LocalDateTime.now());
        p.setUpdatedAt(LocalDateTime.now());
        playlistMapper.insert(p);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("name", p.getName());
        m.put("description", p.getDescription());
        m.put("itemCount", 0);
        return m;
    }

    public void update(Long userId, Long playlistId, String name, String description) {
        MoviePlaylist p = requireOwned(userId, playlistId);
        if (name != null) {
            p.setName(requireName(name));
        }
        if (description != null) {
            p.setDescription(trimTo(description, MAX_DESC));
        }
        p.setUpdatedAt(LocalDateTime.now());
        playlistMapper.updateById(p);
    }

    /** 删除片单及其全部条目（单事务，避免留下孤儿条目）。 */
    @Transactional
    public void delete(Long userId, Long playlistId) {
        requireOwned(userId, playlistId);
        itemMapper.delete(new LambdaQueryWrapper<MoviePlaylistItem>()
                .eq(MoviePlaylistItem::getPlaylistId, playlistId));
        playlistMapper.deleteById(playlistId);
    }

    public void addItem(Long userId, Long playlistId, String movieId) {
        requireOwned(userId, playlistId);
        if (movieId == null || movieId.isBlank()) {
            throw new IllegalArgumentException("movieId 不能为空");
        }
        if (movieMapper.selectById(movieId) == null) {
            throw new IllegalArgumentException("影片不存在：" + movieId);
        }
        Long count = itemMapper.selectCount(
                new LambdaQueryWrapper<MoviePlaylistItem>()
                        .eq(MoviePlaylistItem::getPlaylistId, playlistId));
        if (count >= MAX_ITEMS) {
            throw new IllegalArgumentException("片单最多 " + MAX_ITEMS + " 部影片");
        }
        Long dup = itemMapper.selectCount(
                new LambdaQueryWrapper<MoviePlaylistItem>()
                        .eq(MoviePlaylistItem::getPlaylistId, playlistId)
                        .eq(MoviePlaylistItem::getMovieId, movieId));
        if (dup > 0) {
            throw new IllegalArgumentException("该影片已在片单中");
        }

        MoviePlaylistItem it = new MoviePlaylistItem();
        it.setPlaylistId(playlistId);
        it.setMovieId(movieId);
        it.setSortOrder(count.intValue());
        it.setCreatedAt(LocalDateTime.now());
        itemMapper.insert(it);

        touch(playlistId);
    }

    public void removeItem(Long userId, Long playlistId, String movieId) {
        requireOwned(userId, playlistId);
        itemMapper.delete(new LambdaQueryWrapper<MoviePlaylistItem>()
                .eq(MoviePlaylistItem::getPlaylistId, playlistId)
                .eq(MoviePlaylistItem::getMovieId, movieId));
        touch(playlistId);
    }

    // ========== 集合分析 ==========

    /**
     * 片单详情 + 集合分析。
     *
     * 返回：片单基本信息、每部片的五维与好评率、集合层面的汇总。
     */
    public Map<String, Object> detail(Long userId, Long playlistId) {
        MoviePlaylist p = requireOwned(userId, playlistId);

        List<MoviePlaylistItem> items = itemMapper.selectList(
                new LambdaQueryWrapper<MoviePlaylistItem>()
                        .eq(MoviePlaylistItem::getPlaylistId, playlistId)
                        .orderByAsc(MoviePlaylistItem::getSortOrder)
                        .orderByAsc(MoviePlaylistItem::getId));

        List<Map<String, Object>> movies = assembleMovies(
                items.stream().map(MoviePlaylistItem::getMovieId).toList());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", p.getId());
        out.put("name", p.getName());
        out.put("description", p.getDescription());
        out.put("createdAt", p.getCreatedAt());
        out.put("updatedAt", p.getUpdatedAt());
        out.put("movies", movies);
        out.put("summary", summarize(movies));
        return out;
    }

    /** 片单报告用的数据（与 detail 同构，供 PdfReportService 使用）。 */
    public Map<String, Object> forReport(Long userId, Long playlistId) {
        return detail(userId, playlistId);
    }

    /**
     * 把一组 movieId 组装成「每部片一行」的数据。
     *
     * 查询次数固定为 4：影片、条目、好评统计、全库维度计数。
     * 与影片数量无关 —— 这是这个方法存在的全部意义。
     */
    List<Map<String, Object>> assembleMovies(List<String> movieIds) {
        if (movieIds == null || movieIds.isEmpty()) {
            return List.of();
        }

        Map<String, Movie> movieById = new HashMap<>();
        for (Movie m : movieMapper.selectBatchIds(movieIds)) {
            movieById.put(m.getId(), m);
        }

        Map<String, CommentMapper.RatingStat> stats = new HashMap<>();
        for (CommentMapper.RatingStat s : commentMapper.ratingStats()) {
            stats.put(s.getMovieId(), s);
        }

        // 一次拿到全库「影片 × 维度」计数，再按片取用（不做逐片查询）
        Map<String, Map<String, Map<String, Object>>> cellsByMovie = new HashMap<>();
        for (var row : analysisService.aspectCountsRaw()) {
            int total = row.getTotal() == null ? 0 : row.getTotal().intValue();
            int pos = row.getPositive() == null ? 0 : row.getPositive().intValue();
            int neg = row.getNegative() == null ? 0 : row.getNegative().intValue();
            int neu = Math.max(0, total - pos - neg);
            Map<String, Object> cell = new LinkedHashMap<>();
            cell.put("sampleCount", total);
            cell.put("positiveCount", pos);
            cell.put("neutralCount", neu);
            cell.put("negativeCount", neg);
            cell.put("smoothedScore", AnalysisService.smoothedScore(pos, total));
            cell.put("sufficientData", com.moviereview.aspect.AspectAggregate.sufficientData(total));
            cellsByMovie.computeIfAbsent(row.getMovieId(), k -> new HashMap<>())
                    .put(row.getAspectName(), cell);
        }

        // 维度顺序与展示口径一致（AnalysisService.DISPLAYED_ASPECTS）
        List<String> dims = analysisService.displayedAspects();

        List<Map<String, Object>> out = new ArrayList<>(movieIds.size());
        for (String id : movieIds) {
            Movie m = movieById.get(id);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("movieId", id);
            row.put("available", m != null);
            row.put("title", m == null ? null : m.getTitle());
            row.put("posterUrl", m == null ? null : m.getPosterUrl());
            row.put("commentCount", m == null || m.getCommentCount() == null ? 0 : m.getCommentCount());
            row.put("positiveRate", positiveRateOf(stats.get(id)));

            Map<String, Map<String, Object>> cells = new LinkedHashMap<>();
            Map<String, Map<String, Object>> got = cellsByMovie.getOrDefault(id, Map.of());
            for (String d : dims) {
                cells.put(d, got.getOrDefault(d, emptyCell()));
            }
            row.put("aspects", cells);
            out.add(row);
        }
        return out;
    }

    /**
     * 集合层面的汇总。
     *
     * 刻意给出「有多少维度的样本够」这个数字 —— 片单的价值之一是回答
     * 「我关心的这批片子，数据够不够支撑结论」，这比单纯罗列分数有用。
     */
    private Map<String, Object> summarize(List<Map<String, Object>> movies) {
        List<Map<String, Object>> alive = movies.stream()
                .filter(m -> Boolean.TRUE.equals(m.get("available")))
                .toList();

        int insufficientCells = 0;
        int totalCells = 0;
        Map<String, Integer> perDimInsufficient = new LinkedHashMap<>();
        Map<String, Double> perDimSum = new LinkedHashMap<>();
        Map<String, Integer> perDimCount = new LinkedHashMap<>();

        for (Map<String, Object> m : alive) {
            @SuppressWarnings("unchecked")
            Map<String, Map<String, Object>> asp = (Map<String, Map<String, Object>>) m.get("aspects");
            for (Map.Entry<String, Map<String, Object>> e : asp.entrySet()) {
                Map<String, Object> c = e.getValue();
                int n = (Integer) c.get("sampleCount");
                totalCells++;
                if (!Boolean.TRUE.equals(c.get("sufficientData"))) {
                    insufficientCells++;
                    perDimInsufficient.merge(e.getKey(), 1, Integer::sum);
                }
                if (n > 0) {
                    perDimSum.merge(e.getKey(), (Double) c.get("smoothedScore"), Double::sum);
                    perDimCount.merge(e.getKey(), 1, Integer::sum);
                }
            }
        }

        // 各维度在片单内的均分（只算有提及的片）
        Map<String, Double> dimAvg = new LinkedHashMap<>();
        for (Map.Entry<String, Double> e : perDimSum.entrySet()) {
            int c = perDimCount.getOrDefault(e.getKey(), 0);
            dimAvg.put(e.getKey(), c == 0 ? 0.0 : round1(e.getValue() / c));
        }

        // 片单内最强/最弱的维度
        String strongest = null;
        String weakest = null;
        double max = -1;
        double min = 101;
        for (Map.Entry<String, Double> e : dimAvg.entrySet()) {
            if (e.getValue() > max) {
                max = e.getValue();
                strongest = e.getKey();
            }
            if (e.getValue() < min) {
                min = e.getValue();
                weakest = e.getKey();
            }
        }

        double avgRate = alive.stream()
                .mapToDouble(m -> (Double) m.get("positiveRate"))
                .average().orElse(0);

        Map<String, Object> s = new LinkedHashMap<>();
        s.put("movieCount", movies.size());
        s.put("availableCount", alive.size());
        s.put("avgPositiveRate", round1(avgRate * 100) / 100);
        s.put("totalCells", totalCells);
        s.put("insufficientCells", insufficientCells);
        s.put("dimAvg", dimAvg);
        s.put("dimInsufficient", perDimInsufficient);
        s.put("strongestDim", strongest);
        s.put("weakestDim", weakest);
        s.put("strongestScore", strongest == null ? 0.0 : dimAvg.get(strongest));
        s.put("weakestScore", weakest == null ? 0.0 : dimAvg.get(weakest));
        return s;
    }

    // ========== 内部工具 ==========

    private void touch(Long playlistId) {
        MoviePlaylist p = playlistMapper.selectById(playlistId);
        if (p != null) {
            p.setUpdatedAt(LocalDateTime.now());
            playlistMapper.updateById(p);
        }
    }

    /**
     * 取片单并校验归属。
     *
     * 用「不存在」而不是「无权限」回应他人片单：区分这两种情况等于告诉
     * 攻击者「这个 id 存在」。片单是私有数据，统一 404 更合适。
     */
    private MoviePlaylist requireOwned(Long userId, Long playlistId) {
        MoviePlaylist p = playlistMapper.selectById(playlistId);
        if (p == null || !p.getUserId().equals(userId)) {
            throw new PlaylistNotFoundException("片单不存在");
        }
        return p;
    }

    private String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("片单名不能为空");
        }
        String n = name.trim();
        if (n.length() > MAX_NAME) {
            throw new IllegalArgumentException("片单名不能超过 " + MAX_NAME + " 字");
        }
        return n;
    }

    private String trimTo(String s, int max) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static Map<String, Object> emptyCell() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("sampleCount", 0);
        c.put("positiveCount", 0);
        c.put("neutralCount", 0);
        c.put("negativeCount", 0);
        c.put("smoothedScore", 50.0);
        c.put("sufficientData", false);
        return c;
    }

    private static double positiveRateOf(CommentMapper.RatingStat stat) {
        if (stat == null || stat.getTotal() == null || stat.getTotal() == 0) {
            return 0.0;
        }
        long positive = stat.getPositive() == null ? 0 : stat.getPositive();
        return (double) positive / stat.getTotal();
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
