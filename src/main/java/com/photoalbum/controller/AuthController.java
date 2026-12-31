package com.photoalbum.controller;

import com.photoalbum.common.RateLimiter;
import com.photoalbum.common.Result;
import com.photoalbum.dto.LoginDTO;
import com.photoalbum.entity.User;
import com.photoalbum.security.ClientIpResolver;
import com.photoalbum.security.CurrentUserSupport;
import com.photoalbum.security.JwtUtil;
import com.photoalbum.security.TotpUtil;
import com.photoalbum.service.AuditService;
import com.photoalbum.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 认证控制器
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final UserService userService;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final ClientIpResolver clientIpResolver;
    private final AuditService auditService;

    /** 登录限流参数：同一来源每分钟 5 次，超限锁定 15 分钟 */
    private static final int LOGIN_MAX_ATTEMPTS = 5;
    private static final long LOGIN_WINDOW_MS = 60_000L;
    private static final long LOGIN_LOCK_MS = 900_000L;

    /**
     * 账号维度限流参数：同一账号 15 分钟内失败 20 次即锁定 15 分钟
     *
     * 仅按来源地址限流可被"多个 IP 各试几次"的分布式撞库绕过，因此增加账号维度；
     * 阈值刻意放宽（20 次）以避免攻击者用少量失败请求把正常账号锁死。
     */
    private static final int LOGIN_ACCOUNT_MAX_ATTEMPTS = 20;
    private static final long LOGIN_ACCOUNT_WINDOW_MS = 900_000L;
    private static final long LOGIN_ACCOUNT_LOCK_MS = 900_000L;

    /** 两步验证码限流：同一来源每分钟 5 次；同一账号 15 分钟 10 次（6 位码空间 100 万，足够抗爆破） */
    private static final int TOTP_MAX_ATTEMPTS = 5;
    private static final long TOTP_WINDOW_MS = 60_000L;
    private static final long TOTP_LOCK_MS = 900_000L;
    private static final int TOTP_ACCOUNT_MAX_ATTEMPTS = 10;
    private static final long TOTP_ACCOUNT_WINDOW_MS = 900_000L;
    private static final long TOTP_ACCOUNT_LOCK_MS = 900_000L;

    /** 身份验证器里显示的发行方名称 */
    private static final String TOTP_ISSUER = "摄影相册";

    /**
     * 登录
     */
    @PostMapping("/login")
    public Result<Map<String, Object>> login(@Valid @RequestBody LoginDTO loginDTO,
                                              HttpServletRequest request) {
        // 限流：来源维度（防单点爆破）与账号维度（防分布式撞库）双重判定
        String ip = clientIpResolver.resolve(request);
        String ipKey = "login:" + ip;
        String accountKey = "login-user:" + loginDTO.getUsername().trim().toLowerCase(java.util.Locale.ROOT);
        boolean allowByIp = RateLimiter.tryAcquire(ipKey, LOGIN_MAX_ATTEMPTS, LOGIN_WINDOW_MS, LOGIN_LOCK_MS);
        boolean allowByAccount = RateLimiter.tryAcquire(accountKey,
                LOGIN_ACCOUNT_MAX_ATTEMPTS, LOGIN_ACCOUNT_WINDOW_MS, LOGIN_ACCOUNT_LOCK_MS);
        if (!allowByIp || !allowByAccount) {
            auditService.recordAuth(AuditService.ACTION_LOGIN_FAIL, loginDTO.getUsername(), null,
                    "尝试次数过多已被限流（" + (allowByIp ? "账号维度" : "来源维度") + "）");
            return Result.fail(429, "尝试次数过多，请15分钟后再试");
        }

        // 1. 查询用户
        User user = userService.findByUsername(loginDTO.getUsername());
        if (user == null) {
            return Result.fail("用户名或密码错误");
        }

        // 2. 校验密码
        if (!passwordEncoder.matches(loginDTO.getPassword(), user.getPassword())) {
            auditService.recordAuth(AuditService.ACTION_LOGIN_FAIL, user.getUsername(), user.getId(), "口令错误");
            return Result.fail("用户名或密码错误");
        }

        // 账号停用检查（放在口令校验之后：未通过身份验证前不泄露账号状态）
        if (user.getEnabled() != null && user.getEnabled() == 0) {
            auditService.recordAuth(AuditService.ACTION_LOGIN_FAIL, user.getUsername(), user.getId(), "账号已停用");
            return Result.fail("账号已被停用，请联系管理员");
        }

        // 已启用两步验证：先签发 5 分钟有效的中间令牌，等待输入 TOTP 验证码
        if (user.getTotpEnabled() != null && user.getTotpEnabled() == 1) {
            if (!StringUtils.hasText(user.getTotpSecret())) {
                // 数据不一致（已标记启用但密钥丢失）时 fail-closed，绝不直接放行
                return Result.fail("两步验证配置异常，请联系管理员");
            }
            RateLimiter.clear(ipKey);
            RateLimiter.clear(accountKey);
            String mfaToken = jwtUtil.generateMfaToken(user.getUsername(), user.getId(), user.getTokenVersion());
            Map<String, Object> data = new HashMap<>();
            data.put("mfaRequired", true);
            data.put("mfaToken", mfaToken);
            return Result.ok(data);
        }

        // 登录成功，清除限流记录
        RateLimiter.clear(ipKey);
        RateLimiter.clear(accountKey);
        auditService.recordAuth(AuditService.ACTION_LOGIN_SUCCESS, user.getUsername(), user.getId(), "登录成功");

        // 3. 生成 JWT Token（带令牌版本，改密/登出后旧令牌立即失效）
        String token = jwtUtil.generateToken(user.getUsername(), user.getId(), user.getTokenVersion());

        // 4. 返回 Token 和用户信息（不含密码）
        Map<String, Object> data = new HashMap<>();
        data.put("token", token);
        data.put("userInfo", buildUserInfo(user));

        return Result.ok(data);
    }

    /**
     * 两步验证登录：密码已通过，用中间令牌 + 6 位 TOTP 码换取正式访问令牌
     */
    @PostMapping("/login/totp")
    public Result<Map<String, Object>> loginWithTotp(@RequestBody Map<String, String> body,
                                                     HttpServletRequest request) {
        String mfaToken = body.get("mfaToken");
        String code = body.get("code");
        String ip = clientIpResolver.resolve(request);
        String ipKey = "totp:" + ip;

        if (!StringUtils.hasText(mfaToken) || !jwtUtil.validateToken(mfaToken) || !jwtUtil.isMfaToken(mfaToken)) {
            return Result.fail(401, "验证已过期，请重新登录");
        }
        String username = jwtUtil.getUsername(mfaToken);
        User user = userService.findByUsername(username);
        if (user == null) {
            return Result.fail("用户名或密码错误");
        }
        if (user.getEnabled() != null && user.getEnabled() == 0) {
            auditService.recordAuth(AuditService.ACTION_LOGIN_FAIL, user.getUsername(), user.getId(), "账号已停用");
            return Result.fail("账号已被停用，请联系管理员");
        }
        if (user.getTotpEnabled() == null || user.getTotpEnabled() != 1 || !StringUtils.hasText(user.getTotpSecret())) {
            return Result.fail(400, "该账号未启用两步验证，请重新登录");
        }
        int currentVersion = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        if (jwtUtil.getTokenVersion(mfaToken) != currentVersion) {
            return Result.fail(401, "登录状态已失效，请重新登录");
        }

        String accountKey = "totp-user:" + user.getUsername().toLowerCase(Locale.ROOT);
        boolean allowByIp = RateLimiter.tryAcquire(ipKey, TOTP_MAX_ATTEMPTS, TOTP_WINDOW_MS, TOTP_LOCK_MS);
        boolean allowByAccount = RateLimiter.tryAcquire(accountKey,
                TOTP_ACCOUNT_MAX_ATTEMPTS, TOTP_ACCOUNT_WINDOW_MS, TOTP_ACCOUNT_LOCK_MS);
        if (!allowByIp || !allowByAccount) {
            auditService.recordAuth(AuditService.ACTION_LOGIN_FAIL, user.getUsername(), user.getId(),
                    "两步验证尝试次数过多已被限流");
            return Result.fail(429, "尝试次数过多，请15分钟后再试");
        }
        if (!TotpUtil.verify(user.getTotpSecret(), code)) {
            auditService.recordAuth(AuditService.ACTION_LOGIN_FAIL, user.getUsername(), user.getId(), "两步验证码错误");
            return Result.fail("验证码不正确");
        }

        RateLimiter.clear(ipKey);
        RateLimiter.clear(accountKey);
        auditService.recordAuth(AuditService.ACTION_LOGIN_SUCCESS, user.getUsername(), user.getId(), "登录成功（两步验证）");
        String token = jwtUtil.generateToken(user.getUsername(), user.getId(), user.getTokenVersion());
        Map<String, Object> data = new HashMap<>();
        data.put("token", token);
        data.put("userInfo", buildUserInfo(user));
        return Result.ok(data);
    }

    /** 当前账号的两步验证状态 */
    @GetMapping("/totp")
    public Result<Map<String, Object>> totpStatus(@AuthenticationPrincipal User currentUser) {
        User fresh = currentUser == null ? null : userService.findById(currentUser.getId());
        if (fresh == null) {
            return Result.fail(401, "未登录");
        }
        Map<String, Object> data = new HashMap<>();
        data.put("enabled", fresh.getTotpEnabled() != null && fresh.getTotpEnabled() == 1);
        return Result.ok(data);
    }

    /** 开始设置两步验证：生成新密钥（此时尚未启用，需再提交一次验证码确认） */
    @PostMapping("/totp/setup")
    public Result<Map<String, Object>> totpSetup(@AuthenticationPrincipal User currentUser) {
        User fresh = currentUser == null ? null : userService.findById(currentUser.getId());
        if (fresh == null) {
            return Result.fail(401, "未登录");
        }
        if (fresh.getTotpEnabled() != null && fresh.getTotpEnabled() == 1) {
            return Result.fail(400, "已启用两步验证，请先关闭再重新设置");
        }
        String secret = TotpUtil.generateSecret();
        userService.updateTotp(fresh.getId(), secret, false);
        Map<String, Object> data = new HashMap<>();
        data.put("secret", secret);
        data.put("otpauthUrl", TotpUtil.otpauthUri(TOTP_ISSUER, fresh.getUsername(), secret));
        return Result.ok(data);
    }

    /** 提交验证码，启用两步验证 */
    @PostMapping("/totp/enable")
    public Result<Void> totpEnable(@AuthenticationPrincipal User currentUser,
                                   @RequestBody Map<String, String> body) {
        User fresh = currentUser == null ? null : userService.findById(currentUser.getId());
        if (fresh == null) {
            return Result.fail(401, "未登录");
        }
        if (!StringUtils.hasText(fresh.getTotpSecret())) {
            return Result.fail(400, "请先开始设置两步验证");
        }
        if (!TotpUtil.verify(fresh.getTotpSecret(), body.get("code"))) {
            return Result.fail("验证码不正确");
        }
        userService.updateTotp(fresh.getId(), fresh.getTotpSecret(), true);
        auditService.record(AuditService.ACTION_TOTP_ENABLE, AuditService.TARGET_USER, fresh.getId(),
                "启用两步验证（TOTP）");
        return Result.ok();
    }

    /** 关闭两步验证（需当前有效验证码） */
    @PostMapping("/totp/disable")
    public Result<Void> totpDisable(@AuthenticationPrincipal User currentUser,
                                    @RequestBody Map<String, String> body) {
        User fresh = currentUser == null ? null : userService.findById(currentUser.getId());
        if (fresh == null) {
            return Result.fail(401, "未登录");
        }
        if (fresh.getTotpEnabled() == null || fresh.getTotpEnabled() != 1 || !StringUtils.hasText(fresh.getTotpSecret())) {
            return Result.fail(400, "尚未启用两步验证");
        }
        if (!TotpUtil.verify(fresh.getTotpSecret(), body.get("code"))) {
            return Result.fail("验证码不正确");
        }
        userService.updateTotp(fresh.getId(), null, false);
        auditService.record(AuditService.ACTION_TOTP_DISABLE, AuditService.TARGET_USER, fresh.getId(),
                "关闭两步验证（TOTP）");
        return Result.ok();
    }

    /**
     * 退出登录
     *
     * 前端清除本地令牌的同时，服务端自增该账号的令牌版本，使已签发的令牌立即失效
     * （注意：该账号在其他设备上的登录状态也会一并失效，这正是"令牌可吊销"的语义）。
     */
    @PostMapping("/logout")
    public Result<Void> logout() {
        User current = CurrentUserSupport.getCurrentUser();
        if (current != null) {
            userService.revokeTokens(current.getId());
        }
        return Result.ok();
    }

    /**
     * 获取当前登录用户信息
     */
    @GetMapping("/userinfo")
    public Result<Map<String, Object>> getUserInfo(
            @org.springframework.security.core.annotation.AuthenticationPrincipal User currentUser) {
        if (currentUser == null) {
            return Result.fail(401, "未登录");
        }
        return Result.ok(buildUserInfo(currentUser));
    }

    /**
     * 构建返回给前端的用户信息（脱敏）
     */
    private Map<String, Object> buildUserInfo(User user) {
        Map<String, Object> info = new HashMap<>();
        info.put("id", user.getId());
        info.put("username", user.getUsername());
        info.put("nickname", user.getNickname());
        info.put("avatar", user.getAvatar());
        info.put("role", user.getRole());
        info.put("canUpload", user.getCanUpload() != null ? user.getCanUpload() : 0);
        info.put("canManage", user.getCanManage() != null ? user.getCanManage() : 0);
        info.put("canViewPrivate", user.getCanViewPrivate() != null ? user.getCanViewPrivate() : 0);
        info.put("totpEnabled", user.getTotpEnabled() != null && user.getTotpEnabled() == 1);
        // 是否为合集协作者：决定前端是否展示"合集管理"入口（对象级管理权）
        info.put("isCollectionMember", userService.isCollectionMember(user.getId()));
        return info;
    }
}
