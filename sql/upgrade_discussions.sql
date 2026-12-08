-- 既有 MySQL 数据库：部署推荐帖子功能前执行。
ALTER TABLE `posts` MODIFY COLUMN `kind` ENUM('BLOG', 'VIDEO', 'DISCUSSION') NOT NULL;
