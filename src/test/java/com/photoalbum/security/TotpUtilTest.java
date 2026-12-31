package com.photoalbum.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("TotpUtil - TOTP 算法")
class TotpUtilTest {

    /** RFC 6238 附录 B 的 SHA1 测试密钥 "12345678901234567890" 的 Base32 形式 */
    private static final String RFC_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

    @Test
    @DisplayName("RFC 6238 标准测试向量（6 位截断）")
    void shouldMatchRfc6238Vectors() {
        // 标准向量为 8 位，取后 6 位
        assertEquals("287082", TotpUtil.codeAt(RFC_SECRET, 59L / 30));
        assertEquals("081804", TotpUtil.codeAt(RFC_SECRET, 1111111109L / 30));
        assertEquals("050471", TotpUtil.codeAt(RFC_SECRET, 1111111111L / 30));
        assertEquals("005924", TotpUtil.codeAt(RFC_SECRET, 1234567890L / 30));
        assertEquals("279037", TotpUtil.codeAt(RFC_SECRET, 2000000000L / 30));
        assertEquals("353130", TotpUtil.codeAt(RFC_SECRET, 20000000000L / 30));
    }

    @Test
    @DisplayName("Base32 编码/解码可逆")
    void base32RoundTrip() {
        byte[] data = "12345678901234567890".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        assertEquals(RFC_SECRET, TotpUtil.base32Encode(data));
        assertArrayEquals(data, TotpUtil.base32Decode(RFC_SECRET));
        // 带填充 / 小写也能解
        assertArrayEquals(data, TotpUtil.base32Decode(RFC_SECRET.toLowerCase() + "===="));
    }

    @Test
    @DisplayName("generateSecret 生成 32 位 Base32 密钥")
    void generatedSecretShape() {
        String s1 = TotpUtil.generateSecret();
        String s2 = TotpUtil.generateSecret();
        assertEquals(32, s1.length());
        assertTrue(s1.matches("[A-Z2-7]{32}"), "应为合法 Base32 字符");
        assertNotEquals(s1, s2);
    }

    @Test
    @DisplayName("verify 接受当前/前后一步的验证码，拒绝错误码与非法格式")
    void verifyWindow() {
        String secret = TotpUtil.generateSecret();
        long step = System.currentTimeMillis() / 1000 / 30;
        assertTrue(TotpUtil.verify(secret, TotpUtil.codeAt(secret, step)));
        assertTrue(TotpUtil.verify(secret, TotpUtil.codeAt(secret, step - 1)));
        assertTrue(TotpUtil.verify(secret, TotpUtil.codeAt(secret, step + 1)));
        assertFalse(TotpUtil.verify(secret, TotpUtil.codeAt(secret, step + 5)));
        assertFalse(TotpUtil.verify(secret, "abcdef"));
        assertFalse(TotpUtil.verify(secret, "12345"));
        assertFalse(TotpUtil.verify(secret, null));
        assertFalse(TotpUtil.verify(null, "123456"));
        // 允许空格分隔
        String code = TotpUtil.codeAt(secret, step);
        assertTrue(TotpUtil.verify(secret, code.substring(0, 3) + " " + code.substring(3)));
    }

    @Test
    @DisplayName("otpauth URI 含 issuer / secret / digits / period")
    void otpauthUri() {
        String uri = TotpUtil.otpauthUri("摄影相册", "admin", "ABCDEFGHIJKLMNOP");
        assertTrue(uri.startsWith("otpauth://totp/"));
        assertTrue(uri.contains("secret=ABCDEFGHIJKLMNOP"));
        assertTrue(uri.contains("digits=6"));
        assertTrue(uri.contains("period=30"));
        assertTrue(uri.contains("issuer="));
    }
}
