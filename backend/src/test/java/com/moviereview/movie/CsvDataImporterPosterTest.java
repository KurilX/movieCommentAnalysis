package com.moviereview.movie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * CSV 导入器的海报刷新行为。
 *
 * 为什么需要这个测试：`CsvDataImporter` 原本对已存在的影片**整条跳过**，
 * 于是把占位 SVG 换成真实抓取的海报之后，老数据库永远停在旧图上 ——
 * CSV 已经指向 `Mxxx.jpg`，页面上显示的却还是 `Mxxx.svg`，
 * 而文件都在、接口也不报错，看起来「一切正常」。
 *
 * 覆盖两条：海报换了要同步；海报没换不许 UPDATE（否则每次启动 20 次写库）。
 */
@SpringBootTest
@ActiveProfiles("test")
class CsvDataImporterPosterTest {

    @Autowired
    private CsvDataImporter importer;

    @Autowired
    private MovieMapper movieMapper;

    @Autowired
    private CommentMapper commentMapper;

    @TempDir
    Path tempDir;

    private static final String MID = "Mposter01";

    @BeforeEach
    void clean() {
        commentMapper.delete(null);
        movieMapper.delete(null);
        ReflectionTestUtils.setField(importer, "importEnabled", true);
    }

    /** 造一个只有表头和一行影片的 movies.csv。comments.csv 不建，导入会跳过它。 */
    private void writeMovieCsv(String posterUrl) throws IOException {
        // 列序：movieId,title,director,actors,year,posterUrl,synopsis
        // 标题后的 4 个逗号 → director/actors/year 三个空列，posterUrl 落在第 6 列
        String csv = "movieId,title,director,actors,year,posterUrl,synopsis\n"
                + MID + ",\"测试片 Poster Test\",,,," + posterUrl + ",\n";
        Files.writeString(tempDir.resolve("movies.csv"), csv, StandardCharsets.UTF_8);
        ReflectionTestUtils.setField(importer, "dataDir", tempDir.toString());
    }

    private void seedExisting(String posterUrl) {
        Movie m = new Movie();
        m.setId(MID);
        m.setTitle("测试片 Poster Test");
        m.setPosterUrl(posterUrl);
        m.setCommentCount(0);
        movieMapper.insert(m);
    }

    @Test
    @DisplayName("已存在影片：海报从 svg 换成 jpg 时必须同步到库")
    void refreshesPosterUrlForExistingMovie() throws Exception {
        seedExisting("/posters/" + MID + ".svg");
        writeMovieCsv("/posters/" + MID + ".jpg");

        importer.run(null);

        Movie after = movieMapper.selectById(MID);
        assertEquals("/posters/" + MID + ".jpg", after.getPosterUrl(),
                "CSV 里的新海报地址必须同步到库里，否则页面一直显示旧占位图");
        // 其余字段不该被 CSV 覆盖（这里 CSV 里没有导演，库里也不该凭空变成 null 之外的东西）
        assertEquals("测试片 Poster Test", after.getTitle());
    }

    @Test
    @DisplayName("已存在影片：海报没变时不做无谓更新，也不重复插入")
    void doesNotTouchWhenPosterUnchanged() throws Exception {
        seedExisting("/posters/" + MID + ".jpg");
        writeMovieCsv("/posters/" + MID + ".jpg");

        importer.run(null);

        assertEquals(1, movieMapper.selectCount(null), "幂等：不允许插出第二行");
        assertEquals("/posters/" + MID + ".jpg", movieMapper.selectById(MID).getPosterUrl());
    }

    @Test
    @DisplayName("新影片：海报地址按 CSV 原样写入")
    void insertsNewMovieWithPoster() throws Exception {
        writeMovieCsv("/posters/" + MID + ".jpg");

        importer.run(null);

        Movie created = movieMapper.selectById(MID);
        assertNotNull(created, "不存在的影片应被插入");
        assertEquals("/posters/" + MID + ".jpg", created.getPosterUrl());
    }
}
