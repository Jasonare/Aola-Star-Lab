package com.aola.lab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * 调用 OpenAI 兼容的 Chat Completions 接口（默认 DeepSeek：deepseek-chat）。
 * 只把站内检索结果交给模型组织回答，并明确禁止编造资料之外的内容。
 */
@Service
public class BotLlmClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(BotLlmClient.class);

    private final BotProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;

    public BotLlmClient(BotProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .build();
    }

    public Optional<String> answer(String question, List<BotContent> contents) {
        String apiKey = properties.getLlm().getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            LOGGER.warn("未配置大模型 API Key，将直接返回站内检索结果");
            return Optional.empty();
        }
        try {
            ObjectNode payload = mapper.createObjectNode();
            payload.put("model", properties.getLlm().getModel());
            payload.put("temperature", 0.3);
            payload.put("max_tokens", Math.max(64, properties.getLlm().getMaxTokens()));
            payload.put("stream", false);
            ArrayNode messages = payload.putArray("messages");
            messages.addObject().put("role", "system").put("content", systemPrompt());
            messages.addObject().put("role", "user").put("content", userPrompt(question, contents));

            HttpRequest request = HttpRequest.newBuilder(chatCompletionsUri())
                    .timeout(Duration.ofSeconds(Math.max(5, properties.getLlm().getTimeoutSeconds())))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOGGER.warn("大模型接口返回 HTTP {}：{}", response.statusCode(), safeErrorBody(response.body()));
                return Optional.empty();
            }
            JsonNode root = mapper.readTree(response.body());
            String text = root.path("choices").path(0).path("message").path("content").asText("");
            if (text.isBlank()) {
                LOGGER.warn("大模型接口返回了空回答");
                return Optional.empty();
            }
            return Optional.of(trimAnswer(text));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception exception) {
            LOGGER.warn("调用大模型接口失败：{}", exception.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private URI chatCompletionsUri() {
        String base = properties.getLlm().getBaseUrl() == null ? "" : properties.getLlm().getBaseUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (!base.endsWith("/chat/completions")) {
            base = base + "/chat/completions";
        }
        return URI.create(base);
    }

    private static String systemPrompt() {
        return "你是奥拉星怀旧社区（Aola Star Lab）QQ 群的智能助手。"
                + "请只依据下面提供的站内资料回答群友问题，不要编造资料之外的事实、数据或链接。"
                + "回答使用简洁清晰的中文纯文本，不要使用 Markdown 标题、表格或代码块，可以列出资料中的标题和完整链接。"
                + "建议回答控制在 350 字以内。"
                + "如果资料与问题无关或不足以回答，请直接说明站内暂未找到相关内容，不要强行作答。";
    }

    private static String userPrompt(String question, List<BotContent> contents) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("群友问题：").append(question).append("\n\n站内检索到的资料：\n");
        int index = 1;
        for (BotContent content : contents) {
            prompt.append(index++).append(". 【").append(content.type()).append("】").append(content.title()).append('\n');
            if (content.summary() != null && !content.summary().isBlank()) {
                prompt.append("   摘要：").append(content.summary()).append('\n');
            }
            prompt.append("   链接：").append(content.url()).append('\n');
        }
        return prompt.toString();
    }

    private static String safeErrorBody(String body) {
        if (body == null) {
            return "";
        }
        String compact = body.replaceAll("\\s+", " ").trim();
        return compact.length() > 200 ? compact.substring(0, 200) + "…" : compact;
    }

    private static String trimAnswer(String answer) {
        String trimmed = answer.trim();
        if (trimmed.length() > 1800) {
            trimmed = trimmed.substring(0, 1800) + "\n…";
        }
        return trimmed;
    }
}
