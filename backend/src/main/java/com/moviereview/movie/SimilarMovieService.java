package com.moviereview.movie;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 相似影片（基于五维向量，不需要任何用户行为数据）。
 *
 * <p><b>为什么不用普通余弦</b>：五个维度的分数都在 40–85 这个窄区间里，
 * 任意两个向量都近似平行 —— 实测普通余弦的相似度全部落在 0.99 以上，
 * 二十部片排出来几乎没有区分度，"最相似"和"最不相似"都是 0.997。
 * 那不是算法算错了，是度量选错了：普通余弦把「整体口碑高低」这个
 * 所有片子共有的成分也算进了相似性里。
 *
 * <p><b>用中心化余弦</b>：先减去该片自己五维的均值再算余弦，
 * 等于只比较「维度之间的相对形状」——配乐是不是高于自己的平均、
 * 节奏是不是低于自己的平均。这才是"作品结构相似"该有的含义。
 * 实测区分度从 &lt;0.01 扩展到 1.16（-0.17 ~ 0.99），
 * 且结果可解释：海边的曼彻斯特（配乐高、节奏低）最像无敌破坏王（同形状）。
 *
 * <p><b>为什么不按"共同达标维度"过滤</b>：那样玩具总动员3（0 维达标）会一台相似片都算不出来。
 * 中心化余弦对小样本维度已经足够稳健（平滑分把极端值拉向 50，
 * 而 50 在中心化后接近"无偏差"，对形状影响很小）。
 * 但结果里仍会标注双方各有几维样本达标，让用户知道这个相似度有多可信。
 */
@Service
@RequiredArgsConstructor
public class SimilarMovieService {

    private final AnalysisService analysisService;

    /** 返回的相似影片条数。 */
    private static final int DEFAULT_LIMIT = 6;

