package com.aola.lab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OfficialQqBotTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void officialGatewayOnlyRepliesInAllowedGroupAndDeduplicates() throws Exception {
        BotProperties properties = new BotProperties();
        properties.setChannel("official");
        properties.getOfficial().setGroupOpenid("GROUP_OPENID_1");
        BotService botService = mock(BotService.class);
        OfficialQqApi api = mock(OfficialQqApi.class);
        when(botService.reply("GROUP_OPENID_1", "MEMBER_1", "蓝宝石怎么获得")).thenReturn("建议查看站内攻略");
        when(api.sendGroupMessage("GROUP_OPENID_1", "MSG_1", "建议查看站内攻略")).thenReturn(true);
        OfficialQqGateway gateway = new OfficialQqGateway(properties, botService, api, mapper);
        try {
            JsonNode event = mapper.readTree("{\"id\":\"MSG_1\",\"group_openid\":\"GROUP_OPENID_1\","
                    + "\"content\":\" 蓝宝石怎么获得 \",\"author\":{\"member_openid\":\"MEMBER_1\",\"bot\":false}}");
            gateway.handleGroupEvent(event);
            gateway.handleGroupEvent(event);
            verify(botService, times(1)).reply("GROUP_OPENID_1", "MEMBER_1", "蓝宝石怎么获得");
            verify(api, times(1)).sendGroupMessage("GROUP_OPENID_1", "MSG_1", "建议查看站内攻略");

            JsonNode otherGroup = mapper.readTree("{\"id\":\"MSG_2\",\"group_openid\":\"GROUP_OPENID_2\","
                    + "\"content\":\"蓝宝石怎么获得\",\"author\":{\"member_openid\":\"MEMBER_1\",\"bot\":false}}");
            JsonNode botAuthor = mapper.readTree("{\"id\":\"MSG_3\",\"group_openid\":\"GROUP_OPENID_1\","
                    + "\"content\":\"蓝宝石怎么获得\",\"author\":{\"member_openid\":\"MEMBER_2\",\"bot\":true}}");
            JsonNode missingId = mapper.readTree("{\"group_openid\":\"GROUP_OPENID_1\","
                    + "\"content\":\"蓝宝石怎么获得\",\"author\":{\"member_openid\":\"MEMBER_1\"}}");
            gateway.handleGroupEvent(otherGroup);
            gateway.handleGroupEvent(botAuthor);
            gateway.handleGroupEvent(missingId);
            verify(botService, times(1)).reply(anyString(), anyString(), anyString());
            verify(api, times(1)).sendGroupMessage(anyString(), anyString(), anyString());
        } finally {
            gateway.stop();
        }
    }

    @Test
    void officialGatewayLogsGroupOpenidWhenAllowListIsEmpty() throws Exception {
        BotProperties properties = new BotProperties();
        properties.setChannel("official");
        BotService botService = mock(BotService.class);
        OfficialQqApi api = mock(OfficialQqApi.class);
        OfficialQqGateway gateway = new OfficialQqGateway(properties, botService, api, mapper);
        try {
            JsonNode event = mapper.readTree("{\"id\":\"MSG_9\",\"group_openid\":\"DISCOVER_OPENID\","
                    + "\"content\":\"你好\",\"author\":{\"member_openid\":\"MEMBER_9\",\"bot\":false}}");
            assertThat(gateway.buildReply(event)).isEmpty();
            verify(botService, times(0)).reply(anyString(), anyString(), anyString());
        } finally {
            gateway.stop();
        }
    }

    @Test
    void officialApiCachesTokenAndSendsPassiveGroupReply() throws Exception {
        AtomicInteger tokenCalls = new AtomicInteger();
        AtomicReference<String> gatewayAuth = new AtomicReference<>();
        AtomicReference<String> sendAuth = new AtomicReference<>();
        AtomicReference<String> sendBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/app/getAppAccessToken", exchange -> {
            exchange.getRequestBody().readAllBytes();
            tokenCalls.incrementAndGet();
            respond(exchange, 200, "{\"access_token\":\"token-1\",\"expires_in\":\"7200\"}");
        });
        server.createContext("/gateway", exchange -> {
            gatewayAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200, "{\"url\":\"wss://gateway.example/websocket/\"}");
        });
        server.createContext("/v2/groups/GROUP_OPENID/messages", exchange -> {
            sendAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            sendBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "{\"id\":\"reply-1\"}");
        });
        server.start();
        try {
            BotProperties properties = new BotProperties();
            properties.getOfficial().setAppId("app-1");
            properties.getOfficial().setAppSecret("secret-1");
            properties.getOfficial().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            OfficialQqApi api = new OfficialQqApi(properties, mapper);
            assertThat(api.gatewayUrl()).isEqualTo("wss://gateway.example/websocket/");
            assertThat(api.sendGroupMessage("GROUP_OPENID", "MSG_1", " 你好 ")).isTrue();
            assertThat(tokenCalls.get()).isEqualTo(1);
            assertThat(gatewayAuth.get()).isEqualTo("QQBot token-1");
            assertThat(sendAuth.get()).isEqualTo("QQBot token-1");
            JsonNode payload = mapper.readTree(sendBody.get());
            assertThat(payload.path("msg_type").asInt()).isEqualTo(0);
            assertThat(payload.path("content").asText()).isEqualTo("你好");
            assertThat(payload.path("msg_id").asText()).isEqualTo("MSG_1");
            assertThat(payload.path("msg_seq").asInt()).isEqualTo(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void officialApiRefreshesTokenOnceWhenExpired() throws Exception {
        AtomicInteger tokenCalls = new AtomicInteger();
        AtomicInteger sendCalls = new AtomicInteger();
        List<String> sendAuths = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/app/getAppAccessToken", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int call = tokenCalls.incrementAndGet();
            respond(exchange, 200, "{\"access_token\":\"token-" + call + "\",\"expires_in\":7200}");
        });
        server.createContext("/v2/groups/GROUP_OPENID/messages", exchange -> {
            exchange.getRequestBody().readAllBytes();
            sendAuths.add(exchange.getRequestHeaders().getFirst("Authorization"));
            if (sendCalls.incrementAndGet() == 1) {
                respond(exchange, 401, "{\"err_code\":40011027,\"message\":\"AccessToken无效或过期\"}");
            } else {
                respond(exchange, 200, "{\"id\":\"reply-2\"}");
            }
        });
        server.start();
        try {
            BotProperties properties = new BotProperties();
            properties.getOfficial().setAppId("app-1");
            properties.getOfficial().setAppSecret("secret-1");
            properties.getOfficial().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            OfficialQqApi api = new OfficialQqApi(properties, mapper);
            assertThat(api.sendGroupMessage("GROUP_OPENID", "MSG_2", "内容")).isTrue();
            assertThat(tokenCalls.get()).isEqualTo(2);
            assertThat(sendCalls.get()).isEqualTo(2);
            assertThat(sendAuths).containsExactly("QQBot token-1", "QQBot token-2");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void officialApiSendsActiveGroupMessageWithoutMsgId() throws Exception {
        AtomicReference<String> sendBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/app/getAppAccessToken", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "{\"access_token\":\"token-1\",\"expires_in\":\"7200\"}");
        });
        server.createContext("/v2/groups/GROUP_OPENID/messages", exchange -> {
            sendBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "{\"id\":\"active-1\"}");
        });
        server.start();
        try {
            BotProperties properties = new BotProperties();
            properties.getOfficial().setAppId("app-1");
            properties.getOfficial().setAppSecret("secret-1");
            properties.getOfficial().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            OfficialQqApi api = new OfficialQqApi(properties, mapper);
            assertThat(api.sendGroupActiveMessage("GROUP_OPENID", "【双dan活动积分榜】\n1. 张三 - 120 分")).isTrue();
            JsonNode payload = mapper.readTree(sendBody.get());
            assertThat(payload.path("msg_type").asInt()).isEqualTo(0);
            assertThat(payload.path("content").asText()).contains("双dan活动积分榜", "张三");
            assertThat(payload.has("msg_id")).isFalse();
            assertThat(payload.has("msg_seq")).isFalse();
        } finally {
            server.stop(0);
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
