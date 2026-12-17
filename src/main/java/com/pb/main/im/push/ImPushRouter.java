package com.pb.main.im.push;

import com.pb.main.im.session.SessionManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 离线推送给路由层：按用户设备绑定 (devicePlatform/pushChannel) 把离线通知分发到
 * APNs 或国内 Android 厂商通道。职责边界：
 * - 只读取 SessionManager 的绑定快照，不维护绑定关系
 * - iOS/APNs 调用本身异步 (Pushy)；厂商 HTTP 调用在此统一异步化，绝不阻塞消息主链路
 * - 通道未配置/不可用时安静降级 (日志告警)，推送失败不影响消息落库与在线 PUSH
 */
@Slf4j
@Service
public class ImPushRouter {

    @Autowired
    private SessionManager sessionManager;

    @Autowired
    private ApnsPushService apnsPushService;

    @Autowired(required = false)
    private List<VendorPushService> vendorServices;

    private final Map<String, VendorPushService> vendorByChannel = new ConcurrentHashMap<>();

    /** 厂商推送为同步 HTTP 调用，统一在独立线程池执行；队列满时丢弃并告警，绝不阻塞发消息线程 */
    private final ThreadPoolExecutor vendorExecutor = new ThreadPoolExecutor(2, 4,
            60L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(500), runnable -> {
        Thread thread = new Thread(runnable, "im-vendor-push");
        thread.setDaemon(true);
        return thread;
    }, (runnable, executor) -> log.warn("厂商推送队列已满，丢弃一条离线推送任务"));

    private volatile boolean vendorIndexReady = false;

    private void ensureVendorIndex() {
        if (vendorIndexReady) {
            return;
        }
        synchronized (this) {
            if (vendorIndexReady) {
                return;
            }
            if (vendorServices != null) {
                for (VendorPushService service : vendorServices) {
                    vendorByChannel.put(service.channel(), service);
                }
            }
            vendorIndexReady = true;
            log.info(">>> IM 离线推送给路由就绪, 已注册厂商通道: {}", vendorByChannel.keySet());
        }
    }

    private VendorPushService vendorServiceFor(PushChannel channel) {
        ensureVendorIndex();
        VendorPushService service = vendorByChannel.get(channel.wireName());
        return service != null && service.isAvailable() ? service : null;
    }

    /**
     * 该用户当前是否存在可用的离线推送通路 (有绑定 token 且对应通道发送端可用)
     */
    public boolean isOfflinePushAvailable(String userId) {
        DevicePushBinding binding = sessionManager.getDevicePushBinding(userId);
        if (binding == null || !binding.hasToken()) {
            return false;
        }
        PushChannel effective = binding.effectiveChannel();
        if (effective == null) {
            return false;
        }
        if (effective == PushChannel.APNS) {
            return apnsPushService.isClientAvailable();
        }
        return vendorServiceFor(effective) != null;
    }

    /**
     * 发送离线推送。路由规则：
     * - 显式 pushChannel 优先 (android 各厂商)
     * - 无显式通道时按历史行为兜底 APNs (兼容只上报 deviceToken 的老 iOS 客户端)
     * - android 平台但通道未知/未配置：明确拒绝误发 APNs，告警提醒接入方
     */
    public void sendOfflinePush(String userId, String title, String body, String conversationId, int badge) {
        DevicePushBinding binding = sessionManager.getDevicePushBinding(userId);
        if (binding == null || !binding.hasToken()) {
            return;
        }

        PushChannel effective = binding.effectiveChannel();
        if (effective == null) {
            log.warn("用户 [{}] 为 Android 设备但未上报可用 pushChannel，无法路由离线推送 (请客户端上报 huawei/xiaomi/oppo/vivo/honor/meizu)", userId);
            return;
        }

        if (effective == PushChannel.APNS) {
            if (apnsPushService.isClientAvailable()) {
                apnsPushService.sendPushNotification(binding.getDeviceToken(), title, body, conversationId, badge);
            }
            return;
        }

        VendorPushService service = vendorServiceFor(effective);
        if (service == null) {
            log.warn("用户 [{}] 推送通道 [{}] 未配置凭证或不可用，离线推送跳过", userId, effective.wireName());
            return;
        }
        VendorPushMessage message = new VendorPushMessage(binding.getDeviceToken(), title, body, conversationId, badge);
        try {
            vendorExecutor.execute(() -> service.sendPush(message));
        } catch (Exception e) {
            log.warn("提交厂商推送任务失败: channel={}, err={}", effective.wireName(), e.getMessage());
        }
    }

    @PreDestroy
    public void destroy() {
        vendorExecutor.shutdown();
        try {
            if (!vendorExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                vendorExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            vendorExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
