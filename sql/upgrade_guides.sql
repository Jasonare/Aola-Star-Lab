-- MySQL 8.0: select aola_lab (or the intended database) before running.
-- Safe to re-run; it creates empty structures only and preserves any existing guide data.
CREATE TABLE IF NOT EXISTS `guide_snapshot` (
    `id` TINYINT NOT NULL,
    `version` BIGINT NOT NULL,
    `nodes_json` LONGTEXT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `CHK_guide_snapshot_id` CHECK (`id` = 1),
    CONSTRAINT `CHK_guide_snapshot_version` CHECK (`version` >= 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

INSERT INTO `guide_snapshot` (`id`, `version`, `nodes_json`) VALUES (1, 0, '[]')
ON DUPLICATE KEY UPDATE `id` = `id`;

CREATE TABLE IF NOT EXISTS `guide_images` (
    `id` CHAR(36) NOT NULL,
    `file_key` VARCHAR(100) NOT NULL,
    `mime_type` VARCHAR(32) NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `CHK_guide_images_mime` CHECK (`mime_type` IN ('image/jpeg', 'image/png', 'image/webp'))
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
