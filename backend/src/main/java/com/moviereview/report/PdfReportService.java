package com.moviereview.report;

import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * PDF 报告生成。
 *
 * <p><b>为什么中文必须嵌字体</b>：PDF 内置的 Helvetica / Times 只有 Latin 字形，
 * 直接写中文会得到一片空白或方块，而且<b>不报错</b> —— 生成"成功"、打开是白纸。
 * 所以必须用 {@code BaseFont.IDENTITY_H} + 一个真实的 TrueType 中文字体，并 EMBEDDED 嵌入。
 * 嵌 9MB 的 simhei 会把 PDF 撑到 9MB，但 OpenPDF 默认做子集化，
 * 实测只嵌用到的字形，成品约 26KB。
 *
 * <p><b>字体从哪来</b>：优先用项目自带字体目录，找不到回落到系统字体。
 * 不把字体打进 jar —— 9MB 二进制进仓库没意义，且 simhei 有版权限制不宜随代码分发。
 * 两者都缺时明确抛异常并说明怎么修，绝不静默生成一份空白 PDF。
 */
@Slf4j
@Service
public class PdfReportService {

    /** 依次尝试的字体路径。第一个存在且可加载的胜出。 */
    private static final List<String> FONT_CANDIDATES = List.of(
            "assets/fonts/simhei.ttf",
            "../assets/fonts/simhei.ttf",
            "C:/Windows/Fonts/simhei.ttf",
            "C:/Windows/Fonts/Deng.ttf",
            "/System/Library/Fonts/PingFang.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
    );

    /** 纸色与墨色，与前端设计系统保持一致，导出的报告和页面是同一套视觉。 */
    private static final Color INK = new Color(23, 19, 15);
    private static final Color INK_2 = new Color(74, 66, 58);
    private static final Color INK_3 = new Color(138, 127, 114);
    private static final Color RULE = new Color(217, 208, 193);
    private static final Color ACCENT = new Color(166, 48, 27);
    private static final Color PAPER_2 = new Color(239, 233, 222);

    /** 缓存的字体。每次报告都 createFont 会重复解析 9MB 字体文件，很慢。 */
    private volatile FontSet fonts;

    /** 一套字体（正文 / 小字 / 标题 / 大标题）。 */
    private record FontSet(Font body, Font small, Font h2, Font h1, Font tiny, Font mono) {}

