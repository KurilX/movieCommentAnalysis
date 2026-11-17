package com.moviereview.feedback;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 观影建议反馈（一人一片一票）。
 *
 * systemVerdict 是投票时的结论快照 —— 以后重跑分析导致结论变化时，
 * 这条历史投票仍能对应到「当时系统说的是什么」，否则一致率会被算错。
 */
@Data
@TableName("advice_feedback")
public class AdviceFeedback {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String movieId;
    private Boolean agrees;
    private String systemVerdict;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
