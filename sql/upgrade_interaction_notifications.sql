-- 消息中心：为帖子、文章和视频保存点赞及评论互动，read_at 为空表示待手动确认。
CREATE TABLE IF NOT EXISTS `interaction_notifications` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `recipient_id` BIGINT NOT NULL,
    `actor_id` BIGINT NOT NULL,
    `post_id` BIGINT NOT NULL,
    `type` VARCHAR(16) NOT NULL,
    `comment_id` BIGINT NULL,
    `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    `read_at` DATETIME(6) NULL,
    PRIMARY KEY (`id`),
    KEY `idx_notification_recipient_read` (`recipient_id`, `read_at`),
    KEY `idx_notification_recipient_type` (`recipient_id`, `type`, `read_at`),
    KEY `idx_notification_actor` (`actor_id`),
    KEY `idx_notification_post` (`post_id`),
    KEY `idx_notification_comment` (`comment_id`)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
