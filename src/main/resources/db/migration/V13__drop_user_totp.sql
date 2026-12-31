-- 撤销两步验证（TOTP）功能：删除 V11 添加的相关列
-- 说明：V11 / V12 已在生产应用，不能删除历史迁移文件（Flyway 会校验），撤销一律用新迁移。
-- t_user.enabled（V12，账号停用功能）保留。
ALTER TABLE t_user
    DROP COLUMN totp_secret,
    DROP COLUMN totp_enabled;
