package com.aola.lab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 为 QQ 群机器人检索站内公开内容。只返回审核通过且公开的帖子，以及攻略正文，避免泄露私密或未审核内容。
 */
@Service
public class BotContentService {
    private static final Logger LOGGER = LoggerFactory.getLogger(BotContentService.class);
    private static final Pattern TOKEN_PATTERN = Pattern.compile("[a-z0-9]{2,}|[\\u4e00-\\u9fff]+");
    private static final Set<String> STOP_WORDS = Set.of(
            "怎么", "如何", "什么", "为什么", "哪里", "哪个", "哪些", "有没有", "可以", "请问", "一下", "这个", "那个",
            "告诉", "帮我", "帮忙", "知道", "关于", "攻略", "帖子", "文章", "视频", "推荐", "相关", "内容", "资源",
            "下载", "分享", "介绍", "我们", "你们", "他们", "多少", "怎么办", "有没有人", "大佬", "求", "找", "看", "问",
            "吗", "呢", "啊", "呀", "吧", "了", "的", "是", "在", "有", "和", "与", "及", "我", "你", "他", "她", "它", "想", "要");
    private static final int MAX_TERMS = 28;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final BotProperties properties;

    public BotContentService(JdbcTemplate jdbc, ObjectMapper mapper, BotProperties properties) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.properties = properties;
    }

    public List<BotContent> search(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        List<String> terms = searchTerms(question);
        if (terms.isEmpty()) {
            return List.of();
        }
        List<BotContent> results = new ArrayList<>();
        try {
            results.addAll(searchPosts(terms));
        } catch (DataAccessException exception) {
            LOGGER.warn("检索站内帖子失败：{}", exception.getClass().getSimpleName());
        }
        try {
            results.addAll(searchGuides(terms));
        } catch (DataAccessException exception) {
            LOGGER.warn("检索站内攻略失败：{}", exception.getClass().getSimpleName());
        }
        return results.stream()
                .sorted(Comparator.comparingDouble(BotContent::score).reversed()
                        .thenComparing(BotContent::title))
                .limit(Math.max(1, properties.getMaxResults()))
                .toList();
    }

    private List<BotContent> searchPosts(List<String> terms) {
        StringBuilder sql = new StringBuilder(
                "SELECT p.id, p.kind, p.title, p.body FROM posts p"
                        + " WHERE p.review = 'APPROVED' AND p.visibility = 'PUBLIC'"
                        + " AND p.kind IN ('BLOG', 'VIDEO', 'DISCUSSION') AND (");
        List<Object> params = new ArrayList<>();
        for (int i = 0; i < terms.size(); i++) {
            if (i > 0) {
                sql.append(" OR ");
            }
            sql.append("(LOWER(p.title) LIKE ? OR LOWER(COALESCE(p.body, '')) LIKE ?"
                    + " OR EXISTS (SELECT 1 FROM post_tags pt JOIN tags t ON t.id = pt.tags_id"
                    + " WHERE pt.post_id = p.id AND LOWER(t.name) LIKE ?))");
            String pattern = "%" + terms.get(i) + "%";
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }
        sql.append(") ORDER BY p.updated_at DESC LIMIT 150");

        List<Candidate> candidates = jdbc.query(sql.toString(), (rs, rowNum) -> {
            String title = rs.getString("title");
            String body = rs.getString("body");
            String kind = rs.getString("kind");
            return new Candidate(rs.getLong("id"), typeLabel(kind), title, body);
        }, params.toArray());

        if (candidates.isEmpty()) {
            return List.of();
        }
        StringBuilder idPlaceholders = new StringBuilder();
        List<Object> idParams = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            idPlaceholders.append(i == 0 ? "?" : ", ?");
            idParams.add(candidates.get(i).id());
        }
        java.util.Map<Long, String> tagsByPost = new java.util.HashMap<>();
        jdbc.query("SELECT pt.post_id, t.name FROM post_tags pt JOIN tags t ON t.id = pt.tags_id"
                        + " WHERE pt.post_id IN (" + idPlaceholders + ")",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    tagsByPost.merge(rs.getLong(1), rs.getString(2), (left, right) -> left + " " + right);
                }, idParams.toArray());

        String baseUrl = publicUrl();
        List<BotContent> contents = new ArrayList<>();
        for (Candidate candidate : candidates) {
            String lowerTitle = candidate.title() == null ? "" : candidate.title().toLowerCase(Locale.ROOT);
            String lowerBody = candidate.body() == null ? "" : candidate.body().toLowerCase(Locale.ROOT);
            String lowerTags = tagsByPost.getOrDefault(candidate.id(), "").toLowerCase(Locale.ROOT);
            double score = 0;
            for (String term : terms) {
                double weight = Math.min(term.length(), 6);
                if (lowerTitle.contains(term)) {
                    score += weight * 4;
                }
                if (lowerTags.contains(term)) {
                    score += weight * 2;
                }
                if (lowerBody.contains(term)) {
                    score += weight;
                }
            }
            if (score <= 0) {
                continue;
            }
            contents.add(new BotContent(candidate.type(), truncate(candidate.title(), 80),
                    excerpt(candidate.body(), 160), baseUrl + "/posts/" + candidate.id(), score));
        }
        return contents;
    }

    private List<BotContent> searchGuides(List<String> terms) {
        List<BotContent> contents = new ArrayList<>();
        String baseUrl = publicUrl();
        jdbc.query("SELECT gs.group_id, COALESCE(g.name, '') AS group_name, gs.nodes_json"
                        + " FROM guide_snapshot gs LEFT JOIN platform_groups g ON g.id = gs.group_id",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    String groupName = rs.getString("group_name");
                    String nodesJson = rs.getString("nodes_json");
                    if (nodesJson == null || nodesJson.isBlank()) {
                        return;
                    }
                    JsonNode nodes;
                    try {
                        nodes = mapper.readTree(nodesJson);
                    } catch (Exception exception) {
                        return;
                    }
                    if (nodes == null || !nodes.isArray()) {
                        return;
                    }
                    for (JsonNode node : nodes) {
                        if (!"guide".equals(node.path("type").asText())) {
                            continue;
                        }
                        String title = node.path("title").asText("");
                        if (title.isBlank()) {
                            continue;
                        }
                        String body = guideText(node.path("blocks"));
                        String lowerTitle = title.toLowerCase(Locale.ROOT);
                        String lowerBody = body.toLowerCase(Locale.ROOT);
                        double score = 0;
                        for (String term : terms) {
                            double weight = Math.min(term.length(), 6);
                            if (lowerTitle.contains(term)) {
                                score += weight * 4;
                            }
                            if (lowerBody.contains(term)) {
                                score += weight;
                            }
                        }
                        if (score <= 0) {
                            continue;
                        }
                        String displayTitle = groupName.isBlank() ? title : title + "（" + groupName + "攻略）";
                        contents.add(new BotContent(BotContent.GUIDE, truncate(displayTitle, 80),
                                excerpt(body, 160), baseUrl + "/guides", score));
                    }
                });
        return contents;
    }

    private static String guideText(JsonNode blocks) {
        StringBuilder text = new StringBuilder();
        if (blocks != null && blocks.isArray()) {
            for (JsonNode block : blocks) {
                String type = block.path("type").asText("");
                if ("markdown".equals(type) || "paragraph".equals(type) || "heading".equals(type)
                        || "note".equals(type) || "code".equals(type)) {
                    String content = block.path("text").asText("");
                    if (!content.isBlank()) {
                        text.append(content).append(' ');
                    }
                } else if ("image".equals(type)) {
                    String caption = block.path("caption").asText("");
                    if (!caption.isBlank()) {
                        text.append(caption).append(' ');
                    }
                }
            }
        }
        return text.toString();
    }

    /** 将中文问题切分为 2~4 字片段与英文数字词，优先较长的片段，供 LIKE 粗召回后在内存中打分。 */
    static List<String> searchTerms(String question) {
        String lower = question.toLowerCase(Locale.ROOT);
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        Matcher matcher = TOKEN_PATTERN.matcher(lower);
        while (matcher.find() && terms.size() < MAX_TERMS) {
            String token = matcher.group();
            if (token.matches("[a-z0-9]+")) {
                if (token.length() >= 2) {
                    terms.add(token.length() > 24 ? token.substring(0, 24) : token);
                }
                continue;
            }
            int maxLength = Math.min(4, token.length());
            for (int length = maxLength; length >= 2 && terms.size() < MAX_TERMS; length--) {
                for (int start = 0; start + length <= token.length() && terms.size() < MAX_TERMS; start++) {
                    String piece = token.substring(start, start + length);
                    if (!STOP_WORDS.contains(piece)) {
                        terms.add(piece);
                    }
                }
            }
        }
        return new ArrayList<>(terms);
    }

    private static String typeLabel(String kind) {
        return switch (kind) {
            case "BLOG" -> BotContent.BLOG;
            case "VIDEO" -> BotContent.VIDEO;
            default -> BotContent.DISCUSSION;
        };
    }

    private String publicUrl() {
        String base = properties.getPublicUrl() == null ? "" : properties.getPublicUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    private static String excerpt(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        String normalized = text.replaceAll("\\s+", " ").trim();
        return truncate(normalized, maxLength);
    }

    private static String truncate(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        String normalized = text.trim();
        if (normalized.codePointCount(0, normalized.length()) <= maxLength) {
            return normalized;
        }
        int end = normalized.offsetByCodePoints(0, maxLength);
        return normalized.substring(0, end) + "…";
    }

    private record Candidate(long id, String type, String title, String body) {
    }
}
