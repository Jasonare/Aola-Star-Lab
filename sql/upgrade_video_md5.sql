-- 既有 MySQL 数据库：部署视频 MD5 去重前执行。
-- 执行前请备份目标数据库；仅对缺少字段的 posts 表新增字段，并补齐唯一索引。
USE `aola_lab`;

SET @has_file_md5 = (
    SELECT COUNT(*)
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'posts'
      AND column_name = 'file_md5'
);

SET @add_file_md5 = IF(
    @has_file_md5 = 0,
    'ALTER TABLE `posts` ADD COLUMN `file_md5` VARCHAR(32) NULL AFTER `file_type`',
    'SELECT 1'
);

PREPARE stmt FROM @add_file_md5;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_md5_index = (
    SELECT COUNT(*)
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name = 'posts'
      AND index_name = 'uk_posts_file_md5'
);

SET @add_md5_index = IF(
    @has_md5_index = 0,
    'ALTER TABLE `posts` ADD UNIQUE KEY `uk_posts_file_md5` (`file_md5`)',
    'SELECT 1'
);

PREPARE stmt FROM @add_md5_index;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
