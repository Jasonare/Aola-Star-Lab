package com.aola.lab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * QQ 官方开放平台机器人网关：通过 WebSocket 接收群 @ 机器人事件，通过 HTTP 接口发送被动回复。
 * 官方群聊纯文本消息不能带链接，回复内容由 {@link BotService} 统一清理。断线后自动重连并尝试恢复会话。
 */
@Component
@ConditionalOnProperty(prefix = "app.bot", name = "enabled", havingValue = "true")
public class OfficialQqGateway {
    private static final Logger LOGGER = LoggerFactory.getLogger(OfficialQqGateway.class);
    private static final long RECONNECT_DELAY_SECONDS = 5;
    private static final long HEARTBEAT_MIN_INTERVAL_MS = 5000;
    private static final long HEARTBEAT_DEFAULT_INTERVAL_MS = 30000;
    private static final int GROUP_AND_C2C_INTENT = 1 << 25;
    private static final int DUPLICATE_CACHE_LIMIT = 2000;
    private static final long DUPLICATE_CACHE_TTL_MS = 10 * 60_000L;

    private final BotProperties properties;
    private final BotService botService;
    private final OfficialQqApi api;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean reconnectScheduled = new AtomicBoolean(false);
    private final Object sendLock = new Object();
    private final ScheduledExecutorService reconnectExecutor = Executors.newSingleThreadScheduledExecutor(
            runnable -> daemonThread(runnable, "official-qq-reconnect"));
    private final ScheduledExecutorService controlExecutor = Executors.newSingleThreadScheduledExecutor(
            runnable -> daemonThread(runnable, "official-qq-control"));
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            runnable -> daemonThread(runnable, "official-qq-worker"));
    private final ConcurrentHashMap<String, Long> processedMessages = new ConcurrentHashMap<>();
    private final java.util.Set<String> loggedGroups = ConcurrentHashMap.newKeySet();
    private volatile WebSocket socket;
    private volatile boolean connected;
    private volatile Long lastSeq;
    private volatile String sessionId;
    private volatile ScheduledFuture<?> heartbeatTask;

    public OfficialQqGateway(BotProperties properties, BotService botService, OfficialQqApi api,
            ObjectMapper mapper) {
        this.properties = properties;
        this.botService = botService;
        this.api = api;
        this.mapper = mapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .build();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!properties.isOfficialChannel()) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        String appId = trim(properties.getOfficial().getAppId());
        String appSecret = trim(properties.getOfficial().getAppSecret());
        if (appId.isEmpty() || appSecret.isEmpty()) {
            LOGGER.warn("未配置 QQ 官方机器人 AppID 或 AppSecret，官方机器人未启动");
            running.set(false);
            return;
        }
        String groupOpenid = trim(properties.getOfficial().getGroupOpenid());
        LOGGER.info("QQ 官方机器人已启用，监听群 OpenID：{}",
                groupOpenid.isEmpty() ? "未配置（将仅在日志中输出收到群事件的 group_openid）" : groupOpenid);
        reconnectExecutor.execute(this::connect);
    }

    @PreDestroy
    public void stop() {
        running.set(false);
        connected = false;
        stopHeartbeat();
        WebSocket current = socket;
        socket = null;
        if (current != null) {
            try {
                current.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown").exceptionally(error -> null);
            } catch (RuntimeException ignored) {
                current.abort();
            }
        }
        reconnectExecutor.shutdownNow();
        controlExecutor.shutdownNow();
        worker.shutdownNow();
    }

    private void connect() {
        if (!running.get()) {
            return;
        }
        reconnectScheduled.set(false);
        if (socket != null) {
            return;
        }
        String gatewayUrl;
        try {
            gatewayUrl = api.gatewayUrl();
        } catch (RuntimeException exception) {
            LOGGER.warn("获取 QQ 官方网关失败：{}", exception.getMessage());
            scheduleReconnect();
            return;
        }
        try {
            httpClient.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(8))
                    .buildAsync(URI.create(gatewayUrl), new Listener())
                    .whenComplete((webSocket, error) -> {
                        if (error != null) {
                            LOGGER.warn("连接 QQ 官方网关失败：{}", rootCauseName(error));
                            scheduleReconnect();
                        }
                    });
        } catch (RuntimeException exception) {
            LOGGER.warn("QQ 官方网关地址无效：{}", exception.getClass().getSimpleName());
            scheduleReconnect();
        }
    }

    private void scheduleReconnect() {
        if (!running.get() || !reconnectScheduled.compareAndSet(false, true)) {
            return;
        }
        reconnectExecutor.schedule(this::connect, RECONNECT_DELAY_SECONDS, TimeUnit.SECONDS);
    }

    private void reconnectNow() {
        stopHeartbeat();
        WebSocket current = socket;
        socket = null;
        connected = false;
        if (current != null) {
            try {
                current.abort();
            } catch (RuntimeException ignored) {
                // ignore
            }
        }
        scheduleReconnect();
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder partialMessage = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket) {
            socket = webSocket;
            connected = true;
            LOGGER.info("QQ 官方机器人 WebSocket 已连接");
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partialMessage.append(data);
            if (last) {
                String raw = partialMessage.toString();
                partialMessage.setLength(0);
                try {
                    handlePayload(mapper.readTree(raw));
                } catch (Exception exception) {
                    LOGGER.warn("解析 QQ 官方网关消息失败：{}", exception.getClass().getSimpleName());
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            if (socket == webSocket) {
                socket = null;
                connected = false;
                stopHeartbeat();
                if (running.get()) {
                    LOGGER.warn("QQ 官方机器人 WebSocket 连接已关闭（{}），稍后重连", statusCode);
                    scheduleReconnect();
                }
            }
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            if (socket == webSocket) {
                socket = null;
                connected = false;
                stopHeartbeat();
                if (running.get()) {
                    LOGGER.warn("QQ 官方机器人 WebSocket 异常：{}，稍后重连", rootCauseName(error));
                    scheduleReconnect();
                }
            }
        }
    }

    void handlePayload(JsonNode payload) {
        if (payload == null || payload.isNull()) {
            return;
        }
        JsonNode seq = payload.get("s");
        if (seq != null && seq.isNumber()) {
            lastSeq = seq.asLong();
        }
        int op = payload.path("op").asInt(-1);
        JsonNode data = payload.path("d");
        switch (op) {
            case 10 -> {
                long interval = data.path("heartbeat_interval").asLong(HEARTBEAT_DEFAULT_INTERVAL_MS);
                startHeartbeat(Math.max(HEARTBEAT_MIN_INTERVAL_MS, interval));
                controlExecutor.execute(this::authenticate);
            }
            case 0 -> handleDispatch(payload.path("t").asText(""), data);
            case 1 -> controlExecutor.execute(this::sendHeartbeat);
            case 7 -> {
                LOGGER.info("QQ 官方网关要求重新连接");
                reconnectNow();
            }
            case 9 -> {
                LOGGER.warn("QQ 官方网关会话失效，清理会话后重新鉴权");
                sessionId = null;
                lastSeq = null;
                reconnectNow();
            }
            default -> {
                // ignore other opcodes (e.g. op 11 heartbeat ack)
            }
        }
    }

    private void handleDispatch(String type, JsonNode data) {
        switch (type) {
            case "READY" -> {
                sessionId = data.path("session_id").asText("");
                String botName = data.path("user").path("username").asText("");
                LOGGER.info("QQ 官方机器人鉴权成功{}", botName.isBlank() ? "" : "，机器人：" + botName);
            }
            case "RESUMED" -> LOGGER.info("QQ 官方机器人会话已恢复");
            case "GROUP_AT_MESSAGE_CREATE" -> worker.execute(() -> handleGroupEvent(data));
            default -> {
                // ignore other events
            }
        }
    }

    private void authenticate() {
        WebSocket current = socket;
        if (current == null || !connected) {
            return;
        }
        String token;
        try {
            token = api.accessToken();
        } catch (RuntimeException exception) {
            LOGGER.warn("获取 QQ 官方 access_token 失败：{}", exception.getMessage());
            reconnectNow();
            return;
        }
        ObjectNode payload = mapper.createObjectNode();
        ObjectNode data = payload.putObject("d");
        data.put("token", "QQBot " + token);
        boolean resume = sessionId != null && !sessionId.isBlank() && lastSeq != null;
        if (resume) {
            payload.put("op", 6);
            data.put("session_id", sessionId);
            data.put("seq", lastSeq);
        } else {
            payload.put("op", 2);
            data.put("intents", GROUP_AND_C2C_INTENT);
            ArrayNode shard = data.putArray("shard");
            shard.add(0);
            shard.add(1);
            ObjectNode gameProperties = data.putObject("properties");
            gameProperties.put("$os", "linux");
            gameProperties.put("$browser", "aola-star-lab");
            gameProperties.put("$device", "aola-star-lab");
        }
        sendJson(payload);
    }

    private void startHeartbeat(long intervalMs) {
        stopHeartbeat();
        heartbeatTask = controlExecutor.scheduleWithFixedDelay(this::sendHeartbeat, intervalMs, intervalMs,
                TimeUnit.MILLISECONDS);
    }

    private void stopHeartbeat() {
        ScheduledFuture<?> task = heartbeatTask;
        if (task != null) {
            task.cancel(false);
            heartbeatTask = null;
        }
    }

    private void sendHeartbeat() {
        if (socket == null || !connected) {
            return;
        }
        ObjectNode payload = mapper.createObjectNode();
        payload.put("op", 1);
        if (lastSeq == null) {
            payload.putNull("d");
        } else {
            payload.put("d", lastSeq);
        }
        sendJson(payload);
    }

    private void sendJson(JsonNode payload) {
        WebSocket current = socket;
        if (current == null) {
            return;
        }
        synchronized (sendLock) {
            try {
                current.sendText(mapper.writeValueAsString(payload), true).get(5, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } catch (Exception exception) {
                LOGGER.warn("发送 QQ 官方 WebSocket 消息失败：{}", rootCauseName(exception));
            }
        }
    }

    void handleGroupEvent(JsonNode event) {
        try {
            Optional<Outgoing> outgoing = buildReply(event);
            if (outgoing.isEmpty()) {
                return;
            }
            Outgoing reply = outgoing.get();
            boolean sent = api.sendGroupMessage(reply.groupOpenid(), reply.msgId(), reply.text());
            if (sent) {
                LOGGER.info("QQ 官方机器人已回复群消息，msgId={}", reply.msgId());
            } else {
                LOGGER.warn("QQ 官方机器人回复失败，msgId={}", reply.msgId());
            }
        } catch (RuntimeException exception) {
            LOGGER.warn("处理 QQ 官方群消息失败：{}", exception.getClass().getSimpleName());
        }
    }

    /** 仅处理白名单群的群 @ 机器人事件，同一 msg_id 去重。 */
    Optional<Outgoing> buildReply(JsonNode event) {
        if (event == null || event.isNull()) {
            return Optional.empty();
        }
        String groupOpenid = event.path("group_openid").asText("").trim();
        String msgId = event.path("id").asText("").trim();
        JsonNode author = event.path("author");
        String memberOpenid = author.path("member_openid").asText("");
        if (memberOpenid.isBlank()) {
            memberOpenid = author.path("id").asText("");
        }
        if (groupOpenid.isEmpty() || msgId.isEmpty() || memberOpenid.isBlank()
                || author.path("bot").asBoolean(false)) {
            return Optional.empty();
        }
        String allowedGroup = trim(properties.getOfficial().getGroupOpenid());
        if (allowedGroup.isEmpty()) {
            logGroupOpenid(groupOpenid);
            return Optional.empty();
        }
        if (!allowedGroup.equals(groupOpenid)) {
            return Optional.empty();
        }
        if (isDuplicateMessage(msgId)) {
            return Optional.empty();
        }
        String content = event.path("content").asText("").strip();
        String reply = botService.reply(groupOpenid, memberOpenid, content);
        if (reply == null || reply.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new Outgoing(groupOpenid, msgId, reply.strip()));
    }

    private void logGroupOpenid(String groupOpenid) {
        if (loggedGroups.add(groupOpenid)) {
            LOGGER.info("收到 QQ 官方群 @ 消息，检测到 group_openid={}；"
                    + "请将该值填入 app.bot.official.group-openid 后重启以启用回复", groupOpenid);
        }
    }

    private boolean isDuplicateMessage(String msgId) {
        long now = System.currentTimeMillis();
        Long previous = processedMessages.putIfAbsent(msgId, now);
        if (processedMessages.size() > DUPLICATE_CACHE_LIMIT) {
            processedMessages.entrySet().removeIf(entry -> now - entry.getValue() > DUPLICATE_CACHE_TTL_MS);
        }
        return previous != null;
    }

    private static String rootCauseName(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getClass().getSimpleName();
    }

    private static Thread daemonThread(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    record Outgoing(String groupOpenid, String msgId, String text) {
    }
}
