package com.aola.lab;

public record BotContent(String type, String title, String summary, String url, double score) {
    public static final String BLOG = "文章";
    public static final String VIDEO = "视频";
    public static final String DISCUSSION = "帖子";
    public static final String GUIDE = "攻略";
}
