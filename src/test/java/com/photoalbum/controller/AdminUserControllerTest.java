package com.photoalbum.controller;

import com.photoalbum.common.Result;
import com.photoalbum.service.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AdminUserController - 账号状态接口")
class AdminUserControllerTest {

    @Mock
    private UserService userService;

    @InjectMocks
    private AdminUserController controller;

    @Test
    @DisplayName("缺少 enabled 参数 → 400，绝不能默认按 false（停用）处理")
    void shouldRejectMissingEnabled() {
        Result<Void> result = controller.setStatus(5L, new HashMap<>());

        assertEquals(400, result.getCode());
        assertTrue(result.getMessage().contains("enabled"));
        verify(userService, never()).setEnabled(anyLong(), anyBoolean());
    }

    @Test
    @DisplayName("显式 enabled=false → 调用 setEnabled(id, false)")
    void shouldDisableWhenExplicitFalse() {
        Map<String, Object> body = new HashMap<>();
        body.put("enabled", false);

        Result<Void> result = controller.setStatus(5L, body);

        assertEquals(200, result.getCode());
        verify(userService).setEnabled(5L, false);
    }

    @Test
    @DisplayName("enabled=true → 调用 setEnabled(id, true)")
    void shouldEnableWhenTrue() {
        Map<String, Object> body = new HashMap<>();
        body.put("enabled", true);

        Result<Void> result = controller.setStatus(5L, body);

        assertEquals(200, result.getCode());
        verify(userService).setEnabled(5L, true);
    }
}
