package com.pb.main.im.push;

import com.eatthepath.pushy.apns.ApnsClient;
import com.eatthepath.pushy.apns.ApnsClientBuilder;
import com.eatthepath.pushy.apns.DeliveryPriority;
import com.eatthepath.pushy.apns.PushNotificationResponse;
import com.eatthepath.pushy.apns.PushType;
import com.eatthepath.pushy.apns.auth.ApnsSigningKey;
import com.eatthepath.pushy.apns.util.SimpleApnsPayloadBuilder;
import com.eatthepath.pushy.apns.util.SimpleApnsPushNotification;
import com.eatthepath.pushy.apns.util.concurrent.PushNotificationFuture;
import com.pb.main.im.session.SessionManager;
import com.pb.main.util.StringUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.security.auth.x500.X500Principal;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Collections;
import java.util.Enumeration;
import java.util.concurrent.TimeUnit;

/**
 * Apple APNs 离线推送服务 (基于 Pushy HTTP/2)
 * 支持配置开关，未启用时安静跳过，严禁明文打印完整 deviceToken、密钥内容或证书口令。
 * 凭证二选一：.p8 密钥 (Token 鉴权，沙盒/正式通用、不过期，推荐) 或 .p12 推送证书 (每年过期)。
 */
@Slf4j
@Service
public class ApnsPushService {

    @Value("${apns.enable:false}")
    private boolean enable;

    @Value("${apns.p8-cert-path:certs/AuthKey_APNS.p8}")
    private String p8CertPath;

    @Value("${apns.team-id:}")
    private String teamId;

    @Value("${apns.key-id:}")
    private String keyId;

    @Value("${apns.p12-path:}")
    private String p12Path;

    @Value("${apns.p12-password:}")
    private String p12Password;

    @Value("${apns.bundle-id:com.ksa.timeLock}")
    private String bundleId;

    @Value("${apns.production:false}")
    private boolean production;

    /**
     * 通知正文上限 (按字符)。APNs 载荷上限 4KB 且 Pushy 不会自动截断，
     * 正文过长时整条推送会被拒 (PayloadTooLarge)，对方收不到任何提醒。
     */
    static final int MAX_ALERT_BODY_CHARS = 120;

    @Autowired
    private SessionManager sessionManager;

    private ApnsClient apnsClient;
    private volatile boolean clientAvailable = false;

    @PostConstruct
    public void init() {
        if (!enable) {
            log.info(">>> APNs 离线推送未启用 (apns.enable=false)，跳过初始化");
            this.clientAvailable = false;
            return;
        }

        try {
            this.apnsClient = buildClient(p8CertPath, teamId, keyId, p12Path, p12Password, production);
            this.clientAvailable = true;
            log.info(">>> APNs Pushy 客户端初始化成功, Environment: {}, topic: {}", production ? "Production" : "Development", bundleId);
        } catch (Throwable e) {
            // 含 NoSuchMethodError 等链接错误：推送不可用不能拖垮整个服务启动
            log.warn("初始化 APNs 客户端失败，离线推送将被跳过: {}", e.toString());
            this.clientAvailable = false;
        }
    }

