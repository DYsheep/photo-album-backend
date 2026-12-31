package com.photoalbum.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.photoalbum.common.RateLimiter;
import com.photoalbum.dto.LoginDTO;
import com.photoalbum.entity.User;
import com.photoalbum.security.JwtUtil;
import com.photoalbum.security.TotpUtil;
import com.photoalbum.service.UserService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 两步验证（TOTP）登录流程 + 账号停用 的集成测试
 *
 * 使用真实的 JwtUtil（由 application-test.yml 的 jwt.secret 初始化），
 * 仅 mock 用户查询与口令校验。
 */
@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
@DisplayName("AuthController - 两步验证 / 账号停用")
class AuthTotpLoginTest {

    private static final String SECRET = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtUtil jwtUtil;

    @MockBean
    private UserService userService;

    @MockBean
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void resetRateLimiter() {
        RateLimiter.clear("login:127.0.0.1");
        RateLimiter.clear("login-user:admin");
        RateLimiter.clear("totp:127.0.0.1");
        RateLimiter.clear("totp-user:admin");
    }

    @Test
    @DisplayName("已启用两步验证：密码正确只返回 mfaRequired + mfaToken，不签发访问令牌")
    void shouldRequireTotpWhenEnabled() throws Exception {
        User user = buildUser();
        user.setTotpEnabled(1);
        user.setTotpSecret(SECRET);
        when(userService.findByUsername("admin")).thenReturn(user);
        when(passwordEncoder.matches("admin123", user.getPassword())).thenReturn(true);

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginDto("admin", "admin123"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.mfaRequired").value(true))
                .andExpect(jsonPath("$.data.mfaToken").isNotEmpty())
                .andExpect(jsonPath("$.data.token").doesNotExist())
                .andExpect(jsonPath("$.data.userInfo").doesNotExist());
    }

    @Test
    @DisplayName("中间令牌 + 正确 TOTP 码 → 签发正式访问令牌")
    void shouldIssueTokenWithValidTotp() throws Exception {
        User user = buildUser();
        user.setTotpEnabled(1);
        user.setTotpSecret(SECRET);
        when(userService.findByUsername("admin")).thenReturn(user);

        String mfaToken = jwtUtil.generateMfaToken("admin", user.getId(), user.getTokenVersion());
        assertTrue(jwtUtil.isMfaToken(mfaToken), "中间令牌应带 mfa=true 声明");
        String code = TotpUtil.currentCode(SECRET);

        Map<String, String> body = new HashMap<>();
        body.put("mfaToken", mfaToken);
        body.put("code", code);

        mockMvc.perform(post("/api/auth/login/totp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.userInfo.username").value("admin"))
                .andExpect(jsonPath("$.data.userInfo.totpEnabled").value(true))
                .andExpect(jsonPath("$.data.userInfo.password").doesNotExist());
    }

    @Test
    @DisplayName("错误验证码 → 拒绝")
    void shouldRejectWrongTotp() throws Exception {
        User user = buildUser();
        user.setTotpEnabled(1);
        user.setTotpSecret(SECRET);
        when(userService.findByUsername("admin")).thenReturn(user);
        String mfaToken = jwtUtil.generateMfaToken("admin", user.getId(), user.getTokenVersion());

        Map<String, String> body = new HashMap<>();
        body.put("mfaToken", mfaToken);
        body.put("code", "000000");

        mockMvc.perform(post("/api/auth/login/totp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("验证码不正确"))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    @DisplayName("把中间令牌当访问令牌提交到 /login/totp 之外时会被判定为非 mfa 令牌（isMfaToken 可区分）")
    void normalTokenIsNotMfa() {
        String normal = jwtUtil.generateToken("admin", 1L, 0);
        assertFalse(jwtUtil.isMfaToken(normal));
        String mfa = jwtUtil.generateMfaToken("admin", 1L, 0);
        assertTrue(jwtUtil.isMfaToken(mfa));
    }

    @Test
    @DisplayName("已停用账号：口令正确也不能登录")
    void shouldRejectDisabledAccount() throws Exception {
        User user = buildUser();
        user.setEnabled(0);
        when(userService.findByUsername("admin")).thenReturn(user);
        when(passwordEncoder.matches("admin123", user.getPassword())).thenReturn(true);

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginDto("admin", "admin123"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("账号已被停用，请联系管理员"))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    private LoginDTO loginDto(String username, String password) {
        LoginDTO dto = new LoginDTO();
        dto.setUsername(username);
        dto.setPassword(password);
        return dto;
    }

    private User buildUser() {
        User user = new User();
        user.setId(1L);
        user.setUsername("admin");
        user.setPassword("$2a$10$hashedpasswordvalueherexxxxx");
        user.setNickname("管理员");
        user.setRole("admin");
        user.setTokenVersion(0);
        user.setEnabled(1);
        user.setTotpEnabled(0);
        return user;
    }
}
