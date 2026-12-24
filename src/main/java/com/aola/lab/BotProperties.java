package com.aola.lab;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.bot")
public class BotProperties {
    private boolean enabled;
    /** 接入通道：onebot（NapCat 等）或 official（QQ 开放平台机器人）。 */
    private String channel = "onebot";
    private long groupId;
    private long selfId;
    private int cooldownSeconds = 8;
    private int maxResults = 5;
    private String publicUrl = "http://106.54.208.184:8082";
    /** 活动期内每天定时向群里推送双dan活动积分榜前 10 名。 */
    private boolean rankingAnnouncementEnabled = true;
    private String rankingAnnouncementCron = "0 0 10,22 * * *";
    private OneBot onebot = new OneBot();
    private Official official = new Official();
    private Llm llm = new Llm();

    public boolean isOfficialChannel() {
        return "official".equalsIgnoreCase(channel == null ? "" : channel.trim());
    }

    public boolean isOneBotChannel() {
        return !isOfficialChannel();
    }

    @Getter
    @Setter
    public static class OneBot {
        private String wsUrl = "ws://127.0.0.1:3001";
        private String accessToken = "";
    }

    @Getter
    @Setter
    public static class Official {
        private String appId = "";
        private String appSecret = "";
        private String baseUrl = "https://api.bot.qq.com";
        private String groupOpenid = "";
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
