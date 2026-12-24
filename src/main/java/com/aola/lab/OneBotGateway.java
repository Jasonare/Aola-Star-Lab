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
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OneBot v11 正向 WebSocket 客户端：仅监听指定 QQ 群的 @ 消息，调用 {@link BotService}
 * 生成回答并通过 send_group_msg 回复。连接断开后自动重连。
 */
@Component
@ConditionalOnProperty(prefix = "app.bot", name = "enabled", havingValue = "true")
public class OneBotGateway {
    private static final Logger LOGGER = LoggerFactory.getLogger(OneBotGateway.class);
    private static final long RECONNECT_DELAY_SECONDS = 5;
    private static final Pattern CQ_AT = Pattern.compile("\\[CQ:at,qq=(\\d+)[^\\]]*]");
    private static final Pattern CQ_CODE = Pattern.compile("\\[CQ:[^\\]]*]");

    private final BotProperties properties;
    private final BotService botService;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean reconnectScheduled = new AtomicBoolean(false);
    private final ScheduledExecutorService reconnectExecutor = Executors.newSingleThreadScheduledExecutor(
            runnable -> daemonThread(runnable, "onebot-reconnect"));
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            runnable -> daemonThread(runnable, "onebot-worker"));
    private final StringBuilder partialMessage = new StringBuilder();
    private volatile WebSocket socket;
    private volatile boolean connected;

    public OneBotGateway(BotProperties properties, BotService botService, ObjectMapper mapper) {
        this.properties = properties;
        this.botService = botService;
        this.mapper = mapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(8))
                .build();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!properties.isOneBotChannel()) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        String wsUrl = properties.getOnebot().getWsUrl();
        if (wsUrl == null || wsUrl.isBlank()) {
            LOGGER.warn("未配置 OneBot WebSocket 地址，机器人未启动");
            return;
        }
        LOGGER.info("QQ 群机器人已启用，监听群号：{}", properties.getGroupId());
        connect();
    }

    @PreDestroy
    public void stop() {
        running.set(false);
        connected = false;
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
        worker.shutdownNow();
    }

    private void connect() {
        if (!running.get()) {
            return;
        }
        reconnectScheduled.set(false);
        String wsUrl = properties.getOnebot().getWsUrl().trim();
        try {
            WebSocket.Builder builder = httpClient.newWebSocketBuilder();
            String token = properties.getOnebot().getAccessToken();
            if (token != null && !token.isBlank()) {
                builder.header("Authorization", "Bearer " + token);
            }
            builder.buildAsync(URI.create(wsUrl), new Listener()).whenComplete((webSocket, error) -> {
                if (error != null) {
                    LOGGER.warn("连接 OneBot 失败：{}", rootCauseName(error));
                    scheduleReconnect();
                }
            });
        } catch (RuntimeException exception) {
            LOGGER.warn("OneBot WebSocket 地址无效：{}", exception.getClass().getSimpleName());
            scheduleReconnect();
        }
    }

    private void scheduleReconnect() {
        if (!running.get() || !reconnectScheduled.compareAndSet(false, true)) {
            return;
        }
        reconnectExecutor.schedule(this::connect, RECONNECT_DELAY_SECONDS, TimeUnit.SECONDS);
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

    private final class Listener implements WebSocket.Listener {
        @Override
        public void onOpen(WebSocket webSocket) {
            socket = webSocket;
            connected = true;
            LOGGER.info("OneBot WebSocket 已连接");
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partialMessage.append(data);
            if (last) {
                String payload = partialMessage.toString();
                partialMessage.setLength(0);
                try {
                    JsonNode event = mapper.readTree(payload);
                    if ("message".equals(event.path("post_type").asText())) {
                        worker.execute(() -> processEvent(event));
                    }
                } catch (Exception exception) {
                    LOGGER.warn("解析 OneBot 消息失败：{}", exception.getClass().getSimpleName());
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
            }
            if (running.get()) {
                LOGGER.warn("OneBot WebSocket 连接已关闭（{}），稍后重连", statusCode);
                scheduleReconnect();
            }
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            if (socket == webSocket) {
                socket = null;
                connected = false;
            }
            if (running.get()) {
                LOGGER.warn("OneBot WebSocket 异常：{}，稍后重连", error.getClass().getSimpleName());
                scheduleReconnect();
            }
        }
    }

    private void processEvent(JsonNode event) {
        try {
            buildReply(event).ifPresent(outgoing -> sendGroupMessage(outgoing.groupId(), outgoing.text()));
        } catch (Exception exception) {
            LOGGER.warn("处理 OneBot 群消息失败：{}", exception.getClass().getSimpleName());
        }
    }

    /** 仅处理指定群内 @ 机器人自身的群聊消息。 */
    Optional<Outgoing> buildReply(JsonNode event) {
        if (!"message".equals(event.path("post_type").asText())
                || !"group".equals(event.path("message_type").asText())) {
            return Optional.empty();
        }
        long groupId = event.path("group_id").asLong(0);
        if (groupId == 0 || groupId != properties.getGroupId()) {
            return Optional.empty();
        }
        long selfId = event.path("self_id").asLong(0);
        if (selfId <= 0) {
            selfId = properties.getSelfId();
        }
        if (selfId <= 0) {
            return Optional.empty();
        }
        long userId = event.path("user_id").asLong(0);
        if (userId <= 0 || userId == selfId) {
            return Optional.empty();
        }
        Parsed parsed = parseMessage(event.path("message"), selfId);
        if (!parsed.mentioned()) {
            return Optional.empty();
        }
        String reply = botService.reply(String.valueOf(groupId), String.valueOf(userId), parsed.text());
        if (reply == null || reply.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new Outgoing(groupId, reply.strip()));
    }

    private static Parsed parseMessage(JsonNode message, long selfId) {
        boolean mentioned = false;
        StringBuilder text = new StringBuilder();
        String target = String.valueOf(selfId);
        if (message != null && message.isArray()) {
            for (JsonNode segment : message) {
                String type = segment.path("type").asText("");
                if ("at".equals(type)) {
                    if (target.equals(segment.path("data").path("qq").asText(""))) {
                        mentioned = true;
                    }
                } else if ("text".equals(type)) {
                    text.append(segment.path("data").path("text").asText(""));
                }
            }
        } else if (message != null && message.isTextual()) {
            String raw = message.asText();
            Matcher matcher = CQ_AT.matcher(raw);
            while (matcher.find()) {
                if (target.equals(matcher.group(1))) {
                    mentioned = true;
                }
            }
            text.append(CQ_CODE.matcher(raw).replaceAll(""));
        }
        return new Parsed(mentioned, text.toString().trim());
    }

    /** 向配置的白名单群发送一条文本消息（用于定时推送排行榜等主动消息）。 */
    public boolean sendGroupMessageToConfiguredGroup(String text) {
        long groupId = properties.getGroupId();
        if (groupId <= 0 || text == null || text.isBlank()) {
            return false;
        }
        return sendGroupMessage(groupId, text.strip());
    }

    private boolean sendGroupMessage(long groupId, String text) {
        WebSocket current = socket;
        if (!connected || current == null) {
            LOGGER.warn("OneBot 未连接，跳过发送群消息");
            return false;
        }
        try {
            ObjectNode action = mapper.createObjectNode();
            action.put("action", "send_group_msg");
            ObjectNode params = action.putObject("params");
            params.put("group_id", groupId);
            ArrayNode message = params.putArray("message");
            ObjectNode segment = message.addObject();
            segment.put("type", "text");
            segment.putObject("data").put("text", text);
            action.put("echo", UUID.randomUUID().toString());
            current.sendText(mapper.writeValueAsString(action), true).exceptionally(error -> {
                LOGGER.warn("发送 OneBot 群消息失败：{}", rootCauseName(error));
                return null;
            });
            return true;
        } catch (Exception exception) {
            LOGGER.warn("构造 OneBot 群消息失败：{}", exception.getClass().getSimpleName());
            return false;
        }
    }

    record Outgoing(long groupId, String text) {
    }

    private record Parsed(boolean mentioned, String text) {
    }
}
