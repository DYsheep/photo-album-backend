-- 两步验证（TOTP）
-- totp_secret 为 Base32 编码的 160-bit 密钥；未启用或未开始设置时为 NULL
ALTER TABLE t_user
    ADD COLUMN totp_secret VARCHAR(64) NULL COMMENT 'TOTP 密钥（Base32）',
    ADD COLUMN totp_enabled TINYINT NOT NULL DEFAULT 0 COMMENT '是否启用 TOTP 两步验证：0=否 1=是';
