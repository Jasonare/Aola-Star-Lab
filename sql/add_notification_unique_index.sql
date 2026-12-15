-- 在已完成升级的 interaction_notifications 上防止消息重复插入；NULL 评论代表点赞，统一归一为 0。
-- 不改动点赞、评论或消息的读取状态。若库中已有重复记录，应先查重再决定处理。
ALTER TABLE `interaction_notifications`
    ADD UNIQUE KEY `UK_notification_interaction` (
        `recipient_id`, `type`, `post_id`, `actor_id`, (COALESCE(`comment_id`, 0))
    );
