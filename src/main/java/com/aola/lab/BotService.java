package com.aola.lab;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * QQ 群 @ 机器人的提问入口：限频、站内检索、大模型整理回答；模型异常时降级为站内相关标题列表。
 * 回复不包含任何链接（官方 QQ 群机器人纯文本不支持带 URL）。
 */
@Service
public class BotService {
    private static final Pattern MARKDOWN_LINK =
            Pattern.compile("(?i)\\[([^\\]]*)]\\(\\s*https?://[^)]*\\)");
    private static final Pattern URL = Pattern.compile("(?i)https?://\\S+");

    private final BotProperties properties;
    private final BotContentService contentService;
    private final BotLlmClient llmClient;
    private final ConcurrentHashMap<String, Long> lastAskedAt = new ConcurrentHashMap<>();

    public BotService(BotProperties properties, BotContentService contentService, BotLlmClient llmClient) {
        this.properties = properties;
        this.contentService = contentService;
        this.llmClient = llmClient;
    }

    public String reply(String groupId, String userId, String rawQuestion) {
        return removeLinks(buildReply(groupId, userId, rawQuestion));
    }

    private String buildReply(String groupId, String userId, String rawQuestion) {
        String question = rawQuestion == null ? "" : rawQuestion.strip();
        if (question.isEmpty()) {
            return "在 @我 后面写上想找的内容，例如：@我 蓝宝石怎么获得。\n也可以到站内搜索相关内容。";
        }
        if (isThrottled(groupId, userId)) {
            return "提问太快了，请等几秒再试。";
        }
        if (question.length() > 500) {
            question = question.substring(0, 500);
        }
        List<BotContent> contents = contentService.search(question);
        if (contents.isEmpty()) {
            return "站内暂时没有找到与「" + shorten(question, 30) + "」相关的公开内容。\n"
                    + "可以换个关键词，或到站内搜索浏览全部内容。";
        }
        return llmClient.answer(question, contents).orElseGet(() -> fallback(contents));
    }

    private boolean isThrottled(String groupId, String userId) {
        long cooldownMs = Math.max(0, properties.getCooldownSeconds()) * 1000L;
        if (cooldownMs == 0) {
            return false;
        }
        long now = System.currentTimeMillis();
        String key = String.valueOf(groupId) + ":" + userId;
        AtomicBoolean allowed = new AtomicBoolean(false);
        lastAskedAt.compute(key, (ignored, last) -> {
            if (last == null || now - last >= cooldownMs) {
                allowed.set(true);
                return now;
            }
            return last;
        });
        if (lastAskedAt.size() > 500) {
            lastAskedAt.entrySet().removeIf(entry -> now - entry.getValue() > 10 * 60_000L);
        }
        return !allowed.get();
    }

    private String fallback(List<BotContent> contents) {
        StringBuilder builder = new StringBuilder("站内找到这些相关内容：\n");
        int index = 1;
        for (BotContent content : contents) {
            builder.append(index++).append(". 【").append(content.type()).append("】")
                    .append(content.title());
            if (content.summary() != null && !content.summary().isBlank()) {
                builder.append('\n').append("   ").append(content.summary());
            }
            builder.append('\n');
        }
        builder.append("可到站内搜索相关关键词查看完整内容。");
        String text = builder.toString().trim();
        return text.length() > 1800 ? text.substring(0, 1800) + "\n…" : text;
    }

    /** 清理回复中的 Markdown 链接和裸 URL，保证发送给 QQ 群的内容不含任何链接。 */
    static String removeLinks(String text) {
        if (text == null) {
            return "";
        }
        String cleaned = MARKDOWN_LINK.matcher(text).replaceAll("$1");
        cleaned = URL.matcher(cleaned).replaceAll("");
        cleaned = cleaned.replaceAll("[ \\t]+\\n", "\n");
        cleaned = cleaned.replaceAll("\\n{3,}", "\n\n");
        return cleaned.strip();
    }

    private static String shorten(String text, int maxLength) {
        if (text.codePointCount(0, text.length()) <= maxLength) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, maxLength)) + "…";
    }
}
