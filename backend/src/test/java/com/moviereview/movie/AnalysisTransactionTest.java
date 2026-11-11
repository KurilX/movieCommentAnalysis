package com.moviereview.movie;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.moviereview.sentiment.AnalyzerRegistry;
import com.moviereview.sentiment.ModelUnavailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 事务边界测试：写失败时不能留下半截数据。
 *
 * 为什么专门测这个：`analyzeAndSave` 内部是「删旧结果 → 算 → 插新结果」。
 * 没有事务时，若中间抛异常，旧结果已删而新结果没写 —— **该评论的分析结果永久丢失**，
 * 外部只看到 500，不知道数据已经坏了。这类错不会立刻显形，会等到详情页
 * 某部片的统计对不上时才被发现，而那时已经很难归因。
 */
@SpringBootTest
@ActiveProfiles("test")
class AnalysisTransactionTest {

    @Autowired private AnalysisService analysisService;
    @Autowired private CommentMapper commentMapper;
    @Autowired private CommentAnalysisMapper analysisMapper;
    @Autowired private CommentAspectMapper aspectMapper;
    @Autowired private MovieMapper movieMapper;
    @Autowired private AnalyzerRegistry analyzerRegistry;

    private static final String M1 = "Mtxn01";

    @BeforeEach
    void seed() {
        aspectMapper.delete(null);
        analysisMapper.delete(null);
        commentMapper.delete(null);
        movieMapper.delete(null);

        Movie m = new Movie();
        m.setId(M1);
        m.setTitle("事务测试片");
        m.setCommentCount(0);
        m.setCreatedAt(LocalDateTime.now());
        movieMapper.insert(m);
    }

    private CommentEntity newComment(String text) {
        CommentEntity c = new CommentEntity();
        c.setMovieId(M1);
        c.setText(text);
        c.setAuthor("测试");
        c.setLikeCount(0);
        c.setCreatedAt(LocalDateTime.now());
        commentMapper.insert(c);
        return c;
    }

    @Test
    @DisplayName("模型不可用时不留下任何分析结果（解析在写库之前）")
    void unavailableModel_leavesNoAnalysis() {
        CommentEntity c = newComment("剧情紧凑");

        assertThrows(ModelUnavailableException.class,
                () -> analysisService.analyzeAndSave(c, "L2"));

        assertEquals(0, analysisMapper.selectCount(null),
                "模型不可用时不该写入分析结果");
        assertEquals(0, aspectMapper.selectCount(null),
                "模型不可用时不该写入方面结果");
        // 但评论本身应该还在（它由调用方插入，不在这个方法职责内）
        assertEquals(1, commentMapper.selectCount(null));
    }

    @Test
    @DisplayName("正常路径：分析结果与方面结果都写入")
    void happyPath_writesBoth() {
        CommentEntity c = newComment("画面很美但是剧情很烂");

        var outcome = analysisService.analyzeAndSave(c, "L0");

        assertNotNull(outcome.result());
        assertEquals("L0-rule", outcome.analyzerName());
        assertEquals(1, analysisMapper.selectCount(null), "应有 1 条分析结果");
        // 六个维度都应有一行（无论是否提及）
        assertEquals(6, aspectMapper.selectCount(null), "应有 6 条方面结果");
    }

    @Test
    @DisplayName("重复分析同一条评论：覆盖而非追加（幂等）")
    void repeatedAnalysis_overwrites() {
        CommentEntity c = newComment("剧情紧凑");

        analysisService.analyzeAndSave(c, "L0");
        analysisService.analyzeAndSave(c, "L0");

        assertEquals(1, analysisMapper.selectCount(null), "重复分析不该产生第二条结果");
        assertEquals(6, aspectMapper.selectCount(null), "方面结果不该重复累加");
    }

    @Test
    @DisplayName("分析失败时旧结果必须保住（先算后删的顺序保证）")
    void failure_duringCompute_keepsPreviousResult() {
        CommentEntity c = newComment("剧情紧凑");

        // 先用可用模型写入一条正常结果
        analysisService.analyzeAndSave(c, "L0");
        long before = analysisMapper.selectCount(null);
        assertEquals(1L, before);

        // 构造一个**在 compute 阶段失败**的场景（而不是 resolve 阶段）。
        //
        // 这很关键：模型不可用是在 resolve() 就抛，那时还没碰数据库，
        // 用那种方式测的话，即使实现是"先删再算"测试也会绿 —— 抓不到问题。
        // 这里把 text 置空，让 analyzer.analyze(null) 抛 IllegalArgumentException，
        // 异常发生在 resolve 之后、删除逻辑附近，才能真正验证顺序。
        CommentEntity broken = new CommentEntity();
        broken.setId(c.getId());
        broken.setText(null);   // analyze(null) 会抛
        broken.setMovieId(M1);

        assertThrows(Exception.class,
                () -> analysisService.analyzeAndSave(broken, "L0"));

        // 关键断言：旧结果必须还在。
        // 若实现是"先删后算"，这里会变成 0 —— 那就是数据被丢弃。
        assertEquals(before, analysisMapper.selectCount(null),
                "compute 失败时不该把已有分析结果删掉");
        assertEquals(6L, aspectMapper.selectCount(null),
                "compute 失败时方面结果也应保住");
    }

    @Test
    @DisplayName("默认模型解析：不传 modelKey 时用注册表的默认模型")
    void defaultModel_used() {
        CommentEntity c = newComment("还行");

        var outcome = analysisService.analyzeAndSave(c);

        assertEquals(analyzerRegistry.resolve(analyzerRegistry.defaultKey()).name(),
                outcome.analyzerName());
    }
}
