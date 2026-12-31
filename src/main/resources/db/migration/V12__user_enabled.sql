-- 账号启用状态：停用后不能登录，已签发的令牌立即失效（停用时自增 token_version）
ALTER TABLE t_user
    ADD COLUMN enabled TINYINT NOT NULL DEFAULT 1 COMMENT '账号是否启用：1=启用 0=停用';
