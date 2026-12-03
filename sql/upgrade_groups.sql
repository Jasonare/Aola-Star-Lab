-- Platform Groups: group-based content isolation
-- Run against the aola_lab database.

CREATE TABLE `platform_groups` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `name` VARCHAR(50) NOT NULL,
    `description` VARCHAR(200),
    `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (`id`),
    CONSTRAINT `UK_platform_groups_name` UNIQUE (`name`)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- Add group_id to posts, resources; nullable — null means unassigned legacy
ALTER TABLE `posts` ADD COLUMN `group_id` BIGINT NULL;
ALTER TABLE `posts` ADD CONSTRAINT `FK_posts_group` FOREIGN KEY (`group_id`) REFERENCES `platform_groups` (`id`) ON DELETE SET NULL;

ALTER TABLE `resources` ADD COLUMN `group_id` BIGINT NULL;
ALTER TABLE `resources` ADD CONSTRAINT `FK_resources_group` FOREIGN KEY (`group_id`) REFERENCES `platform_groups` (`id`) ON DELETE SET NULL;

-- guide_snapshot: add group_id so each group has its own guide content
ALTER TABLE `guide_snapshot` ADD COLUMN `group_id` BIGINT NULL UNIQUE;
ALTER TABLE `guide_snapshot` ADD CONSTRAINT `FK_guide_snapshot_group` FOREIGN KEY (`group_id`) REFERENCES `platform_groups` (`id`) ON DELETE CASCADE;
ALTER TABLE `guide_snapshot` DROP CHECK `CHK_guide_snapshot_id`;
ALTER TABLE `guide_snapshot` DROP PRIMARY KEY;
ALTER TABLE `guide_snapshot` ADD PRIMARY KEY (`id`);
-- Allow multiple snapshot rows (one per group + legacy singleton)

-- Create the default group 回忆之风
INSERT INTO `platform_groups` (`id`, `name`, `description`) VALUES (1, '回忆之风', '奥拉星怀旧社区默认群组，包含所有现有内容和资源。');

-- Bind all existing content to 回忆之风
UPDATE `posts` SET `group_id` = 1 WHERE `group_id` IS NULL;
UPDATE `resources` SET `group_id` = 1 WHERE `group_id` IS NULL;

-- Bind existing guide_snapshot row (id=1) to 回忆之风
UPDATE `guide_snapshot` SET `group_id` = 1 WHERE `id` = 1;