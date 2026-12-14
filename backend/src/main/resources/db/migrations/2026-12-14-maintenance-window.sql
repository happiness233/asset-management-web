-- ===================================================================
--  站点维护：增加维护时段（自动开启 / 自动关闭）
--
--  背景：维护配置复用 sys_feature_switch 的 SITE_MAINTENANCE 行。
--  新增两个可空时间字段，只对这一行有意义，其它功能开关行为 NULL。
--  定时任务每 5 分钟检查：到 window_start 自动开启维护，到 window_end 自动关闭。
--  人工开关维护时会清空时段（人工接管优先）。
--
--  幂等：用 information_schema 判断列是否已存在，可重复执行。
--
--  执行：
--    mysql -uroot --default-character-set=utf8mb4 asset_platform < backend/src/main/resources/db/migrations/2026-12-14-maintenance-window.sql
-- ===================================================================
USE `asset_platform`;

SET @db := DATABASE();

-- MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，用存储过程式动态 SQL 幂等添加
SET @sql := (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `sys_feature_switch` ADD COLUMN `window_start` DATETIME DEFAULT NULL COMMENT ''维护时段开始'' AFTER `eta`',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'sys_feature_switch' AND COLUMN_NAME = 'window_start'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `sys_feature_switch` ADD COLUMN `window_end` DATETIME DEFAULT NULL COMMENT ''维护时段结束'' AFTER `window_start`',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'sys_feature_switch' AND COLUMN_NAME = 'window_end'
);
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