    /**
     * 生成单部影片的分析报告。
     *
     * @param movie    影片基本信息（id/title/posterUrl 等）
     * @param dist     情感分布 {positive, neutral, negative}
     * @param advice   观影建议（ViewingAdviceService 的输出）
     * @param aspects  五维分析结果
     * @param keywords 关键词（可为空列表）
     * @param positives 好评代表（text/confidence/triggerWords）
     * @param negatives 差评代表
     * @return PDF 字节
     */
    public byte[] movieReport(Map<String, Object> movie,
                              Map<String, Integer> dist,
                              Map<String, Object> advice,
                              Map<String, Map<String, Object>> aspects,
                              List<Map<String, Object>> keywords,
                              List<Map<String, Object>> positives,
                              List<Map<String, Object>> negatives) {
        Document doc = new Document(PageSize.A4, 48, 48, 52, 48);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            PdfWriter.getInstance(doc, out);
            doc.open();
            FontSet f = fonts();

            String title = str(movie.get("title"), "未命名影片");
            // ===== 页眉 =====
            doc.add(kicker("观影分析报告 · 基于方面级情感分析", f));
            doc.add(new Paragraph(splitTitle(title).zh(), f.h1()));
            String en = splitTitle(title).en();
            if (!en.isEmpty()) {
                doc.add(new Paragraph(en, f.small()));
            }
            doc.add(rule());

            // ===== 结论条 =====
            if (advice != null && advice.get("headline") != null) {
                PdfPTable verdictTable = new PdfPTable(1);
                verdictTable.setWidthPercentage(100);
                PdfPCell cell = new PdfPCell();
                cell.setBackgroundColor(INK);
                cell.setPadding(14);
                cell.setBorder(Rectangle.NO_BORDER);

                // ⚠️ 必须显式指定白色。f.h2() 是墨色（INK），黑底上用它会得到
                // 「黑字压黑底」——文字确实画上去了，但一个字都看不见，
                // 渲染出来只是一块空黑条。第一次就是这样，排查时很容易误以为没写入内容。
                String verdictWord = verdictWord(str(advice.get("verdict"), ""));
                Paragraph vp = new Paragraph(verdictWord,
                        new Font(f.h2().getBaseFont(), 20f, Font.BOLD, Color.WHITE));
                vp.setSpacingAfter(6);
                cell.addElement(vp);

                // headline 本身以「值得一看：」开头，与上面的大字重复。
                // 去掉前缀，让大字承担结论、小字只讲依据。
                String headline = str(advice.get("headline"), "");
                int colon = headline.indexOf('：');
                if (colon > 0 && colon < 10) {
                    headline = headline.substring(colon + 1).trim();
                }
                Paragraph hp = new Paragraph(headline, whiteBody());
                cell.addElement(hp);

                Paragraph note = new Paragraph(
                        "可信度 " + confidenceWord(str(advice.get("confidence"), ""))
                                + " · " + str(advice.get("confidenceNote"), ""), whiteSmall());
                note.setSpacingBefore(6);
                cell.addElement(note);

                verdictTable.addCell(cell);
                doc.add(verdictTable);
                doc.add(spacer(14));
            }

            // ===== 情感分布 =====
            int pos = dist.getOrDefault("positive", 0);
            int neu = dist.getOrDefault("neutral", 0);
            int neg = dist.getOrDefault("negative", 0);
            int total = pos + neu + neg;
            doc.add(sectionTitle("情感分布", f));
            doc.add(new Paragraph(
                    "共 " + total + " 条影评：正面 " + pos + "（" + pct(pos, total) + "）、中性 "
                            + neu + "（" + pct(neu, total) + "）、负面 " + neg
                            + "（" + pct(neg, total) + "）", f.body()));
            doc.add(new Paragraph("口径：好评率 = 正面评论 / 全部评论，按星级映射，未经平滑。", f.tiny()));
            doc.add(spacer(10));

            // ===== 五维成绩表 =====
            doc.add(sectionTitle("维度成绩表", f));
            PdfPTable table = new PdfPTable(new float[]{2.2f, 1.2f, 1f, 1.6f, 1.6f});
            table.setWidthPercentage(100);
            table.setHeaderRows(1);
            addHeaderCell(table, "维度", f);
            addHeaderCell(table, "平滑分", f);
            addHeaderCell(table, "样本", f);
            addHeaderCell(table, "正 / 中 / 负", f);
            addHeaderCell(table, "可引用性", f);

            // 按样本量降序：第一眼要回答「哪几维的数据能看」
            List<Map.Entry<String, Map<String, Object>>> rows = aspects.entrySet().stream()
                    .sorted((a, b) -> Integer.compare(
                            num(b.getValue().get("sampleCount")),
                            num(a.getValue().get("sampleCount"))))
                    .toList();
            for (Map.Entry<String, Map<String, Object>> e : rows) {
                Map<String, Object> a = e.getValue();
                int n = num(a.get("sampleCount"));
                boolean sufficient = Boolean.TRUE.equals(a.get("sufficientData"));
                addBodyCell(table, e.getKey(), f.body());
                addBodyCell(table, String.format("%.1f", dbl(a.get("smoothedScore"))), f.body());
                addBodyCell(table, String.valueOf(n), f.body());
                addBodyCell(table, num(a.get("positiveCount")) + " / " + num(a.get("neutralCount"))
                        + " / " + num(a.get("negativeCount")), f.body());
                addBodyCell(table, sufficient ? "可引用" : "仅参照", sufficient ? f.body() : f.tiny());
            }
            doc.add(table);
            doc.add(new Paragraph(
                    "说明：平滑分为贝叶斯平滑后的好评度（0-100），小样本向 50 收缩。"
                            + "50 表示「没有信息」，不是「评价中等」。样本不足的维度指标不可引用。",
                    f.tiny()));
            doc.add(spacer(10));

            // ===== 强项与短板 =====
            List<Map<String, Object>> hl = listOf(advice, "highlights");
            List<Map<String, Object>> wp = listOf(advice, "weakPoints");
            if (!hl.isEmpty() || !wp.isEmpty()) {
                doc.add(sectionTitle("强项与短板", f));
                doc.add(twoColumn(hl, wp, f));
                doc.add(spacer(10));
            } else if (advice != null) {
                doc.add(sectionTitle("强项与短板", f));
                doc.add(new Paragraph(
                        "各维度分数接近，没有明显强项或短板。这不等于「各方面都平庸」，"
                                + "也可能是评论多在谈整体观感、少提及具体维度，导致每维样本都不够。",
                        f.body()));
                doc.add(spacer(10));
            }

            // ===== 关键词 =====
            if (keywords != null && !keywords.isEmpty()) {
                doc.add(sectionTitle("观众都在说什么", f));
                // 用「词(次数) · 词(次数)」的紧凑分隔而不是全角空格：
                // 全角空格在窄页里会撑出大片空白，一行只放得下五六个词，很难读。
                StringBuilder sb = new StringBuilder();
                int shown = 0;
                for (Map<String, Object> k : keywords) {
                    if (shown >= 30) {
                        break;
                    }
                    if (sb.length() > 0) {
                        sb.append(" · ");
                    }
                    sb.append(str(k.get("word"), "")).append("(").append(num(k.get("count"))).append(")");
                    shown++;
                }
                doc.add(new Paragraph(sb.toString(), f.body()));
                doc.add(spacer(10));
            }

            // ===== 代表评论 =====
            addComments(doc, "好评代表", positives, f);
            addComments(doc, "差评代表", negatives, f);

            // ===== 方法与局限 =====
            doc.add(sectionTitle("方法与局限", f));
            Paragraph method = new Paragraph();
            method.add(new Chunk("数据来源：", f.small()));
            method.add(new Chunk(str(advice == null ? null : advice.get("dataSource"), "—"), f.body()));
            method.setSpacingAfter(4);
            doc.add(method);

            Paragraph scoring = new Paragraph();
            scoring.add(new Chunk("评分口径：", f.small()));
            scoring.add(new Chunk(str(advice == null ? null : advice.get("scoring"), "—"), f.body()));
            scoring.setSpacingAfter(4);
            doc.add(scoring);

            doc.add(new Paragraph(
                    "已知局限：方面锚定基于词典匹配，隐式表达（如「太拖了」不出现「节奏」二字）"
                            + "无法识别，实测隐式方面检出率约 10.5%；"
                            + "维度标注集在严格口径下仅「剧情」一维样本量达到 20 条以上。",
                    f.tiny()));

            // ===== 页脚 =====
            doc.add(rule());
            doc.add(new Paragraph(
                    "本报告由「基于方面级情感分析的电影评论分析系统」自动生成 · "
                            + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                            + " · 结论由好评率与维度分数推导，未使用黑盒推荐算法",
                    f.tiny()));

            doc.close();
            return out.toByteArray();
        } catch (Exception e) {
            // 明确失败，绝不返回半截文件 —— 用户会拿到一个打不开的 PDF 却不知道为什么
            throw new ReportGenerationException("生成 PDF 报告失败：" + e.getMessage(), e);
        } finally {
            if (doc.isOpen()) {
                doc.close();
            }
        }
    }

    /**
     * 生成片单（多部影片）的对比报告。
     *
     * @param listName 片单名
     * @param movies   每部片的一行：title / positiveRate / aspects
     */
    public byte[] playlistReport(String listName, List<Map<String, Object>> movies) {
        Document doc = new Document(PageSize.A4.rotate(), 36, 36, 40, 36);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            PdfWriter.getInstance(doc, out);
            doc.open();
            FontSet f = fonts();

            doc.add(kicker("片单分析报告 · 维度对比", f));
            doc.add(new Paragraph(listName == null ? "未命名片单" : listName, f.h1()));
            doc.add(new Paragraph("共 " + movies.size() + " 部影片", f.small()));
            doc.add(rule());

            // 维度集合取第一部片的维度顺序（后端保证五维固定）
            List<String> dims = movies.isEmpty() ? List.of()
                    : movies.get(0).keySet().stream().filter(k -> false).toList();
            if (!movies.isEmpty()) {
                @SuppressWarnings("unchecked")
                Map<String, Map<String, Object>> firstAspects =
                        (Map<String, Map<String, Object>>) movies.get(0).get("aspects");
                dims = List.copyOf(firstAspects.keySet());
            }

            // 表头：影片 | 好评率 | 各维度
            PdfPTable t = new PdfPTable(dims.size() + 2);
            t.setWidthPercentage(100);
            t.setHeaderRows(1);
            addHeaderCell(t, "影片", f);
            addHeaderCell(t, "好评率", f);
            for (String d : dims) {
                addHeaderCell(t, d, f);
            }
            for (Map<String, Object> m : movies) {
                addBodyCell(t, splitTitle(str(m.get("title"), "")).zh(), f.body());
                addBodyCell(t, String.format("%.1f%%", dbl(m.get("positiveRate")) * 100), f.body());
                @SuppressWarnings("unchecked")
                Map<String, Map<String, Object>> asp = (Map<String, Map<String, Object>>) m.get("aspects");
                for (String d : dims) {
                    Map<String, Object> cell = asp == null ? null : asp.get(d);
                    int n = cell == null ? 0 : num(cell.get("sampleCount"));
                    if (n == 0) {
                        addBodyCell(t, "—", f.tiny());
                    } else {
                        boolean ok = Boolean.TRUE.equals(cell.get("sufficientData"));
                        String txt = String.format("%.1f", dbl(cell.get("smoothedScore")))
                                + (ok ? "" : " *");
                        addBodyCell(t, txt, ok ? f.body() : f.tiny());
                    }
                }
            }
            doc.add(t);
            doc.add(new Paragraph(
                    "带 * 的格子：该维度样本不足 20 条，分数受平滑强烈收缩，不可引用。"
                            + "「—」表示该维度没有任何评论提及。", f.tiny()));

            doc.add(spacer(12));
            doc.add(sectionTitle("片单汇总", f));
            double avgRate = movies.stream().mapToDouble(m -> dbl(m.get("positiveRate"))).average().orElse(0);
            doc.add(new Paragraph(
                    "片单平均好评率 " + String.format("%.1f%%", avgRate * 100)
                            + "；共 " + movies.size() + " 部影片。", f.body()));

            doc.add(rule());
            doc.add(new Paragraph(
                    "本报告由「基于方面级情感分析的电影评论分析系统」自动生成 · "
                            + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),
                    f.tiny()));

            doc.close();
            return out.toByteArray();
        } catch (Exception e) {
            throw new ReportGenerationException("生成片单 PDF 失败：" + e.getMessage(), e);
        } finally {
            if (doc.isOpen()) {
                doc.close();
            }
        }
    }

    // ========== 渲染辅助 ==========

    private void addComments(Document doc, String title,
                             List<Map<String, Object>> comments, FontSet f) throws Exception {
        if (comments == null || comments.isEmpty()) {
            return;
        }
        doc.add(sectionTitle(title, f));
        for (Map<String, Object> c : comments) {
            Paragraph p = new Paragraph();
            p.add(new Chunk("「" + str(c.get("text"), "") + "」", f.body()));
            p.setSpacingAfter(2);
            doc.add(p);

            @SuppressWarnings("unchecked")
            List<String> trig = (List<String>) c.get("triggerWords");
            StringBuilder meta = new StringBuilder();
            meta.append("置信 ").append(Math.round(dbl(c.get("confidence")) * 100)).append("%");
            if (trig != null && !trig.isEmpty()) {
                meta.append(" · 触发词 ").append(String.join(" · ", dedup(trig, 5)));
            }
            Paragraph mp = new Paragraph(meta.toString(), f.tiny());
            mp.setSpacingAfter(8);
            doc.add(mp);
        }
        doc.add(spacer(4));
    }

    private PdfPTable twoColumn(List<Map<String, Object>> hl, List<Map<String, Object>> wp, FontSet f) {
        PdfPTable t = new PdfPTable(2);
        t.setWidthPercentage(100);

        PdfPCell left = new PdfPCell();
        left.setBorder(Rectangle.NO_BORDER);
        left.setPaddingRight(12);
        left.addElement(label("强在哪", INK, f));
        for (Map<String, Object> h : hl) {
            left.addElement(new Paragraph(
                    str(h.get("aspect"), "") + "　" + fmtScore(h.get("score"))
                            + " 分　" + num(h.get("samples")) + " 条提及", f.body()));
        }
        if (hl.isEmpty()) {
            left.addElement(new Paragraph("无", f.tiny()));
        }
        t.addCell(left);

        PdfPCell right = new PdfPCell();
        right.setBorder(Rectangle.NO_BORDER);
        right.setPaddingLeft(12);
        right.addElement(label("弱在哪", ACCENT, f));
        for (Map<String, Object> w : wp) {
            right.addElement(new Paragraph(
                    str(w.get("aspect"), "") + "　" + fmtScore(w.get("score"))
                            + " 分　" + num(w.get("samples")) + " 条提及", f.body()));
        }
        if (wp.isEmpty()) {
            right.addElement(new Paragraph("无", f.tiny()));
        }
        t.addCell(right);
        return t;
    }

    private Paragraph label(String text, Color color, FontSet f) {
        Font lf = new Font(f.tiny().getBaseFont(), 9, Font.NORMAL, color);
        Paragraph p = new Paragraph(text, lf);
        p.setSpacingAfter(6);
        return p;
    }

    private Paragraph kicker(String text, FontSet f) {
        Font kf = new Font(f.tiny().getBaseFont(), 8, Font.NORMAL, INK_3);
        Paragraph p = new Paragraph(text, kf);
        p.setSpacingAfter(8);
        return p;
    }

    private Paragraph sectionTitle(String text, FontSet f) {
        Paragraph p = new Paragraph(text, f.h2());
        p.setSpacingBefore(12);
        p.setSpacingAfter(6);
        return p;
    }

    /** 一条细线。用空表格而非 Paragraph 下划线：后者的位置随字号漂移。 */
    private PdfPTable rule() {
        PdfPTable t = new PdfPTable(1);
        t.setWidthPercentage(100);
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.TOP);
        c.setBorderColor(RULE);
        c.setBorderWidthTop(0.8f);
        c.setMinimumHeight(0.5f);
        c.setPadding(0);
        t.addCell(c);
        t.setSpacingBefore(8);
        t.setSpacingAfter(10);
        return t;
    }

    private PdfPTable spacer(float h) {
        PdfPTable t = new PdfPTable(1);
        t.setWidthPercentage(100);
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.NO_BORDER);
        c.setMinimumHeight(h);
        c.setPadding(0);
        t.addCell(c);
        return t;
    }

    private void addHeaderCell(PdfPTable t, String text, FontSet f) {
        Font hf = new Font(f.tiny().getBaseFont(), 8, Font.NORMAL, INK_3);
        PdfPCell c = new PdfPCell(new Phrase(text, hf));
        c.setBorder(Rectangle.BOTTOM);
        c.setBorderColorBottom(INK);
        c.setBorderWidthBottom(1f);
        c.setPaddingBottom(5);
        c.setPaddingRight(6);
        c.setHorizontalAlignment(Element.ALIGN_LEFT);
        t.addCell(c);
    }

    private void addBodyCell(PdfPTable t, String text, Font f) {
        PdfPCell c = new PdfPCell(new Phrase(text == null ? "" : text, f));
        c.setBorder(Rectangle.BOTTOM);
        c.setBorderColorBottom(RULE);
        c.setBackgroundColor(PAPER_2);
        c.setPaddingTop(6);
        c.setPaddingBottom(6);
        c.setPaddingRight(6);
        c.setMinimumHeight(20);
        t.addCell(c);
    }

    /** 白色正文（用于深色结论条）。 */
    private Font whiteBody() {
        return new Font(fonts().body().getBaseFont(), 11, Font.NORMAL, Color.WHITE);
    }

    private Font whiteSmall() {
        return new Font(fonts().small().getBaseFont(), 9, Font.NORMAL, new Color(220, 214, 205));
    }

    /**
     * 加载字体。首次调用解析字体文件（约 9MB），之后复用。
     *
     * 找不到任何中文字体时抛异常并列出尝试过的路径 ——
     * 静默回落到 Helvetica 会生成一份全是方块的 PDF，那比报错糟得多。
     */
    private FontSet fonts() {
        FontSet local = fonts;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            if (fonts != null) {
                return fonts;
            }
            String used = null;
            for (String path : FONT_CANDIDATES) {
                if (Files.exists(Path.of(path))) {
                    used = path;
                    break;
                }
            }
            if (used == null) {
                throw new ReportGenerationException(
                        "找不到中文字体，无法生成 PDF。已尝试：" + String.join("、", FONT_CANDIDATES)
                                + "。请把 simhei.ttf 放到 assets/fonts/ 下，或修改 PdfReportService.FONT_CANDIDATES。");
            }
            try {
                BaseFont bf = BaseFont.createFont(used, BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
                fonts = new FontSet(
                        new Font(bf, 10.5f, Font.NORMAL, INK_2),
                        new Font(bf, 11.5f, Font.NORMAL, INK_3),
                        new Font(bf, 15f, Font.BOLD, INK),
                        new Font(bf, 24f, Font.BOLD, INK),
                        new Font(bf, 8.5f, Font.NORMAL, INK_3),
                        new Font(bf, 9f, Font.NORMAL, INK_2)
                );
                log.info("PDF 字体已加载：{}", used);
                return fonts;
            } catch (Exception e) {
                throw new ReportGenerationException("加载中文字体失败（" + used + "）：" + e.getMessage(), e);
            }
        }
    }

    // ========== 小工具 ==========

    /** 「达拉斯买家俱乐部 Dallas Buyers Club」→ 中文部分 / 英文部分。 */
    private record TitleParts(String zh, String en) {}

    /** 第一个 ASCII 字母的位置。找不到返回 -1（等价于 JS 的 String.search，Java 没有这个方法）。 */
    private static final java.util.regex.Pattern FIRST_LATIN =
            java.util.regex.Pattern.compile("[A-Za-z]");

    private TitleParts splitTitle(String t) {
        if (t == null) {
            return new TitleParts("", "");
        }
        var m = FIRST_LATIN.matcher(t);
        if (!m.find() || m.start() == 0) {
            return new TitleParts(t, "");
        }
        int i = m.start();
        return new TitleParts(t.substring(0, i).trim(), t.substring(i).trim());
    }

    private String verdictWord(String v) {
        return switch (v) {
            case "RECOMMENDED" -> "值得一看";
            case "NOT_RECOMMENDED" -> "不太推荐";
            case "MIXED" -> "褒贬不一";
            case "INSUFFICIENT" -> "数据不足";
            default -> "暂无结论";
        };
    }

    private String confidenceWord(String c) {
        return switch (c) {
            case "HIGH" -> "高";
            case "MEDIUM" -> "中";
            case "LOW" -> "低";
            default -> "无";
        };
    }

    private String pct(int n, int total) {
        return total == 0 ? "0.0%" : String.format("%.1f%%", n * 100.0 / total);
    }

    private String fmtScore(Object v) {
        return String.format("%.1f", dbl(v));
    }

    private String str(Object v, String def) {
        return v == null ? def : String.valueOf(v);
    }

    private int num(Object v) {
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return v == null ? 0 : (int) Double.parseDouble(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private double dbl(Object v) {
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return v == null ? 0 : Double.parseDouble(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOf(Map<String, Object> m, String key) {
        if (m == null) {
            return List.of();
        }
        Object v = m.get(key);
        return v instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    /** 去重并截断：触发词常出现「感动、感动」，直接 join 会重复。 */
    private List<String> dedup(List<String> in, int limit) {
        return in.stream().distinct().limit(limit).toList();
    }
}
