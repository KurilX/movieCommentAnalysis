package com.moviereview.playlist;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 片单条目。
 *
 * movieId 用字符串而不是外键：与 comment / user_favorite 一致（全库都是 VARCHAR(50)
 * 的业务 id），且影片被删时条目仍保留，前端能显示「该影片已移除」。
 */
@Data
@TableName("movie_playlist_item")
public class MoviePlaylistItem {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long playlistId;
    private String movieId;
    private Integer sortOrder;
    private LocalDateTime createdAt;
}
