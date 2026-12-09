-- 既有 MySQL 数据库：部署推荐帖子置顶字段前执行。
-- 执行前请备份目标数据库；仅对缺少字段的 posts 表执行新增。
USE `aola_lab`;

SET @has_recommended_pinned = (
    SELECT COUNT(*)
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'posts'
      AND column_name = 'recommended_pinned'
);

SET @add_recommended_pinned = IF(
    @has_recommended_pinned = 0,
    'ALTER TABLE `posts` ADD COLUMN `recommended_pinned` BIT NOT NULL DEFAULT 0',
    'SELECT 1'
);

PREPARE stmt FROM @add_recommended_pinned;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
