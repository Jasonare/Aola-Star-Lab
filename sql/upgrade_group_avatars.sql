-- 为已有平台群组添加可选头像。旧群组继续显示默认图标。
ALTER TABLE `platform_groups`
    ADD COLUMN `avatar_key` VARCHAR(80) NULL,
    ADD COLUMN `avatar_type` VARCHAR(32) NULL;
