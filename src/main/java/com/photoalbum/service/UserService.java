package com.photoalbum.service;

import com.photoalbum.dto.UserUpsertDTO;
import com.photoalbum.entity.User;
import java.util.List;
import java.util.Map;

public interface UserService {

    User findByUsername(String username);
    User findById(Long id);

    /** 获取所有用户列表（管理员） */
    List<User> findAll();

    /** 创建用户，返回新用户 */
    User createUser(UserUpsertDTO dto);

    /** 更新用户信息（含角色、能力位、口令） */
    User updateUser(Long id, UserUpsertDTO dto);

    /** 删除用户 */
    void deleteUser(Long id);

    /** 吊销该账号已签发的令牌（自增令牌版本，改密与登出时调用） */
    void revokeTokens(Long userId);

    /**
     * 更新 TOTP 两步验证状态
     *
     * @param secret  新的 Base32 密钥；关闭时传 null
     * @param enabled 是否启用
     */
    void updateTotp(Long userId, String secret, boolean enabled);

    /**
     * 启用 / 停用账号
     *
     * 停用时自增令牌版本，使已签发的令牌立即失效；不允许停用当前登录账号或最后一个管理员。
     */
    void setEnabled(Long userId, boolean enabled);

    /** 管理员重置某账号的两步验证（清空密钥并关闭，同时吊销其令牌） */
    void resetTotp(Long userId);

    /** 是否为某个合集的协作者（用于前端展示合集管理入口） */
    boolean isCollectionMember(Long userId);

    /**
     * 以指定账号视角统计可见范围（管理员核对授权配置用）
     *
     * @return 含 totalPhotos / publicPhotos / privatePhotos / visiblePrivatePhotos 等键
     */
    Map<String, Object> previewVisibility(Long userId);

    /** 获取用户权限白/黑名单 */
    List<Map<String, Object>> getUserPermissions(Long userId);

    /** 添加权限条目 */
    void addPermission(Long userId, String permType, String targetType, Long targetId);

    /** 删除权限条目（必须同时给出归属账号，避免按 id 误删他人条目） */
    void removePermission(Long userId, Long permId);
}
