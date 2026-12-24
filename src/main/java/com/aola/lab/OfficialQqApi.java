package com.aola.lab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * QQ 开放平台机器人 HTTP API：获取 access_token、查询 WebSocket 网关、发送群聊被动回复。
 * 官方文档：https://bot.q.qq.com/wiki/develop/api-v2/
 */
@Service
public class OfficialQqApi {
    private static final Logger LOGGER = LoggerFactory.getLogger(OfficialQqApi.class);
    private static final String TOKEN_EXPIRED_CODE = "40011027";
    private static final long TOKEN_REFRESH_MARGIN_SECONDS = 60;
    private static final int MAX_MESSAGE_CODE_POINTS = 1500;
    private static final int MAX_ERROR_BODY_LENGTH = 220;

    private final BotProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private volatile String cachedToken;
    private volatile long tokenRefreshAtMillis;

    public OfficialQqApi(BotProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .build();
    }

    /** 获取可用的 access_token，临近过期时自动刷新。 */
    public String accessToken() {
        String token = cachedToken;
        if (token != null && !token.isBlank() && System.currentTimeMillis() < tokenRefreshAtMillis) {
            return token;
        }
        synchronized (this) {
            token = cachedToken;
            if (token != null && !token.isBlank() && System.currentTimeMillis() < tokenRefreshAtMillis) {
                return token;
            }
            return fetchAccessToken();
        }
    }

    /** 强制重新获取 access_token，用于接口返回凭证过期/无效时重试。 */
    public synchronized String forceRefreshAccessToken() {
        cachedToken = null;
        tokenRefreshAtMillis = 0L;
        return fetchAccessToken();
    }

