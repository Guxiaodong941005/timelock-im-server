package com.pb.main.im.push;

/**
 * 厂商通道通知栏推送请求。badge 仅 iOS 语义完整，Android 厂商端实现可忽略。
 */
public class VendorPushMessage {

    private final String deviceToken;
    private final String title;
    private final String body;
    private final String conversationId;
    private final int badge;

    public VendorPushMessage(String deviceToken, String title, String body, String conversationId, int badge) {
        this.deviceToken = deviceToken;
        this.title = title;
        this.body = body;
        this.conversationId = conversationId;
        this.badge = badge;
    }

    public String getDeviceToken() {
        return deviceToken;
    }

    public String getTitle() {
        return title;
    }

    public String getBody() {
        return body;
    }

    public String getConversationId() {
        return conversationId;
    }

    public int getBadge() {
        return badge;
    }
}
