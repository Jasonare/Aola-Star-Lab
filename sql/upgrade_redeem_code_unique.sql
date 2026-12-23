-- 同一用户 + 同一兑换码 TYPE 只保留一个兑换码，并添加唯一约束。
-- 适用于已执行过 upgrade_activity_scores.sql 的数据库，重复执行安全。
-- 清理规则：同一 (user_id, redeem_type) 下优先保留已使用的记录，其次保留 id 最小的记录；
-- 若某用户已有已使用的兑换码，其多余的未使用兑换码会被删除，避免同一 TYPE 再次兑换。
DELETE c FROM activity_redeem_codes c
JOIN activity_redeem_codes keep
  ON c.user_id = keep.user_id
 AND c.redeem_type = keep.redeem_type
 AND (
      (keep.redeemed_at IS NOT NULL AND c.redeemed_at IS NULL)
      OR (keep.redeemed_at IS NOT NULL AND c.redeemed_at IS NOT NULL AND keep.id < c.id)
      OR (keep.redeemed_at IS NULL AND c.redeemed_at IS NULL AND keep.id < c.id)
 );

SET @index_exists := (
    SELECT COUNT(*)
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name = 'activity_redeem_codes'
      AND index_name = 'uk_redeem_user_type'
);
SET @sql := IF(
    @index_exists = 0,
    'ALTER TABLE activity_redeem_codes ADD UNIQUE KEY uk_redeem_user_type (user_id, redeem_type)',
    'SELECT 1'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
