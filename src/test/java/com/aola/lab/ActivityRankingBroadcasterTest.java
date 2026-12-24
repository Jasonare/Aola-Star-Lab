package com.aola.lab;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ActivityRankingBroadcasterTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String ACTIVITY_KEY = "双dan活动";

    private BotProperties officialProperties() {
        BotProperties properties = new BotProperties();
        properties.setEnabled(true);
        properties.setChannel("official");
        properties.getOfficial().setGroupOpenid("GROUP_1");
        return properties;
    }

    @Test
    @SuppressWarnings("unchecked")
    void broadcastsTopTenDuringActivityPeriod() {
        BotProperties properties = officialProperties();
        LabService labService = mock(LabService.class);
        OfficialQqApi api = mock(OfficialQqApi.class);
        ObjectProvider<OneBotGateway> provider = mock(ObjectProvider.class);
        when(labService.activityTop(ACTIVITY_KEY, 10)).thenReturn(List.of(
                new LabService.ActivityRankEntry("张三", 120),
                new LabService.ActivityRankEntry("李四", 95),
                new LabService.ActivityRankEntry("王五", 30)));
        when(api.sendGroupActiveMessage(anyString(), anyString())).thenReturn(true);
        Clock clock = Clock.fixed(Instant.parse("2026-12-28T02:00:00Z"), ZONE);
        ActivityRankingBroadcaster broadcaster = new ActivityRankingBroadcaster(
                properties, labService, api, provider, clock);

        assertThat(broadcaster.broadcast()).isTrue();

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(api).sendGroupActiveMessage(eq("GROUP_1"), captor.capture());
        String message = captor.getValue();
        assertThat(message).contains("【双dan活动积分榜】", "统计时间：12-28 10:00",
                "1. 张三 - 120 分", "2. 李四 - 95 分", "3. 王五 - 30 分", "2027-01-10");
        assertThat(message).doesNotContain("http", "www.");
    }

    @Test
    @SuppressWarnings("unchecked")
    void skipsBeforeActivityStartsAndAfterItEnds() {
        BotProperties properties = officialProperties();
        LabService labService = mock(LabService.class);
        OfficialQqApi api = mock(OfficialQqApi.class);
        ObjectProvider<OneBotGateway> provider = mock(ObjectProvider.class);

        Clock beforeStart = Clock.fixed(Instant.parse("2026-12-27T02:00:00Z"), ZONE);
        ActivityRankingBroadcaster before = new ActivityRankingBroadcaster(
                properties, labService, api, provider, beforeStart);
        assertThat(before.broadcast()).isFalse();

        Clock afterEnd = Clock.fixed(Instant.parse("2027-01-11T02:00:00Z"), ZONE);
        ActivityRankingBroadcaster after = new ActivityRankingBroadcaster(
                properties, labService, api, provider, afterEnd);
        assertThat(after.broadcast()).isFalse();

        verify(labService, never()).activityTop(anyString(), anyInt());
        verify(api, never()).sendGroupActiveMessage(anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void officialChannelRequiresGroupOpenid() {
        BotProperties properties = officialProperties();
        properties.getOfficial().setGroupOpenid("");
        LabService labService = mock(LabService.class);
        OfficialQqApi api = mock(OfficialQqApi.class);
        ObjectProvider<OneBotGateway> provider = mock(ObjectProvider.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-31T14:00:00Z"), ZONE);
        ActivityRankingBroadcaster broadcaster = new ActivityRankingBroadcaster(
                properties, labService, api, provider, clock);

        assertThat(broadcaster.broadcast()).isFalse();
        verify(api, never()).sendGroupActiveMessage(anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void broadcastsThroughOneBotChannelAndHandlesEmptyRanking() {
        BotProperties properties = new BotProperties();
        properties.setEnabled(true);
        properties.setChannel("onebot");
        properties.setGroupId(1082825670L);
        LabService labService = mock(LabService.class);
        when(labService.activityTop(ACTIVITY_KEY, 10)).thenReturn(List.of());
        OfficialQqApi api = mock(OfficialQqApi.class);
        OneBotGateway gateway = mock(OneBotGateway.class);
        when(gateway.sendGroupMessageToConfiguredGroup(anyString())).thenReturn(true);
        ObjectProvider<OneBotGateway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gateway);
        Clock clock = Clock.fixed(Instant.parse("2027-01-10T14:00:00Z"), ZONE);
        ActivityRankingBroadcaster broadcaster = new ActivityRankingBroadcaster(
                properties, labService, api, provider, clock);

        assertThat(broadcaster.broadcast()).isTrue();

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(gateway).sendGroupMessageToConfiguredGroup(captor.capture());
        assertThat(captor.getValue()).contains("统计时间：01-10 22:00", "当前暂无上榜用户");
        verify(api, never()).sendGroupActiveMessage(anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void disabledFlagStopsBroadcast() {
        BotProperties properties = officialProperties();
        properties.setRankingAnnouncementEnabled(false);
        LabService labService = mock(LabService.class);
        OfficialQqApi api = mock(OfficialQqApi.class);
        ObjectProvider<OneBotGateway> provider = mock(ObjectProvider.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-31T02:00:00Z"), ZONE);
        ActivityRankingBroadcaster broadcaster = new ActivityRankingBroadcaster(
                properties, labService, api, provider, clock);

        assertThat(broadcaster.broadcast()).isFalse();
        verify(api, never()).sendGroupActiveMessage(anyString(), anyString());
    }
}
