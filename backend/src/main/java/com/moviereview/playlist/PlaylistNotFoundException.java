package com.moviereview.playlist;

/**
 * 片单不存在（或不属于当前用户）。
 *
 * 与 IllegalArgumentException 分开：前者映射 404，后者映射 400。
 * 片单是私有数据，对「他人片单」与「不存在」统一回 404 ——
 * 区分这两种情况等于告诉探测者「这个 id 确实存在」。
 */
public class PlaylistNotFoundException extends RuntimeException {
    public PlaylistNotFoundException(String message) {
        super(message);
    }
}