    /**
     * 按配置构建 APNs 客户端：优先 .p8 密钥 (需 teamId + keyId)，其次 .p12 推送证书。
     * 两者都不可用时抛异常，由调用方决定如何降级。
     */
    public static ApnsClient buildClient(String p8Path, String teamId, String keyId,
                                         String p12Path, String p12Password, boolean production) throws Exception {
        ApnsClientBuilder builder = new ApnsClientBuilder()
                .setApnsServer(production ? ApnsClientBuilder.PRODUCTION_APNS_HOST : ApnsClientBuilder.DEVELOPMENT_APNS_HOST)
                .setConcurrentConnections(4);

        File p8File = existingFile(p8Path);
        File p12File = existingFile(p12Path);
        if (p8File != null && StringUtil.isNotEmpty(teamId) && StringUtil.isNotEmpty(keyId)) {
            builder.setSigningKey(ApnsSigningKey.loadFromPkcs8File(p8File, teamId.trim(), keyId.trim()));
            log.info(">>> APNs 凭证: .p8 密钥 (Token 鉴权), keyId={}, teamId={}", keyId.trim(), teamId.trim());
        } else if (p12File != null) {
            String password = p12Password == null ? "" : p12Password;
            X509Certificate certificate = loadP12Certificate(p12File, password);
            long daysLeft = daysUntilExpiry(certificate);
            if (daysLeft < 0) {
                log.error(">>> APNs 推送证书已过期，推送将全部失败，请立即更换: {}", describeCertificate(certificate));
            } else if (daysLeft < CERT_EXPIRY_WARN_DAYS) {
                log.warn(">>> APNs 推送证书将在 {} 天后过期，请尽快更换: {}", daysLeft, describeCertificate(certificate));
            } else {
                log.info(">>> APNs 凭证: .p12 推送证书, {}", describeCertificate(certificate));
            }
            builder.setClientCredentials(p12File, password);
        } else {
            throw new IllegalStateException("未找到可用的 APNs 凭证：需要 .p8 密钥文件 + teamId + keyId，或 .p12 推送证书文件");
        }
        return builder.build();
    }

    /** .p12 证书每年过期一次，剩余天数低于该值时启动日志告警 */
    static final long CERT_EXPIRY_WARN_DAYS = 30;

    private static final String OID_UID = "0.9.2342.19200300.100.1.1";

