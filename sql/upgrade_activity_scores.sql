-- 活动积分表升级：在原 activity_scores(points) 表基础上增加积分分类字段。
-- 执行前请确认 activity_scores 已由旧版脚本创建。
ALTER TABLE activity_scores ADD COLUMN total_points BIGINT NOT NULL DEFAULT 0;
ALTER TABLE activity_scores ADD COLUMN general_points BIGINT NOT NULL DEFAULT 0;
ALTER TABLE activity_scores ADD COLUMN redeem_points BIGINT NOT NULL DEFAULT 0;
UPDATE activity_scores SET general_points = points, total_points = points WHERE total_points = 0 AND points <> 0;
ALTER TABLE posts ADD COLUMN activity_points_awarded BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS activity_redeem_codes (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    redeem_type VARCHAR(80) NOT NULL,
    redeem_code VARCHAR(32) NOT NULL,
    redeemed_at TIMESTAMP NULL,
    CONSTRAINT fk_redeem_code_user FOREIGN KEY (user_id) REFERENCES app_users(id),
    CONSTRAINT uk_redeem_code UNIQUE (redeem_code),
    INDEX idx_redeem_user_type (user_id, redeem_type)
);
