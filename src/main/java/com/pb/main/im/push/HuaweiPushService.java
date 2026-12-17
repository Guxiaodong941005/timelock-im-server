package com.pb.main.im.push;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.util.StringUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.util.Collections;

/**
 * 华为 Push Kit 服务端发送端 (REST V1)。
 * 鉴权：OAuth2 client_credentials -> https://oauth-login.cloud.huawei.com/oauth2/v3/token
 * 发送：POST https://push-api.cloud.huawei.com/v1/{clientId}/messages:send
 * 注意：clientId 是 AGC 项目设置中的 OAuth2.0 客户端 ID，多数情况下与 App ID 相同但需以控制台为准。
 * 凭证全部经环境变量注入，严禁写入配置文件后提交。
 */
@Service
public class HuaweiPushService extends AbstractVendorPushService {

    @Value("${im.push.huawei.client-id:}")
    private String clientId;

    @Value("${im.push.huawei.client-secret:}")
    private String clientSecret;

    /**
     * 通知点击行为类型：1 自定义 intent action，2 打开 URL，3 启动应用。默认 3。
     */
    @Value("${im.push.huawei.click-action-type:3}")
    private int clickActionType;

    /** 自定义 intent action (click-action-type=1 时必须配置，与客户端 manifest 一致) */
    @Value("${im.push.huawei.click-action:}")
    private String clickAction;

    /**
     * 消息分类标识。自研 IM 应用应在 AGC 申请"服务与通讯"类目后填 IM；
     * 未申请留空，此时走默认营销类配额，可能限频/不展示。
     */
    @Value("${im.push.huawei.category:}")
    private String category;

    @Value("${im.push.huawei.token-url:https://oauth-login.cloud.huawei.com/oauth2/v3/token}")
    private String tokenUrl;

    @Value("${im.push.huawei.send-url:https://push-api.cloud.huawei.com/v1/%s/messages:send}")
    private String sendUrlPattern;

    private volatile boolean available = false;

    @PostConstruct
    public void init() {
        available = StringUtil.isNotEmpty(clientId) && StringUtil.isNotEmpty(clientSecret);
        if (available) {
            log.info(">>> 华为推送通道已启用 (clientId={})", clientId);
        } else {
            log.info(">>> 华为推送通道未配置 (im.push.huawei.client-id/client-secret)，该通道推送将跳过");
        }
    }

    @Override
    public String channel() {
        return PushChannel.HUAWEI.wireName();
    }

    @Override
    public boolean isAvailable() {
        return available;
    }

    @Override
    protected AuthTokenResult fetchAuthToken() {
        try {
            JSONObject body = new JSONObject();
            body.put("grant_type", "client_credentials");
            body.put("client_id", clientId.trim());
            body.put("client_secret", clientSecret.trim());

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            JSONObject response = restTemplate().postForObject(tokenUrl, new HttpEntity<>(body.toJSONString(), headers), JSONObject.class);
            if (response == null || StringUtil.isEmpty(response.getString("access_token"))) {
                log.warn("华为推送鉴权失败: 响应缺少 access_token");
                return null;
            }
            return new AuthTokenResult(response.getString("access_token"), response.getLongValue("expires_in"));
        } catch (Exception e) {
            log.warn("华为推送鉴权异常: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public void sendPush(VendorPushMessage message) {
        if (!available || message == null || StringUtil.isEmpty(message.getDeviceToken())) {
            return;
        }
        String authToken = obtainAuthToken();
        if (authToken == null) {
            log.warn("华为推送跳过: 鉴权令牌不可用, deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        try {
            JSONObject response = doSend(message, authToken);
            handleSendResponse(message, authToken, response);
        } catch (Exception e) {
            log.warn("华为推送发送异常: {}, deviceToken={}", e.getMessage(), maskToken(message.getDeviceToken()));
        }
    }

    private JSONObject doSend(VendorPushMessage message, String authToken) {
        JSONObject notification = new JSONObject();
        notification.put("title", truncateTitle(message.getTitle()));
        notification.put("body", truncateBody(message.getBody()));
        JSONObject click = new JSONObject();
        click.put("type", clickActionType);
        if (clickActionType == 1 && StringUtil.isNotEmpty(clickAction)) {
            click.put("action", clickAction.trim());
        }
        notification.put("click_action", click);
        if (StringUtil.isNotEmpty(category)) {
            notification.put("category", category.trim());
        }

        JSONObject android = new JSONObject();
        android.put("notification", notification);

        JSONObject msg = new JSONObject();
        msg.put("android", android);
        msg.put("token", Collections.singletonList(message.getDeviceToken().trim()));
        if (StringUtil.isNotEmpty(message.getConversationId())) {
            JSONObject dataPayload = new JSONObject();
            dataPayload.put("convId", message.getConversationId());
            msg.put("data", dataPayload.toJSONString());
        }

        JSONObject requestBody = new JSONObject();
        requestBody.put("validate_only", false);
        requestBody.put("message", msg);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Authorization", "Bearer " + authToken);

        String url = String.format(sendUrlPattern, clientId.trim());
        return restTemplate().postForObject(url, new HttpEntity<>(requestBody.toJSONString(), headers), JSONObject.class);
    }

    /**
     * 返回码处理 (华为文档)：
     * - 80000000 成功
     * - 80100000 部分 token 失效；80300007 全部 token 失效 -> 摘除该 token
     * - 80200003 access token 过期 -> 废弃缓存令牌
     * - 80300002 无推送权限 (服务未开通/项目不匹配)，只告警不清 token
     */
    void handleSendResponse(VendorPushMessage message, String authToken, JSONObject response) {
        if (response == null) {
            log.warn("华为推送无响应体: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        String code = response.getString("code");
        if ("80000000".equals(code)) {
            log.debug("华为推送成功: deviceToken={}", maskToken(message.getDeviceToken()));
            return;
        }
        if ("80300007".equals(code) || "80100000".equals(code)) {
            forgetDeviceToken(message.getDeviceToken(), "huawei code=" + code);
            return;
        }
        if ("80200003".equals(code) || "80200001".equals(code)) {
            invalidateAuthToken(authToken);
            log.warn("华为推送鉴权令牌失效 (code={}), 下条消息将重新鉴权", code);
            return;
        }
        log.warn("华为推送失败: code={}, msg={}, deviceToken={}", code, response.getString("msg"), maskToken(message.getDeviceToken()));
    }
}