    /**
     * 取 .p12 中第一个带私钥条目的证书 (与 Pushy 加载凭证时选用的条目一致)
     */
    public static X509Certificate loadP12Certificate(File p12File, String password) throws Exception {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(p12File)) {
            keyStore.load(in, (password == null ? "" : password).toCharArray());
        }
        for (Enumeration<String> aliases = keyStore.aliases(); aliases.hasMoreElements(); ) {
            String alias = aliases.nextElement();
            Certificate certificate = keyStore.isKeyEntry(alias) ? keyStore.getCertificate(alias) : null;
            if (certificate instanceof X509Certificate) {
                return (X509Certificate) certificate;
            }
        }
        throw new IllegalStateException(".p12 中没有带私钥的证书条目 (导出时需同时选中证书和私钥)");
    }

    /**
     * 距证书到期的整天数；已过期返回 -1
     */
    public static long daysUntilExpiry(X509Certificate certificate) {
        long millis = certificate.getNotAfter().getTime() - System.currentTimeMillis();
        return millis < 0 ? -1 : TimeUnit.MILLISECONDS.toDays(millis);
    }

    /**
     * 证书摘要 (主题、到期时间)，只含公开信息。主题里的 CN 说明适用环境：
     * "Apple Push Services" 沙盒/正式通用；"Apple Development IOS Push Services" 仅沙盒；
     * "Apple Production IOS Push Services" 仅正式。UID 即 bundleId。
     */
    public static String describeCertificate(X509Certificate certificate) {
        String subject = certificate.getSubjectX500Principal()
                .getName(X500Principal.RFC2253, Collections.singletonMap(OID_UID, "UID"));
        return "subject=[" + subject + "], notAfter=" + certificate.getNotAfter();
    }

    private static File existingFile(String path) {
        if (StringUtil.isEmpty(path) || path.trim().isEmpty()) {
            return null;
        }
        File file = new File(path.trim());
        return file.isFile() ? file : null;
    }

    /**
     * 发送离线推送通知
     *
     * @param badge 应用角标 (接收方未读总数)，小于 1 时按 1 处理
     */
    public void sendPushNotification(String deviceToken, String title, String body, String conversationId, int badge) {
        if (!clientAvailable || apnsClient == null || StringUtil.isEmpty(deviceToken) || deviceToken.trim().length() < 32) {
            return;
        }

        final String token = deviceToken.trim();
        String maskedToken = maskDeviceToken(token);

        try {
            SimpleApnsPushNotification pushNotification = buildAlert(token,
                    buildPayload(title, body, conversationId, badge));

            PushNotificationFuture<SimpleApnsPushNotification, PushNotificationResponse<SimpleApnsPushNotification>> future =
                    apnsClient.sendNotification(pushNotification);

            future.whenComplete((response, cause) -> {
                if (cause != null) {
                    log.warn("APNs 推送失败: err={}, deviceToken={}", cause.getMessage(), maskedToken);
                } else if (response != null) {
                    if (response.isAccepted()) {
                        log.debug("APNs 推送成功: deviceToken={}", maskedToken);
                    } else {
                        handleRejection(token, response.getRejectionReason().orElse("unknown"));
                    }
                }
            });
        } catch (Exception e) {
            log.warn("构建并发送 APNs 通知异常: {}, deviceToken={}", e.getMessage(), maskedToken);
        }
    }

    SimpleApnsPushNotification buildAlert(String token, String payload) {
        // Pushy 的三参数构造器省略 apns-push-type，聊天通知应显式指定 alert。
        return new SimpleApnsPushNotification(token, bundleId, payload,
                Instant.now().plus(SimpleApnsPushNotification.DEFAULT_EXPIRATION_PERIOD),
                DeliveryPriority.IMMEDIATE, PushType.ALERT);
    }

    String buildPayload(String title, String body, String conversationId, int badge) {
        SimpleApnsPayloadBuilder payloadBuilder = new SimpleApnsPayloadBuilder();
        payloadBuilder.setAlertTitle(title != null ? title : "新消息");
        payloadBuilder.setAlertBody(truncateBody(body));
        payloadBuilder.setSound("default");
        payloadBuilder.setBadgeNumber(Math.max(badge, 1));
        if (StringUtil.isNotEmpty(conversationId)) {
            payloadBuilder.addCustomProperty("convId", conversationId);
            // 通知中心按会话归组
            payloadBuilder.setThreadId(conversationId);
        }
        return payloadBuilder.build();
    }

    /**
     * 按字符 (code point) 截断，不会把一个 emoji 切成两半
     */
    static String truncateBody(String body) {
        if (body == null) {
            return "";
        }
        if (body.codePointCount(0, body.length()) <= MAX_ALERT_BODY_CHARS) {
            return body;
        }
        return body.substring(0, body.offsetByCodePoints(0, MAX_ALERT_BODY_CHARS)) + "…";
    }

    /**
     * APNs 拒绝处理：
     * - Unregistered (410)：App 已卸载或 token 已轮换，摘除该 token，不再向它推送
     * - BadDeviceToken：多半是环境不匹配 (沙盒 token 发到正式环境，或反之)，只告警不清除，
     *   避免一次配置失误清空所有用户的 token
     */
    void handleRejection(String deviceToken, String reason) {
        String maskedToken = maskDeviceToken(deviceToken);
        if ("Unregistered".equals(reason)) {
            log.info("APNs 告知 token 已失效，摘除: deviceToken={}", maskedToken);
            if (sessionManager != null) {
                sessionManager.forgetDeviceToken(deviceToken);
            }
            return;
        }
        if ("BadDeviceToken".equals(reason)) {
            log.warn("APNs 推送被拒: reason=BadDeviceToken, deviceToken={}。请确认 apns.production={} 与安装包环境一致 "
                    + "(Xcode 调试包为 false；TestFlight / App Store / Ad Hoc 为 true)", maskedToken, production);
            return;
        }
        log.warn("APNs 推送被拒: reason={}, deviceToken={}", reason, maskedToken);
    }

    /**
     * 对 deviceToken 进行脱敏，严禁明文打印完整 deviceToken
     */
    private String maskDeviceToken(String deviceToken) {
        if (deviceToken == null || deviceToken.length() < 12) {
            return "***";
        }
        return deviceToken.substring(0, 6) + "..." + deviceToken.substring(deviceToken.length() - 4);
    }

    public String getEnvironment() {
        if (!clientAvailable) return "unavailable";
        return production ? "production" : "sandbox";
    }

    public boolean isClientAvailable() {
        return this.clientAvailable;
    }

    @PreDestroy
    public void destroy() {
        if (apnsClient != null) {
            try {
                apnsClient.close().get(5, TimeUnit.SECONDS);
                log.info(">>> APNs Push Service 已安全关闭");
            } catch (Exception e) {
                log.warn("关闭 APNs Client 异常: {}", e.getMessage());
            }
        }
    }
}
