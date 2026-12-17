package com.pb.main.im.push;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.util.StringUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import javax.annotation.PostConstruct;

/**
 * 小米 MiPush 服务端发送端 (V3 regid 单推)。
 * 鉴权：请求头 Authorization: key=<APP_SECRET>，无令牌换取流程。
 * 发送：POST https://api.xmpush.xiaomi.com/v3/message/regid (form-urlencoded)
 */
@Service
public class XiaomiPushService extends AbstractVendorPushService {

    @Value("${im.push.xiaomi.app-secret:}")
    private String appSecret;

    /** restricted_package_name：App 包名，必须与小米推送平台登记一致 */
    @Value("${im.push.xiaomi.package-name:}")
    private String packageName;

    /** MIUI 通知渠道 channel id (extra.channel_id)，需在客户端创建同名渠道，留空不携带 */
    @Value("${im.push.xiaomi.channel-id:}")
    private String channelId;

    /** 点击通知跳转的 intent uri (extra.intent_uri)，留空默认启动应用 */
    @Value("${im.push.xiaomi.intent-uri:}")
    private String intentUri;

    @Value("${im.push.xiaomi.time-to-live-ms:86400000}")
    private long timeToLiveMs;

    @Value("${im.push.xiaomi.send-url:https://api.xmpush.xiaomi.com/v3/message/regid}")
    private String sendUrl;

    private volatile boolean available = false;

    @PostConstruct
    public void init() {
        available = StringUtil.isNotEmpty(appSecret) && StringUtil.isNotEmpty(packageName);
        if (available) {
            log.info(">>> 小米推送通道已启用 (packageName={})", packageName);
        } else {
            log.info(">>> 小米推送通道未配置 (im.push.xiaomi.app-secret/package-name)，该通道推送将跳过");
        }
    }

    @Override
    public String channel() {
        return PushChannel.XIAOMI.wireName();
    }

    @Override
    public boolean isAvailable() {
        return available;
    }

    /** 小米无独立鉴权流程，令牌即 appSecret，不需要换票 */
    @Override
    protected AuthTokenResult fetchAuthToken() {
        return null;
    }

    @Override
    public void sendPush(VendorPushMessage message) {
        if (!available || message == null || StringUtil.isEmpty(message.getDeviceToken())) {
            return;
        }
        try {
            JSONObject response = doSend(message);
            handleSendResponse(message, response);
        } catch (Exception e) {
            log.warn("小米推送发送异常: {}, deviceToken={}", e.getMessage(), maskToken(message.getDeviceToken()));
        }
    }

    private JSONObject doSend(VendorPushMessage message) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("registration_id", message.getDeviceToken().trim());
        form.add("restricted_package_name", packageName.trim());
        form.add("title", truncateTitle(message.getTitle()));
        form.add("description", truncateBody(message.getBody()));
        form.add("pass_through", "0");
        form.add("time_to_live", String.valueOf(timeToLiveMs));
        if (StringUtil.isNotEmpty(channelId)) {
            form.add("extra.channel_id", channelId.trim());
        }
        if (StringUtil.isNotEmpty(intentUri)) {
            form.add("extra.intent_uri", intentUri.trim());
        }
        if (StringUtil.isNotEmpty(message.getConversationId())) {
            form.add("extra.convId", message.getConversationId());
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        headers.set("Authorization", "key=" + appSecret.trim());

        return restTemplate().postForObject(sendUrl, new HttpEntity<>(form, headers), JSONObject.class);
    }

    /**
     * 小米响应：{"result":"ok","code":0,...} 成功；其他 result/code 为失败。
     * 失效 regId 在响应中无稳定的单条级反馈字段 (批量统计维度)，统一告警由人工/回执治理。
     */
    void handleSendResponse(VendorPushMessage message, JSONObject response) {
        if (response == null) {
            log.warn("小米推送无响应体: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        if ("ok".equals(response.getString("result"))) {
            log.debug("小米推送成功: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        log.warn("小米推送失败: result={}, code={}, reason={}, deviceToken={}",
                response.getString("result"), response.getString("code"), response.getString("reason"),
                maskToken(message.getDeviceToken()));
    }
}
