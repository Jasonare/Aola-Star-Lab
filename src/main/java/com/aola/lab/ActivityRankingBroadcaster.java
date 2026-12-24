package com.aola.lab;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 活动期内每天 10:00 与 22:00 向已配置的 QQ 群推送双dan活动积分榜前 10 名。
 * 排行榜顺序与网站活动排名完全一致，包含 0 分用户；消息为纯文本，不包含链接。
 */
@Component
public class ActivityRankingBroadcaster {
    private static final Logger LOGGER = LoggerFactory.getLogger(ActivityRankingBroadcaster.class);
    private static final String ACTIVITY_KEY = "双dan活动";
    private static final int TOP_LIMIT = 10;
    private static final ZoneId ACTIVITY_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final BotProperties properties;
    private final LabService labService;
    private final OfficialQqApi officialQqApi;
    private final ObjectProvider<OneBotGateway> oneBotGatewayProvider;
    private final Clock clock;

    public ActivityRankingBroadcaster(BotProperties properties, LabService labService,
            OfficialQqApi officialQqApi, ObjectProvider<OneBotGateway> oneBotGatewayProvider, Clock clock) {
        this.properties = properties;
        this.labService = labService;
        this.officialQqApi = officialQqApi;
        this.oneBotGatewayProvider = oneBotGatewayProvider;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.bot.ranking-announcement-cron:0 0 10,22 * * *}", zone = "Asia/Shanghai")
    public void scheduledBroadcast() {
        try {
            broadcast();
        } catch (RuntimeException exception) {
            LOGGER.warn("定时推送活动积分榜失败：{}", exception.getClass().getSimpleName());
        }
    }

    /** 在活动期内向已配置的群推送前 10 名积分榜，返回是否已提交发送。 */
    public boolean broadcast() {
        if (!properties.isEnabled() || !properties.isRankingAnnouncementEnabled()) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now(clock.withZone(ACTIVITY_ZONE));
        LocalDate today = now.toLocalDate();
        if (today.isBefore(LabService.ACTIVITY_START_DATE) || today.isAfter(LabService.ACTIVITY_END_DATE)) {
            return false;
        }
        String message = buildMessage(now, labService.activityTop(ACTIVITY_KEY, TOP_LIMIT));
        if (properties.isOfficialChannel()) {
            String groupOpenid = properties.getOfficial().getGroupOpenid();
            if (groupOpenid == null || groupOpenid.isBlank()) {
                LOGGER.warn("未配置 QQ 官方群 group_openid，跳过活动积分榜推送");
                return false;
            }
            boolean sent = officialQqApi.sendGroupActiveMessage(groupOpenid.trim(), message);
            if (sent) {
                LOGGER.info("已向 QQ 群推送双dan活动积分榜，时间={}", now.format(TIME_FORMAT));
            } else {
                LOGGER.warn("推送双dan活动积分榜失败，时间={}", now.format(TIME_FORMAT));
            }
            return sent;
        }
        OneBotGateway oneBotGateway = oneBotGatewayProvider.getIfAvailable();
        if (oneBotGateway == null) {
            LOGGER.warn("OneBot 通道未就绪，跳过活动积分榜推送");
            return false;
        }
        boolean sent = oneBotGateway.sendGroupMessageToConfiguredGroup(message);
        if (sent) {
            LOGGER.info("已通过 OneBot 推送双dan活动积分榜，时间={}", now.format(TIME_FORMAT));
        } else {
            LOGGER.warn("OneBot 推送双dan活动积分榜失败，时间={}", now.format(TIME_FORMAT));
        }
        return sent;
    }

    String buildMessage(LocalDateTime now, List<LabService.ActivityRankEntry> ranking) {
        StringBuilder builder = new StringBuilder();
        builder.append("【双dan活动积分榜】\n");
        builder.append("统计时间：").append(now.format(TIME_FORMAT)).append('\n');
        if (ranking == null || ranking.isEmpty()) {
            builder.append("当前暂无上榜用户，快来发布内容赢取活动积分吧！\n");
        } else {
            int rank = 1;
            for (LabService.ActivityRankEntry entry : ranking) {
                builder.append(rank++).append(". ").append(entry.username()).append(" - ")
                        .append(entry.points()).append(" 分\n");
            }
        }
        builder.append("积分获取与兑换截止至 ").append(LabService.ACTIVITY_END_DATE).append("（含当天）。");
        return builder.toString();
    }
}
