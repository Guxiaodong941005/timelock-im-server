package com.pb.main.im.push;

import com.pb.main.im.session.SessionManager;
import com.pb.main.util.StringUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * 厂商推送发送端基类：统一 HTTP 客户端、token 脱敏、正文截断、失效 token 摘除。
 * 子类只关心各厂商的鉴权与报文协议。
 */
public abstract class AbstractVendorPushService implements VendorPushService {

    protected final Logger log = LoggerFactory.getLogger(getClass());

    /** 通知正文上限 (按字符)：过长正文会被部分厂商整条拒绝 */
    static final int MAX_BODY_CHARS = 120;

    /** 鉴权令牌提前刷新的比例：有效期 24h 的令牌在剩余 20% 前就重新申请 */
    private static final double TOKEN_REFRESH_RATIO = 0.8;

    private volatile String cachedAuthToken;
    private volatile long authTokenExpireAtMs;

    /** 推送 HTTP 调用必须快速失败，绝不能阻塞消息主链路数秒 */
    private volatile RestTemplate restTemplate;

    @Autowired
    protected SessionManager sessionManager;

    protected RestTemplate restTemplate() {
        RestTemplate local = restTemplate;
        if (local == null) {
            synchronized (this) {
                local = restTemplate;
                if (local == null) {
                    HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory();
                    factory.setConnectTimeout(5000);
                    factory.setReadTimeout(8000);
                    factory.setConnectionRequestTimeout(5000);
                    local = new RestTemplate(factory);
                    restTemplate = local;
                }
            }
        }
        return local;
    }

    /** 测试替换 HTTP 客户端用 */
    void setRestTemplate(RestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    /**
     * 获取厂商鉴权令牌：优先命中缓存，临近过期或失效时重新申请。
     * 返回 null 表示暂不可用，本次推送跳过。
     */
    protected synchronized String obtainAuthToken() {
        long now = System.currentTimeMillis();
        if (cachedAuthToken != null && now < authTokenExpireAtMs) {
            return cachedAuthToken;
        }
        AuthTokenResult result = fetchAuthToken();
        if (result == null || StringUtil.isEmpty(result.token)) {
            return null;
        }
        cachedAuthToken = result.token;
        long effectiveTtl = result.expiresInSeconds > 0 ? result.expiresInSeconds : 3600;
        authTokenExpireAtMs = now + (long) (effectiveTtl * TOKEN_REFRESH_RATIO * 1000);
        return cachedAuthToken;
    }

    /**
     * 鉴权失败响应时调用：废弃缓存令牌，下条消息触发重新鉴权
     */
    protected synchronized void invalidateAuthToken(String token) {
        if (token != null && token.equals(cachedAuthToken)) {
            cachedAuthToken = null;
            authTokenExpireAtMs = 0;
        }
    }

    /**
     * 子类实现：向厂商鉴权接口申请令牌。异常时在内部捕获并返回 null。
     */
    protected abstract AuthTokenResult fetchAuthToken();

    /**
     * 厂商明确告知 token 已失效 (卸载/解订阅) 时摘除绑定，避免继续向死 token 推送
     */
    protected void forgetDeviceToken(String deviceToken, String reason) {
        log.info("{} 推送告知 token 失效 ({}), 摘除: deviceToken={}", channel(), reason, maskToken(deviceToken));
        if (sessionManager != null) {
            sessionManager.forgetDeviceToken(deviceToken);
        }
    }

    static String maskToken(String token) {
        if (token == null || token.length() < 12) {
            return "***";
        }
        return token.substring(0, 6) + "..." + token.substring(token.length() - 4);
    }

    /**
     * 按字符 (code point) 截断，不会把 emoji 切成两半
     */
    static String truncateBody(String body) {
        if (body == null) {
            return "";
        }
        if (body.codePointCount(0, body.length()) <= MAX_BODY_CHARS) {
            return body;
        }
        return body.substring(0, body.offsetByCodePoints(0, MAX_BODY_CHARS)) + "…";
    }

    static String truncateTitle(String title) {
        if (StringUtil.isEmpty(title)) {
            return "新消息通知";
        }
        if (title.codePointCount(0, title.length()) <= 40) {
            return title;
        }
        return title.substring(0, title.offsetByCodePoints(0, 40));
    }

    protected static class AuthTokenResult {
        final String token;
        final long expiresInSeconds;

        public AuthTokenResult(String token, long expiresInSeconds) {
            this.token = token;
            this.expiresInSeconds = expiresInSeconds;
        }
    }
}
