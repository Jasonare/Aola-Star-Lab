-- 历史点赞、评论及评论回复补入消息中心；使用 ON DUPLICATE KEY UPDATE id = id 保证重复执行不覆盖已读状态。
-- 历史记录只为现存互动创建，作者自己的点赞和评论不生成通知。
INSERT INTO `interaction_notifications`
    (`recipient_id`, `actor_id`, `post_id`, `type`, `comment_id`, `created_at`, `read_at`)
SELECT p.author_id, l.user_id, l.post_id, 'LIKE', NULL, l.created_at, NULL
FROM `post_likes` l
JOIN `posts` p ON p.id = l.post_id
JOIN `app_users` recipient ON recipient.id = p.author_id
WHERE l.user_id <> p.author_id
ON DUPLICATE KEY UPDATE `interaction_notifications`.`id` = `interaction_notifications`.`id`;

INSERT INTO `interaction_notifications`
    (`recipient_id`, `actor_id`, `post_id`, `type`, `comment_id`, `created_at`, `read_at`)
SELECT p.author_id, c.author_id, c.post_id, 'COMMENT', c.id, c.created_at, NULL
FROM `comments` c
JOIN `posts` p ON p.id = c.post_id
JOIN `app_users` recipient ON recipient.id = p.author_id
WHERE c.parent_id IS NULL
  AND c.author_id <> p.author_id
ON DUPLICATE KEY UPDATE `interaction_notifications`.`id` = `interaction_notifications`.`id`;

INSERT INTO `interaction_notifications`
    (`recipient_id`, `actor_id`, `post_id`, `type`, `comment_id`, `created_at`, `read_at`)
SELECT parent.author_id, c.author_id, c.post_id, 'COMMENT', c.id, c.created_at, NULL
FROM `comments` c
JOIN `comments` parent ON parent.id = c.parent_id
JOIN `app_users` recipient ON recipient.id = parent.author_id
WHERE c.parent_id IS NOT NULL
  AND c.author_id <> parent.author_id
ON DUPLICATE KEY UPDATE `interaction_notifications`.`id` = `interaction_notifications`.`id`;
