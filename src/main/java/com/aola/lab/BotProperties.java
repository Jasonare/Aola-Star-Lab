package com.aola.lab;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.bot")
public class BotProperties {
    private boolean enabled;
    private long groupId;
    private long selfId;
    private int cooldownSeconds = 8;
    private int maxResults = 5;
    private String publicUrl = "http://106.54.208.184:8082";
    private OneBot onebot = new OneBot();
    private Llm llm = new Llm();

    @Getter
    @Setter
    public static class OneBot {
        private String wsUrl = "ws://127.0.0.1:3001";
        private String accessToken = "";
    }

    @Getter
    @Setter
    public static class Llm {
        private String baseUrl = "https://api.deepseek.com/v1";
        private String apiKey = "";
        private String model = "deepseek-chat";
        private int timeoutSeconds = 30;
        private int maxTokens = 600;
    }
}
