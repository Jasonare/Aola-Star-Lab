-- MySQL 8.0: run once on an existing aola_lab database without the cover columns.
USE `aola_lab`;

ALTER TABLE `posts`
    ADD COLUMN `cover_key` VARCHAR(100) NULL AFTER `file_type`,
    ADD COLUMN `cover_type` VARCHAR(100) NULL AFTER `cover_key`;
