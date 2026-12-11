-- ===================================================================
--  数据库账号与权限（最小权限原则）
--
--  为什么需要：应用一直用 root 连库。审计表（sys_operation_log /
--  sys_user_login_log）是"事后追责"的唯一凭据，应用账号能改能删它，
--  等于让被审计的人自己保管账本——代码里没写 UPDATE/DELETE 不代表
--  出了注入、误操作或连接池被拿到时也删不掉。
--
--  三个账号：
--    asset_migrator  建表/改表用（DDL + 授权），只在发布时人工使用
--    asset_app       应用运行账号：业务表增删改查全给，
--                    **审计表只给 SELECT + INSERT**
--    asset_auditor   审计只读：给合规/运维查审计，不能写任何东西
--
--  执行（需要 root 或具备 GRANT 的账号；可重复执行）：
--    mysql -uroot -p < backend/src/main/resources/db/grants.sql
--
--  为什么用存储过程逐表授权：MySQL 不支持"库级授权 + 表级收回"
--  （REVOKE 只能收回同层级已显式授予的权限），所以必须跳过审计表逐张 GRANT。
--  **新增表后重跑本脚本**，否则新表应用账号没有权限。
--
--  生产务必把三个密码换成随机值，并通过环境变量注入应用：
--    DB_USER=asset_app  DB_PASSWORD=<随机值>
-- ===================================================================

-- 前置：库与表已由 schema.sql 建好（本脚本不做 DDL）
USE `asset_platform`;

DELIMITER $$

DROP PROCEDURE IF EXISTS sp_grant_app$$
CREATE PROCEDURE sp_grant_app()
BEGIN
    DECLARE done INT DEFAULT 0;
    DECLARE t VARCHAR(64);
    DECLARE cur CURSOR FOR
        SELECT TABLE_NAME
        FROM information_schema.TABLES
        WHERE TABLE_SCHEMA = 'asset_platform'
          AND TABLE_TYPE = 'BASE TABLE'
          AND TABLE_NAME NOT IN ('sys_operation_log', 'sys_user_login_log')
        ORDER BY TABLE_NAME;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = 1;

    OPEN cur;
    read_loop:
    LOOP
        FETCH cur INTO t;
        IF done = 1 THEN
            LEAVE read_loop;
        END IF;
        SET @s = CONCAT('GRANT SELECT, INSERT, UPDATE, DELETE ON `asset_platform`.`',
                        t, '` TO ''asset_app''@''%''');
        PREPARE st FROM @s;
        EXECUTE st;
        DEALLOCATE PREPARE st;
    END LOOP;
    CLOSE cur;
END$$

DELIMITER ;

-- -------------------------------------------------------------------
-- 1. 业务运行账号
-- -------------------------------------------------------------------
CREATE USER IF NOT EXISTS 'asset_app'@'%' IDENTIFIED BY 'asset_app_dev_pwd';
ALTER USER 'asset_app'@'%' IDENTIFIED BY 'asset_app_dev_pwd';
-- 先清干净再重授，保证幂等（重复执行不会越积越多）
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'asset_app'@'%';

CALL sp_grant_app();

-- 审计表：只能追加与读取
GRANT SELECT, INSERT ON `asset_platform`.`sys_operation_log` TO 'asset_app'@'%';
GRANT SELECT, INSERT ON `asset_platform`.`sys_user_login_log` TO 'asset_app'@'%';

-- 日志按期清理：只给存储过程的执行权，不给 DELETE。
-- 过程不存在会直接报错——这比"默默少授权、到运行时 1142"好排查。
GRANT EXECUTE ON PROCEDURE `asset_platform`.`sp_purge_operation_log` TO 'asset_app'@'%';

-- -------------------------------------------------------------------
-- 2. 审计只读账号
-- -------------------------------------------------------------------
CREATE USER IF NOT EXISTS 'asset_auditor'@'%' IDENTIFIED BY 'asset_auditor_dev_pwd';
ALTER USER 'asset_auditor'@'%' IDENTIFIED BY 'asset_auditor_dev_pwd';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'asset_auditor'@'%';

GRANT SELECT ON `asset_platform`.`sys_operation_log` TO 'asset_auditor'@'%';
GRANT SELECT ON `asset_platform`.`sys_user_login_log` TO 'asset_auditor'@'%';
GRANT SELECT ON `asset_platform`.`sys_admin_session` TO 'asset_auditor'@'%';
GRANT SELECT ON `asset_platform`.`sys_sensitive_approval` TO 'asset_auditor'@'%';

-- -------------------------------------------------------------------
-- 3. 迁移账号（建表/改表/重跑本脚本时用）
-- -------------------------------------------------------------------
CREATE USER IF NOT EXISTS 'asset_migrator'@'%' IDENTIFIED BY 'asset_migrator_dev_pwd';
ALTER USER 'asset_migrator'@'%' IDENTIFIED BY 'asset_migrator_dev_pwd';
GRANT ALL PRIVILEGES ON `asset_platform`.* TO 'asset_migrator'@'%';

FLUSH PRIVILEGES;
DROP PROCEDURE IF EXISTS sp_grant_app;

-- -------------------------------------------------------------------
-- 4. 自检：asset_app 在审计表上应只有 INSERT,SELECT
-- -------------------------------------------------------------------
SELECT GRANTEE, TABLE_NAME, GROUP_CONCAT(PRIVILEGE_TYPE ORDER BY PRIVILEGE_TYPE) AS privs
FROM information_schema.TABLE_PRIVILEGES
WHERE TABLE_SCHEMA = 'asset_platform'
  AND TABLE_NAME IN ('sys_operation_log', 'sys_user_login_log')
  AND GRANTEE LIKE '''asset_app''%'
GROUP BY GRANTEE, TABLE_NAME;

-- 存储过程执行权不在 TABLE_PRIVILEGES 里，且本机 MySQL 没有 ROUTINE_PRIVILEGES 视图，
-- 所以这里不做查询自检——需要确认时手工执行：
--     SHOW GRANTS FOR 'asset_app'@'%';
-- 应能看到 `GRANT EXECUTE ON PROCEDURE \`asset_platform\`.\`sp_purge_operation_log\``。

SELECT COUNT(*) AS app_table_grants
FROM information_schema.TABLE_PRIVILEGES
WHERE TABLE_SCHEMA = 'asset_platform' AND GRANTEE LIKE '''asset_app''%';