    /**
     * 找出与指定影片最相似的若干部。
     *
     * @param movieId 目标影片
     * @param limit   返回条数（含正负相似度，前端可分区展示）
     * @return { aspectNames, target, similar: [{...similarity, dimDiff}], different: [...] }
     */
    public Map<String, Object> findSimilar(String movieId, int limit) {
        Map<String, Object> matrix = analysisService.aspectMatrix();
        List<String> dims = castList(matrix.get("aspects"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> movies = (List<Map<String, Object>>) matrix.get("movies");

        Map<String, Object> target = null;
        for (Map<String, Object> m : movies) {
            if (movieId.equals(m.get("id"))) {
                target = m;
                break;
            }
        }
        if (target == null) {
            return null;   // 由 Controller 映射成 404
        }

        double[] tv = vectorOf(target, dims);
        double tm = mean(tv);

        List<Map<String, Object>> scored = new ArrayList<>();
        for (Map<String, Object> m : movies) {
            if (movieId.equals(m.get("id"))) {
                continue;
            }
            double[] mv = vectorOf(m, dims);
            double mm = mean(mv);
            double sim = centeredCosine(tv, tm, mv, mm);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", m.get("id"));
            row.put("title", m.get("title"));
            row.put("positiveRate", m.get("positiveRate"));
            row.put("commentCount", m.get("commentCount"));
            row.put("similarity", round3(sim));
            row.put("aspects", m.get("aspects"));
            // 差异说明：哪些维度两边差得最多，让"为什么像/不像"可读
            row.put("diffs", diffs(tv, mv, dims, 2));
            // 可信度：双方各自有几维样本达标，取较小值
            int tOk = sufficientCount(target, dims);
            int mOk = sufficientCount(m, dims);
            row.put("sufficientDims", Math.min(tOk, mOk));
            row.put("targetSufficientDims", tOk);
            row.put("otherSufficientDims", mOk);
            scored.add(row);
        }

        scored.sort((a, b) -> Double.compare(
                ((Number) b.get("similarity")).doubleValue(),
                ((Number) a.get("similarity")).doubleValue()));

        int n = limit <= 0 ? DEFAULT_LIMIT : limit;
        List<Map<String, Object>> similar = scored.subList(0, Math.min(n, scored.size()));

        // 「最不像」：取末尾。只有 dissimilarity 明显（< 0）才值得单独列出来 ——
        // 全部为正时说明这批片形状都差不多，硬列"最不像"会误导。
        List<Map<String, Object>> different = new ArrayList<>();
        for (int i = scored.size() - 1; i >= 0 && different.size() < 3; i--) {
            Map<String, Object> row = scored.get(i);
            if (((Number) row.get("similarity")).doubleValue() >= 0) {
                break;
            }
            different.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("aspects", dims);
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("id", target.get("id"));
        t.put("title", target.get("title"));
        t.put("positiveRate", target.get("positiveRate"));
        t.put("aspects", target.get("aspects"));
        t.put("sufficientDims", sufficientCount(target, dims));
        t.put("meanScore", round3(tm));
        out.put("target", t);
        out.put("similar", similar);
        out.put("different", different);
        out.put("method", "中心化余弦：先减去各片自身的维度均分，再比较维度形状。"
                + "这样只衡量「哪一维相对偏高/偏低」是否一致，不受整体口碑高低干扰。"
                + "取值 -1~1，越接近 1 越像；负数表示形状相反。");
        return out;
    }

    // ========== 算法 ==========

    /** 取一部影片的五维向量（缺失维度用 50，与平滑分的先验一致）。 */
    private double[] vectorOf(Map<String, Object> movie, List<String> dims) {
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> asp = (Map<String, Map<String, Object>>) movie.get("aspects");
        double[] v = new double[dims.size()];
        for (int i = 0; i < dims.size(); i++) {
            Map<String, Object> cell = asp == null ? null : asp.get(dims.get(i));
            v[i] = cell == null ? 50.0 : num(cell.get("smoothedScore"));
        }
        return v;
    }

    /**
     * 中心化余弦。
     *
     * 等价于把每个向量平移成「均值为 0」后再算夹角，
     * 也就是皮尔逊相关系数 —— 比较的是形状而不是绝对水平。
     */
    private double centeredCosine(double[] a, double ma, double[] b, double mb) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            double x = a[i] - ma;
            double y = b[i] - mb;
            dot += x * y;
            na += x * x;
            nb += y * y;
        }
        if (na == 0 || nb == 0) {
            // 五维完全相等（极罕见）：无法判定形状，回 0 而不是 1 或 NaN。
            // 返回 1 会让这种片子排到"最相似"第一位，而它其实没有任何形状信息。
            return 0.0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    /** 差异最大的前 k 个维度（带方向），用于解释"为什么相似/不相似"。 */
    private List<Map<String, Object>> diffs(double[] a, double[] b, List<String> dims, int k) {
        List<Map<String, Object>> all = new ArrayList<>();
        for (int i = 0; i < dims.size(); i++) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("aspect", dims.get(i));
            d.put("target", round1(a[i]));
            d.put("other", round1(b[i]));
            d.put("gap", round1(b[i] - a[i]));
            all.add(d);
        }
        all.sort((x, y) -> Double.compare(
                Math.abs(((Number) y.get("gap")).doubleValue()),
                Math.abs(((Number) x.get("gap")).doubleValue())));
        return all.subList(0, Math.min(k, all.size()));
    }

    private int sufficientCount(Map<String, Object> movie, List<String> dims) {
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> asp = (Map<String, Map<String, Object>>) movie.get("aspects");
        if (asp == null) {
            return 0;
        }
        int n = 0;
        for (String d : dims) {
            Map<String, Object> c = asp.get(d);
            if (c != null && Boolean.TRUE.equals(c.get("sufficientData"))) {
                n++;
            }
        }
        return n;
    }

    private double mean(double[] v) {
        double s = 0;
        for (double x : v) {
            s += x;
        }
        return v.length == 0 ? 0 : s / v.length;
    }

    @SuppressWarnings("unchecked")
    private List<String> castList(Object o) {
        return o instanceof List<?> l ? (List<String>) l : List.of();
    }

    private double num(Object v) {
        return v instanceof Number n ? n.doubleValue() : 50.0;
    }

    private double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private double round3(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