    private String fetchAccessToken() {
        String appId = trim(properties.getOfficial().getAppId());
        String appSecret = trim(properties.getOfficial().getAppSecret());
        if (appId.isEmpty() || appSecret.isEmpty()) {
            throw new IllegalStateException("未配置 QQ 官方机器人 AppID 或 AppSecret");
        }
        try {
            ObjectNode payload = mapper.createObjectNode();
            payload.put("appId", appId);
            payload.put("clientSecret", appSecret);
            HttpRequest request = HttpRequest.newBuilder(resolve("/app/getAppAccessToken"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload),
                            StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode root = parseJson(response.body());
            String token = root.path("access_token").asText("");
            if (response.statusCode() < 200 || response.statusCode() >= 300 || token.isBlank()) {
                String code = root.has("code") ? root.path("code").asText() : "";
                String message = root.path("message").asText("");
                throw new IllegalStateException("获取 QQ 官方 access_token 失败，HTTP " + response.statusCode()
                        + "，code=" + code + "，message=" + message);
            }
            long expiresIn = parseLong(root.path("expires_in").asText(""), 7200L);
            long refreshAfter = Math.max(1L, expiresIn - TOKEN_REFRESH_MARGIN_SECONDS);
            cachedToken = token;
            tokenRefreshAtMillis = System.currentTimeMillis() + refreshAfter * 1000L;
            LOGGER.info("已获取 QQ 官方 access_token，有效期 {} 秒", expiresIn);
            return token;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("获取 QQ 官方 access_token 被中断");
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("获取 QQ 官方 access_token 失败："
                    + exception.getClass().getSimpleName());
        }
    }

    /** 获取通用 WebSocket 网关地址。 */
    public String gatewayUrl() {
        String token = accessToken();
        try {
            String url = requestGateway(token);
            if (url == null) {
                token = forceRefreshAccessToken();
                url = requestGateway(token);
            }
            if (url == null || url.isBlank()) {
                throw new IllegalStateException("获取 QQ 官方 WebSocket 网关失败");
            }
            return url;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("获取 QQ 官方 WebSocket 网关被中断");
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("获取 QQ 官方 WebSocket 网关失败："
                    + exception.getClass().getSimpleName());
        }
    }

    private String requestGateway(String token) throws InterruptedException {
        try {
            HttpRequest request = HttpRequest.newBuilder(resolve("/gateway"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "QQBot " + token)
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode root = parseJson(response.body());
            if (response.statusCode() == 401 || isTokenExpired(root)) {
                return null;
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOGGER.warn("获取 QQ 官方网关失败，HTTP {}：{}", response.statusCode(), safeBody(response.body()));
                return null;
            }
            return root.path("url").asText("");
        } catch (InterruptedException exception) {
            throw exception;
        } catch (Exception exception) {
            LOGGER.warn("请求 QQ 官方网关失败：{}", exception.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 发送群聊被动回复。content 中不应包含链接；过长内容会截断后再发送。
     *
     * @return 是否发送成功
     */
    public boolean sendGroupMessage(String groupOpenid, String msgId, String content) {
        if (groupOpenid == null || groupOpenid.isBlank() || msgId == null || msgId.isBlank()
                || content == null || content.isBlank()) {
            return false;
        }
        return sendGroup(groupOpenid, msgId, content);
    }

    /**
     * 发送群聊主动消息（不携带 msg_id）。需要群主在群机器人资料卡中开启“机器人主动在群聊内发言”开关，
     * 受主动消息频控限制；content 中不应包含链接。
     */
    public boolean sendGroupActiveMessage(String groupOpenid, String content) {
        if (groupOpenid == null || groupOpenid.isBlank() || content == null || content.isBlank()) {
            return false;
        }
        return sendGroup(groupOpenid, "", content);
    }

    private boolean sendGroup(String groupOpenid, String msgId, String content) {
        String text = truncate(content.strip(), MAX_MESSAGE_CODE_POINTS);
        String token;
        try {
            token = accessToken();
        } catch (RuntimeException exception) {
            LOGGER.warn("发送 QQ 群消息前获取凭证失败：{}", exception.getMessage());
            return false;
        }
        boolean passive = msgId != null && !msgId.isBlank();
        SendResult first = postMessage(groupOpenid, msgId, text, token);
        if (first.tokenExpired()) {
            try {
                String refreshed = forceRefreshAccessToken();
                SendResult second = postMessage(groupOpenid, msgId, text, refreshed);
                if (!second.success()) {
                    logSendFailure(passive, second);
                }
                return second.success();
            } catch (RuntimeException exception) {
                LOGGER.warn("刷新 QQ 官方 access_token 失败：{}", exception.getMessage());
                return false;
            }
        }
        if (!first.success()) {
            logSendFailure(passive, first);
        }
        return first.success();
    }

    private void logSendFailure(boolean passive, SendResult result) {
        String hint = "";
        if (!passive && "40034105".equals(result.errCode())) {
            hint = "（需群主在群机器人资料卡中开启“机器人主动在群聊内发言”开关）";
        }
        LOGGER.warn("QQ 群{}消息发送失败：errCode={}，message={}{}",
                passive ? "被动" : "主动", result.errCode(), result.message(), hint);
    }

    private SendResult postMessage(String groupOpenid, String msgId, String content, String token) {
        try {
            ObjectNode payload = mapper.createObjectNode();
            payload.put("msg_type", 0);
            payload.put("content", content);
            if (msgId != null && !msgId.isBlank()) {
                payload.put("msg_id", msgId);
                payload.put("msg_seq", 1);
            }
            String encodedGroup = URLEncoder.encode(groupOpenid, StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder(resolve("/v2/groups/" + encodedGroup + "/messages"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "QQBot " + token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload),
                            StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode root = parseJson(response.body());
            int errCode = root.has("err_code") ? root.path("err_code").asInt(0) : 0;
            int bodyCode = root.has("code") ? root.path("code").asInt(-1) : 0;
            boolean tokenExpired = response.statusCode() == 401 || TOKEN_EXPIRED_CODE.equals(String.valueOf(errCode));
            boolean httpOk = response.statusCode() >= 200 && response.statusCode() < 300;
            boolean success = httpOk && !tokenExpired && errCode == 0 && bodyCode == 0;
            if (success) {
                return new SendResult(true, false, "0", "");
            }
            String code = root.has("err_code") ? root.path("err_code").asText()
                    : root.path("code").asText(String.valueOf(response.statusCode()));
            String message = root.path("message").asText(safeBody(response.body()));
            return new SendResult(false, tokenExpired, code, message);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new SendResult(false, false, "INTERRUPTED", "发送被中断");
        } catch (Exception exception) {
            return new SendResult(false, false, exception.getClass().getSimpleName(), "请求发送失败");
        }
    }

    private URI resolve(String path) {
        String base = trim(properties.getOfficial().getBaseUrl());
        if (base.isEmpty()) {
            base = "https://api.bot.qq.com";
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return URI.create(base + path);
    }

    private JsonNode parseJson(String body) {
        try {
            if (body == null || body.isBlank()) {
                return mapper.createObjectNode();
            }
            return mapper.readTree(body);
        } catch (Exception exception) {
            return mapper.createObjectNode();
        }
    }

    private static boolean isTokenExpired(JsonNode root) {
        String errCode = root.has("err_code") ? root.path("err_code").asText("")
                : root.path("code").asText("");
        return TOKEN_EXPIRED_CODE.equals(errCode);
    }

    private static String safeBody(String body) {
        if (body == null) {
            return "";
        }
        String compact = body.replaceAll("\\s+", " ").trim();
        return compact.length() > MAX_ERROR_BODY_LENGTH ? compact.substring(0, MAX_ERROR_BODY_LENGTH) + "…" : compact;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static long parseLong(String value, long fallback) {
        try {
            return Long.parseLong(value);
        } catch (Exception exception) {
            return fallback;
        }
    }

    private static String truncate(String text, int maxCodePoints) {
        if (text.codePointCount(0, text.length()) <= maxCodePoints) {
            return text;
        }
        int end = text.offsetByCodePoints(0, maxCodePoints);
        return text.substring(0, end) + "…";
    }

    private record SendResult(boolean success, boolean tokenExpired, String errCode, String message) {
    }
}
