-- 为已有数据库补齐文章/帖子/视频积分发放标记字段。
-- 仅在 posts 表尚未存在该字段时执行 ALTER，重复执行安全。
SET @column_exists := (
    SELECT COUNT(*)
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'posts'
      AND column_name = 'activity_points_awarded'
);
SET @sql := IF(
    @column_exists = 0,
    'ALTER TABLE posts ADD COLUMN activity_points_awarded BIT NOT NULL DEFAULT b''0''',
    'SELECT 1'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
