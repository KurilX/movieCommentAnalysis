-- 电影评论智能情感分析系统 —— 生产建表脚本
-- 幂等：全部使用 CREATE TABLE IF NOT EXISTS，每次启动执行安全
-- 兼容 MySQL 8+ / 26.x 与 H2（MODE=MySQL）

-- ========== 用户与权限 ==========

CREATE TABLE IF NOT EXISTS sys_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(50) NOT NULL UNIQUE,
    password VARCHAR(100) NOT NULL,
    role VARCHAR(20) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP,
    updated_at TIMESTAMP
);

CREATE TABLE IF NOT EXISTS user_favorite (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    movie_id VARCHAR(50) NOT NULL,
    created_at TIMESTAMP
);

-- ========== 电影与评论 ==========

CREATE TABLE IF NOT EXISTS movie (
    id VARCHAR(50) PRIMARY KEY,
    title VARCHAR(200) NOT NULL,
    director VARCHAR(200),
    actors VARCHAR(500),
    release_year INT,
    poster_url VARCHAR(500),
    synopsis TEXT,
    comment_count INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP
);

CREATE TABLE IF NOT EXISTS comment (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    movie_id VARCHAR(50) NOT NULL,
    text TEXT NOT NULL,
    author VARCHAR(100),
    publish_time VARCHAR(50),
    like_count INT DEFAULT 0,
    rating INT,
    created_at TIMESTAMP
);

-- 注意：MySQL 不支持 CREATE INDEX IF NOT EXISTS，故索引在表内用 KEY 声明
-- （见下方 ALTER 语句由 Spring 的 continue-on-error 容错）

-- ========== 分析结果 ==========

CREATE TABLE IF NOT EXISTS comment_analysis (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    comment_id BIGINT NOT NULL,
    polarity VARCHAR(20) NOT NULL,
    confidence DOUBLE,
    trigger_words TEXT,
    analyzer_name VARCHAR(50),
    raw_json TEXT,
    elapsed_ms BIGINT,
    created_at TIMESTAMP,
    KEY idx_analysis_comment (comment_id)
);

-- 方面级结果用纵表：维度集合可能调整，纵表零迁移成本
CREATE TABLE IF NOT EXISTS comment_aspect (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    comment_id BIGINT NOT NULL,
    aspect_name VARCHAR(50) NOT NULL,
    mentioned BOOLEAN NOT NULL DEFAULT FALSE,
    polarity VARCHAR(20),
    confidence DOUBLE,
    sample_count INT DEFAULT 0,
    trigger_words TEXT,
    created_at TIMESTAMP,
    KEY idx_aspect_comment (comment_id)
);

-- ========== 爬虫任务 ==========

CREATE TABLE IF NOT EXISTS crawler_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    movie_id VARCHAR(50),
    status VARCHAR(20) NOT NULL,
    progress INT DEFAULT 0,
    message VARCHAR(500),
    started_at TIMESTAMP,
    finished_at TIMESTAMP
);

-- ========== 片单（业务扩展：把多部影片作为一个集合来分析） ==========
--
-- 为什么单独一张表而不是复用 user_favorite：
-- 收藏是「单部影片 + 个人」的一对一标记，片单是「多部影片 + 命名 + 可分享」的集合，
-- 两者语义与生命周期都不同（取消收藏不该删片单，删片单也不该取消收藏）。
--
-- 条目表用 movie_id 而不是外键引用 movie.id：
-- 与 comment / user_favorite 保持一致（全库都是 VARCHAR(50) 的字符串 id），
-- 且影片被删除时片单条目仍保留，前端可以显示「该影片已移除」而不是整条消失。

CREATE TABLE IF NOT EXISTS movie_playlist (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    KEY idx_playlist_user (user_id)
);

CREATE TABLE IF NOT EXISTS movie_playlist_item (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    playlist_id BIGINT NOT NULL,
    movie_id VARCHAR(50) NOT NULL,
    sort_order INT DEFAULT 0,
    created_at TIMESTAMP,
    KEY idx_item_playlist (playlist_id),
    -- 同一片单内不允许重复添加同一部影片
    UNIQUE KEY uk_playlist_movie (playlist_id, movie_id)
);

-- ========== 观影建议反馈（赞/踩） ==========
--
-- 用途不是"社区互动"，而是**线上评测**：系统给出「值得一看」，
-- 用户投"准"或"不准"，据此算「系统结论 vs 用户判断」的一致率。
-- 这是唯一能验证推荐质量的线上信号，也是论文里可以写的一节。
--
-- 一人一片一票：用 UNIQUE KEY 约束，重复投票走 UPDATE（改判）。
-- 允许改判是有意的 —— 用户看完片后改主意是正常的，
-- 而且"改判率"本身也是信息（多少人的判断被影片实际观感改变了）。
CREATE TABLE IF NOT EXISTS advice_feedback (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    movie_id VARCHAR(50) NOT NULL,
    -- TRUE = 认为系统的判断准，FALSE = 认为不准
    agrees BOOLEAN NOT NULL,
    -- 投票时系统给的是什么结论（RECOMMENDED / MIXED / ...）。
    -- 快照下来是必要的：以后重跑分析导致结论变化时，
    -- 这条历史投票仍能对应到"当时系统说的是什么"，否则一致率算不准。
    system_verdict VARCHAR(30),
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    KEY idx_feedback_movie (movie_id),
    KEY idx_feedback_user (user_id),
    UNIQUE KEY uk_feedback_user_movie (user_id, movie_id)
);
