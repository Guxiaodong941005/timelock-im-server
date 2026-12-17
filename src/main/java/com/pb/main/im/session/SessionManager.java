package com.pb.main.im.session;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.im.config.ImRedisConfig;
import com.pb.main.im.constant.IMCommand;
import com.pb.main.im.protocol.IMPacket;
import com.pb.main.im.protocol.ImRouteMessage;
import com.pb.main.im.push.PushChannel;
import com.pb.main.util.StringUtil;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.util.Attribute;
import io.netty.util.AttributeKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * IM 本地与分布式会话管理器
 * 客户端单点登录模型：同一 userId 同一时刻只允许 1 条活跃长连接。
 * 新设备/新协议登录时，踢掉旧连接 (发送 1005 AUTH_KICK 并关闭)，并通过 Redis Pub/Sub 广播跨节点踢线。
 */
@Slf4j
@Component
public class SessionManager {

    public static final AttributeKey<String> USER_ID_KEY = AttributeKey.valueOf("IM_USER_ID");
    public static final AttributeKey<String> SESSION_OWNER_KEY = AttributeKey.valueOf("IM_SESSION_OWNER");
    public static final AttributeKey<Boolean> KICKED_KEY = AttributeKey.valueOf("IM_KICKED");
    public static final String SPRING_WS_USER_ID = "IM_SPRING_WS_USER_ID";
    public static final String SPRING_WS_SESSION_OWNER = "IM_SPRING_WS_SESSION_OWNER";
    public static final String SPRING_WS_KICKED = "IM_SPRING_WS_KICKED";

    /** Redis 在线标记的活跃时间有效窗口：客户端心跳 20s，超过 90s 未活跃视为离线 (防止节点异常退出后 online=1 残留) */
    public static final long ONLINE_ACTIVE_WINDOW_MS = 90_000L;

    private static final String SESSION_KEY_PREFIX = "im:user:session:";
    /** deviceToken 唯一归属反向映射：im:device:token:<token> -> userId */
    private static final String DEVICE_TOKEN_KEY_PREFIX = "im:device:token:";
    private static final String FIELD_DEVICE_TOKEN = "deviceToken";
    private static final String FIELD_DEVICE_PLATFORM = "devicePlatform";
    private static final String FIELD_PUSH_CHANNEL = "pushChannel";
    private static final String FIELD_ACTIVE_AT = "activeAt";
    /**
     * session hash 与 token 反向映射的保留期。deviceToken 就存在这里，必须与登录态有效期 (1 年) 对齐：
     * 只保留 7 天的话，用户超过一周没打开 App 就再也收不到离线推送。
     * 失效 token 由登出和 APNs 的 410 回执主动摘除，不靠过期清理。
     */
    public static final long SESSION_TTL_DAYS = 365;

    /** 心跳续活：仅当 session hash 仍存在时写 activeAt，避免凭空重建无 TTL 的残缺 hash */
    private static final String TOUCH_ACTIVE_LUA =
            "if redis.call('EXISTS', KEYS[1]) == 1 then " +
            "redis.call('HSET', KEYS[1], 'activeAt', ARGV[1]); return 1 else return 0 end";

    /**
     * 节点唯一实例标识，用于区分 Redis Pub/Sub 消息来源，防止本地重复投递
     */
    private final String nodeInstanceId = UUID.randomUUID().toString();

    /**
     * 本地 Netty Channel 表 (单点登录：userId -> Channel)
     */
    private final ConcurrentHashMap<String, Channel> userNettyChannels = new ConcurrentHashMap<>();

    /**
     * 本地 Spring WebSocketSession 表 (单点登录：userId -> WebSocketSession)
     */
    private final ConcurrentHashMap<String, WebSocketSession> userSpringSessions = new ConcurrentHashMap<>();

    @Autowired(required = false)
    private StringRedisTemplate stringRedisTemplate;

    /**
     * 踢掉用户的本地旧连接 (Netty 与 Spring WS)
     */
    public void kickUserLocally(String userId, Channel excludeChannel, WebSocketSession excludeSession) {
        if (StringUtil.isEmpty(userId)) {
            return;
        }

        IMPacket<Object> kickPacket = IMPacket.fail(IMCommand.AUTH_KICK, "0", 401, "账号已在其他设备登录");
        String kickJson = JSONObject.toJSONString(kickPacket);

        // 1. 踢掉旧 Netty 连接
        Channel oldNetty = userNettyChannels.get(userId);
        if (oldNetty != null) {
            boolean shouldKickNetty = (excludeChannel == null) || (oldNetty != excludeChannel && !oldNetty.equals(excludeChannel));
            if (shouldKickNetty) {
                Attribute<Boolean> kickedAttr = oldNetty.attr(KICKED_KEY);
                if (kickedAttr != null) {
                    kickedAttr.set(true);
                }
                userNettyChannels.remove(userId);
                log.info("单点登录踢下线: 正在关闭 Netty 用户 [{}] 的旧连接: {}", userId, oldNetty.remoteAddress());
                if (oldNetty.isActive()) {
                    try {
                        oldNetty.writeAndFlush(new TextWebSocketFrame(kickJson))
                                .addListener(ChannelFutureListener.CLOSE);
                    } catch (Exception e) {
                        log.warn("踢掉旧 Netty 连接异常: userId={}, err={}", userId, e.getMessage());
                    }
                }
            }
        }

        // 2. 踢掉旧 Spring WS 连接
        WebSocketSession oldSpring = userSpringSessions.get(userId);
        if (oldSpring != null) {
            boolean shouldKickSpring = (excludeSession == null) || (oldSpring != excludeSession && (oldSpring.getId() == null || excludeSession.getId() == null || !oldSpring.getId().equals(excludeSession.getId())));
            if (shouldKickSpring) {
                oldSpring.getAttributes().put(SPRING_WS_KICKED, true);
                userSpringSessions.remove(userId);
                log.info("单点登录踢下线: 正在关闭 Spring WS 用户 [{}] 的旧连接: {}", userId, oldSpring.getId());
                if (oldSpring.isOpen()) {
                    try {
                        synchronized (oldSpring) {
                            oldSpring.sendMessage(new TextMessage(kickJson));
                            oldSpring.close();
                        }
                    } catch (Exception e) {
                        log.warn("踢掉旧 Spring WS 连接异常: userId={}, err={}", userId, e.getMessage());
                    }
                }
            }
        }
    }

    /**
     * 踢掉用户的所有旧连接 (本地踢线 + Redis Pub/Sub 集群广播踢线)
     */
    public void kickUser(String userId, Channel excludeChannel, WebSocketSession excludeSession) {
        if (StringUtil.isEmpty(userId)) {
            return;
        }

        // 1. 本机踢掉旧连接
        kickUserLocally(userId, excludeChannel, excludeSession);

        // 2. 广播到集群其他节点踢掉该用户的旧连接
        broadcastKickUser(userId, null);
    }

    private void broadcastKickUser(String userId, String sessionOwner) {
        try {
            if (stringRedisTemplate != null) {
                IMPacket<Object> kickPacket = IMPacket.fail(IMCommand.AUTH_KICK, "0", 401, "账号已在其他设备登录");
                ImRouteMessage routeMsg = ImRouteMessage.builder()
                        .targetUserId(userId)
                        .packet(kickPacket)
                        .nodeInstanceId(this.nodeInstanceId)
                        .sessionOwner(sessionOwner)
                        .build();
                stringRedisTemplate.convertAndSend(ImRedisConfig.IM_ROUTE_TOPIC, JSONObject.toJSONString(routeMsg));
            }
        } catch (Exception e) {
            log.warn("Redis 广播踢线消息失败: userId={}, err={}", userId, e.getMessage());
        }
    }

    /**
     * 绑定 Netty Channel 并更新在线状态 (单点登录：先踢旧连接再绑定新连接)
     */
    public void bindNettySession(String userId, Channel channel, String deviceToken) {
        bindNettySession(userId, channel, deviceToken, null, null);
    }

    /**
     * 绑定 Netty Channel (含推送平台/通道)，devicePlatform 为 ios/android，pushChannel 为 apns/huawei/xiaomi/oppo/vivo/honor/meizu
     */
    public void bindNettySession(String userId, Channel channel, String deviceToken, String devicePlatform, String pushChannel) {
        if (StringUtil.isEmpty(userId) || channel == null) {
            return;
        }

        String sessionOwner = newSessionOwner();

        // 1. 先踢本机旧连接
        kickUserLocally(userId, channel, null);

        // 2. 绑定新连接并声明所有权；旧连接稍后的 close 回调只能清理自己的代次
        Attribute<String> userAttr = channel.attr(USER_ID_KEY);
        if (userAttr != null) {
            userAttr.set(userId);
        }
        Attribute<String> ownerAttr = channel.attr(SESSION_OWNER_KEY);
        if (ownerAttr != null) {
            ownerAttr.set(sessionOwner);
        }
        userNettyChannels.put(userId, channel);
        updateRedisOnlineStatus(userId, true, deviceToken, sessionOwner, devicePlatform, pushChannel);

        // 3. Redis 所有权可见后再通知其他节点踢旧连接
        broadcastKickUser(userId, sessionOwner);
        log.info("Netty 用户 [{}] 绑定成功, remoteAddress: {}", userId, channel.remoteAddress());
    }

    /**
     * 兼容旧接口 bindSession
     */
    public void bindSession(String userId, Channel channel, String deviceToken) {
        if (channel != null) {
            bindNettySession(userId, channel, deviceToken);
        } else {
            updateRedisOnlineStatus(userId, true, deviceToken, newSessionOwner(), null, null);
        }
    }

    /**
     * 解绑 Netty Channel
     */
    public void unbindNettySession(Channel channel) {
        if (channel == null) {
            return;
        }
        Attribute<String> userAttr = channel.attr(USER_ID_KEY);
        String userId = userAttr != null ? userAttr.get() : null;
        Attribute<String> ownerAttr = channel.attr(SESSION_OWNER_KEY);
        String sessionOwner = ownerAttr != null ? ownerAttr.get() : null;
        Attribute<Boolean> kickedAttr = channel.attr(KICKED_KEY);
        Boolean kicked = kickedAttr != null ? kickedAttr.get() : null;
        if (StringUtil.isNotEmpty(userId)) {
            userNettyChannels.remove(userId, channel);
            if (!Boolean.TRUE.equals(kicked) && !hasLocalConnection(userId)) {
                updateRedisOnlineStatus(userId, false, null, sessionOwner, null, null);
            }
            log.info("Netty 用户 [{}] 解绑连接, 被动踢线={}", userId, kicked);
        }
    }

    /**
     * 兼容旧接口 unbindSession
     */
    public void unbindSession(Channel channel) {
        unbindNettySession(channel);
    }

    /**
     * 绑定 Spring WebSocketSession (单点登录：先踢旧连接再绑定新连接)
     */
    public void bindSpringSession(String userId, WebSocketSession session, String deviceToken) {
        bindSpringSession(userId, session, deviceToken, null, null);
    }

    /**
     * 绑定 Spring WebSocketSession (含推送平台/通道)
     */
    public void bindSpringSession(String userId, WebSocketSession session, String deviceToken, String devicePlatform, String pushChannel) {
        if (StringUtil.isEmpty(userId) || session == null) {
            return;
        }

        String sessionOwner = newSessionOwner();

        // 1. 先踢本机旧连接
        kickUserLocally(userId, null, session);

        // 2. 绑定新连接并声明所有权；旧连接稍后的 close 回调只能清理自己的代次
        session.getAttributes().put(SPRING_WS_USER_ID, userId);
        session.getAttributes().put(SPRING_WS_SESSION_OWNER, sessionOwner);
        userSpringSessions.put(userId, session);
        updateRedisOnlineStatus(userId, true, deviceToken, sessionOwner, devicePlatform, pushChannel);

        // 3. Redis 所有权可见后再通知其他节点踢旧连接
        broadcastKickUser(userId, sessionOwner);
        log.info("Spring WS 用户 [{}] 绑定成功, sessionId: {}", userId, session.getId());
    }

    /**
     * 解绑 Spring WebSocketSession
     */
    public void unbindSpringSession(WebSocketSession session) {
        if (session == null) {
            return;
        }
        String userId = (String) session.getAttributes().get(SPRING_WS_USER_ID);
        String sessionOwner = (String) session.getAttributes().get(SPRING_WS_SESSION_OWNER);
        Boolean kicked = (Boolean) session.getAttributes().get(SPRING_WS_KICKED);
        if (StringUtil.isNotEmpty(userId)) {
            WebSocketSession current = userSpringSessions.get(userId);
            if (current != null && current.getId().equals(session.getId())) {
                userSpringSessions.remove(userId);
            }
            if (!Boolean.TRUE.equals(kicked) && !hasLocalConnection(userId)) {
                updateRedisOnlineStatus(userId, false, null, sessionOwner, null, null);
            }
            log.info("Spring WS 用户 [{}] 解绑连接: sessionId: {}, 被动踢线={}", userId, session.getId(), kicked);
        }
    }

    /**
     * 检查本地是否有活跃连接 (Netty 或 Spring WS)
     */
    public boolean hasLocalConnection(String userId) {
        if (StringUtil.isEmpty(userId)) {
            return false;
        }

        Channel ch = userNettyChannels.get(userId);
        if (ch != null && ch.isActive()) {
            return true;
        }

        WebSocketSession session = userSpringSessions.get(userId);
        if (session != null && session.isOpen()) {
            return true;
        }

        return false;
    }

    /**
     * 获取用户首个本地活跃 Netty Channel
     */
    public Channel getLocalChannel(String userId) {
        if (StringUtil.isEmpty(userId)) {
            return null;
        }
        Channel ch = userNettyChannels.get(userId);
        if (ch != null && ch.isActive()) {
            return ch;
        }
        return null;
    }

    /**
     * 通过 Channel 获取绑定的 UserId
     */
    public String getUserIdByChannel(Channel channel) {
        if (channel == null) {
            return null;
        }
        Attribute<String> userAttr = channel.attr(USER_ID_KEY);
        return userAttr != null ? userAttr.get() : null;
    }

    /**
     * 判断用户是否在线 (本地优先，再查 Redis)
     */
    public boolean isUserOnline(String userId) {
        if (StringUtil.isEmpty(userId)) {
            return false;
        }
        if (hasLocalConnection(userId)) {
            return true;
        }
        try {
            if (stringRedisTemplate != null) {
                String sessionKey = SESSION_KEY_PREFIX + userId;
                Object online = stringRedisTemplate.opsForHash().get(sessionKey, "online");
                if (!"1".equals(online)) {
                    return false;
                }
                // online=1 还必须在活跃窗口内，否则是节点异常退出后的残留标记
                Object activeAt = stringRedisTemplate.opsForHash().get(sessionKey, FIELD_ACTIVE_AT);
                if (activeAt == null) {
                    return false;
                }
                long activeAtMs = Long.parseLong(String.valueOf(activeAt));
                return System.currentTimeMillis() - activeAtMs < ONLINE_ACTIVE_WINDOW_MS;
            }
        } catch (Exception e) {
            log.warn("Redis 查询用户 [{}] 在线状态失败: {}", userId, e.getMessage());
        }
        return false;
    }

    /**
     * 获取用户绑定的 DeviceToken (用于 APNs 离线推送)
     */
    public String getDeviceToken(String userId) {
        if (StringUtil.isEmpty(userId)) {
            return null;
        }
        try {
            if (stringRedisTemplate != null) {
                String sessionKey = SESSION_KEY_PREFIX + userId;
                Object dt = stringRedisTemplate.opsForHash().get(sessionKey, "deviceToken");
                return dt != null ? dt.toString() : null;
            }
        } catch (Exception e) {
            log.warn("Redis 查询用户 [{}] deviceToken 失败: {}", userId, e.getMessage());
        }
        return null;
    }

    /**
     * 获取用户设备的离线推送绑定快照 (token + 平台 + 通道)，无 token 时返回 null
     */
    public com.pb.main.im.push.DevicePushBinding getDevicePushBinding(String userId) {
        if (StringUtil.isEmpty(userId)) {
            return null;
        }
        try {
            if (stringRedisTemplate != null) {
                String sessionKey = SESSION_KEY_PREFIX + userId;
                Object dt = stringRedisTemplate.opsForHash().get(sessionKey, FIELD_DEVICE_TOKEN);
                if (dt == null) {
                    return null;
                }
                Object platform = stringRedisTemplate.opsForHash().get(sessionKey, FIELD_DEVICE_PLATFORM);
                Object channel = stringRedisTemplate.opsForHash().get(sessionKey, FIELD_PUSH_CHANNEL);
                return new com.pb.main.im.push.DevicePushBinding(String.valueOf(dt),
                        platform != null ? platform.toString() : null,
                        channel != null ? channel.toString() : null);
            }
        } catch (Exception e) {
            log.warn("Redis 查询用户 [{}] 推送绑定失败: {}", userId, e.getMessage());
        }
        return null;
    }

    /**
     * 心跳续活：刷新 Redis 中的 activeAt (仅本节点持有该用户连接时)
     */
    public void touchActive(String userId) {
        if (StringUtil.isEmpty(userId) || stringRedisTemplate == null || !hasLocalConnection(userId)) {
            return;
        }
        try {
            DefaultRedisScript<Long> script = new DefaultRedisScript<>();
            script.setResultType(Long.class);
            script.setScriptText(TOUCH_ACTIVE_LUA);
            stringRedisTemplate.execute(script, Arrays.asList(SESSION_KEY_PREFIX + userId),
                    String.valueOf(System.currentTimeMillis()));
        } catch (Exception e) {
            log.warn("Redis 刷新用户 [{}] 活跃时间失败: {}", userId, e.getMessage());
        }
    }

    /**
     * 清除用户绑定的 deviceToken 及其反向映射 (用户登出时调用，登出后该设备不再收到此账号的离线推送)
     */
    public void clearDeviceToken(String userId) {
        if (StringUtil.isEmpty(userId) || stringRedisTemplate == null) {
            return;
        }
        try {
            String sessionKey = SESSION_KEY_PREFIX + userId;
            Object old = stringRedisTemplate.opsForHash().get(sessionKey, FIELD_DEVICE_TOKEN);
            stringRedisTemplate.opsForHash().delete(sessionKey, FIELD_DEVICE_TOKEN);
            stringRedisTemplate.opsForHash().delete(sessionKey, FIELD_DEVICE_PLATFORM);
            stringRedisTemplate.opsForHash().delete(sessionKey, FIELD_PUSH_CHANNEL);
            if (old != null) {
                releaseDeviceTokenOwnership(String.valueOf(old), userId);
            }
        } catch (Exception e) {
            log.warn("Redis 清除用户 [{}] deviceToken 失败: {}", userId, e.getMessage());
        }
    }

    /**
     * APNs 明确告知 token 已失效 (410 Unregistered) 时调用：按反向映射找到归属用户并摘除。
     * 归属用户若已换绑别的 token，则只删反向映射，不动对方当前的 token。
     */
    public void forgetDeviceToken(String deviceToken) {
        if (StringUtil.isEmpty(deviceToken) || stringRedisTemplate == null) {
            return;
        }
        try {
            String tokenKey = DEVICE_TOKEN_KEY_PREFIX + deviceToken;
            String owner = stringRedisTemplate.opsForValue().get(tokenKey);
            if (StringUtil.isNotEmpty(owner)) {
                String sessionKey = SESSION_KEY_PREFIX + owner;
                Object current = stringRedisTemplate.opsForHash().get(sessionKey, FIELD_DEVICE_TOKEN);
                if (deviceToken.equals(current)) {
                    stringRedisTemplate.opsForHash().delete(sessionKey, FIELD_DEVICE_TOKEN);
                }
            }
            stringRedisTemplate.delete(tokenKey);
        } catch (Exception e) {
            log.warn("Redis 摘除失效 deviceToken 失败: {}", e.getMessage());
        }
    }

    /**
     * 反向映射仍指向该用户时才删除，避免误删已被其他账号接管的 token
     */
    private void releaseDeviceTokenOwnership(String deviceToken, String userId) {
        if (StringUtil.isEmpty(deviceToken)) {
            return;
        }
        String tokenKey = DEVICE_TOKEN_KEY_PREFIX + deviceToken;
        String owner = stringRedisTemplate.opsForValue().get(tokenKey);
        if (userId.equals(owner)) {
            stringRedisTemplate.delete(tokenKey);
        }
    }

    /**
     * 绑定时维护 deviceToken 归属：
     * - 本次未带 token：清掉该用户旧 token (换设备未带 token 时旧设备不再收推送)
     * - 带 token：一个 token 只能属于一个 userId，之前属于别人的要从对方 session 中摘除
     */
    private void bindDeviceToken(String userId, String sessionKey, String deviceToken, String devicePlatform, String pushChannel) {
        try {
            Object oldObj = stringRedisTemplate.opsForHash().get(sessionKey, FIELD_DEVICE_TOKEN);
            String oldToken = oldObj != null ? String.valueOf(oldObj) : null;

            if (deviceToken == null) {
                if (oldToken != null) {
                    stringRedisTemplate.opsForHash().delete(sessionKey, FIELD_DEVICE_TOKEN);
                    releaseDeviceTokenOwnership(oldToken, userId);
                }
                // 无 token 时平台/通道一并清除，避免残留错误路由
                stringRedisTemplate.opsForHash().delete(sessionKey, FIELD_DEVICE_PLATFORM);
                stringRedisTemplate.opsForHash().delete(sessionKey, FIELD_PUSH_CHANNEL);
                return;
            }

            if (oldToken != null && !oldToken.equals(deviceToken)) {
                releaseDeviceTokenOwnership(oldToken, userId);
            }

            String tokenKey = DEVICE_TOKEN_KEY_PREFIX + deviceToken;
            String prevOwner = stringRedisTemplate.opsForValue().get(tokenKey);
            if (StringUtil.isNotEmpty(prevOwner) && !prevOwner.equals(userId)) {
                String prevSessionKey = SESSION_KEY_PREFIX + prevOwner;
                Object prevToken = stringRedisTemplate.opsForHash().get(prevSessionKey, FIELD_DEVICE_TOKEN);
                if (deviceToken.equals(prevToken)) {
                    stringRedisTemplate.opsForHash().delete(prevSessionKey, FIELD_DEVICE_TOKEN);
                    log.info("deviceToken 归属变更: 已从用户 [{}] 摘除，改绑用户 [{}]", prevOwner, userId);
                }
            }
            stringRedisTemplate.opsForValue().set(tokenKey, userId, SESSION_TTL_DAYS, TimeUnit.DAYS);
            stringRedisTemplate.opsForHash().put(sessionKey, FIELD_DEVICE_TOKEN, deviceToken);
            putOrDeleteHashField(sessionKey, FIELD_DEVICE_PLATFORM, devicePlatform);
            putOrDeleteHashField(sessionKey, FIELD_PUSH_CHANNEL, pushChannel);
        } catch (Exception e) {
            log.warn("Redis 维护用户 [{}] deviceToken 归属失败: {}", userId, e.getMessage());
        }
    }

    private void putOrDeleteHashField(String sessionKey, String field, String value) {
        if (value != null) {
            stringRedisTemplate.opsForHash().put(sessionKey, field, value);
        } else {
            stringRedisTemplate.opsForHash().delete(sessionKey, field);
        }
    }

    /**
     * 归一化客户端上报的 pushChannel；无法识别时返回 null 并告警 (路由层会按规则降级)
     */
    private String normalizePushChannel(String raw, String userId) {
        String normalized = PushChannel.normalizeChannelName(raw);
        if (normalized == null) {
            return null;
        }
        if (PushChannel.fromChannelName(normalized) == null) {
            log.warn("用户 [{}] 上报了未知 pushChannel [{}]，离线推送将无法路由", userId, normalized);
            return null;
        }
        return normalized;
    }

    /**
     * 向用户本地连接投递数据包
     * @return 是否成功向本地连接投递
     */
    public boolean sendPacketLocally(String userId, IMPacket<?> packet) {
        if (StringUtil.isEmpty(userId) || packet == null) {
            return false;
        }

        boolean sent = false;
        String json = JSONObject.toJSONString(packet);

        // 1. Netty 通道
        Channel ch = userNettyChannels.get(userId);
        if (ch != null && ch.isActive()) {
            ch.writeAndFlush(new TextWebSocketFrame(json));
            sent = true;
        }

        // 2. Spring WS 通道
        WebSocketSession session = userSpringSessions.get(userId);
        if (session != null && session.isOpen()) {
            synchronized (session) {
                try {
                    session.sendMessage(new TextMessage(json));
                    sent = true;
                } catch (Exception e) {
                    log.warn("Spring WS 向用户 [{}] 发送数据包失败: {}", userId, e.getMessage());
                }
            }
        }

        return sent;
    }

    /**
     * 发送 Packet 给指定用户 (本地投递 + Redis Pub/Sub 集群广播)
     */
    public boolean sendPacket(String userId, IMPacket<?> packet) {
        if (StringUtil.isEmpty(userId) || packet == null) {
            return false;
        }

        // 1. 本地连接直投
        boolean deliveredLocally = sendPacketLocally(userId, packet);

        // 2. 跨节点路由广播 (Redis Pub/Sub)，让其他节点有该用户连接时也能投递
        try {
            if (stringRedisTemplate != null) {
                ImRouteMessage routeMsg = ImRouteMessage.builder()
                        .targetUserId(userId)
                        .packet(packet)
                        .nodeInstanceId(this.nodeInstanceId)
                        .build();
                stringRedisTemplate.convertAndSend(ImRedisConfig.IM_ROUTE_TOPIC, JSONObject.toJSONString(routeMsg));
            }
        } catch (Exception e) {
            log.warn("Redis 路由发布失败: userId={}, err={}", userId, e.getMessage());
        }

        return deliveredLocally || isUserOnline(userId);
    }

    /**
     * Redis Pub/Sub 跨节点消息监听回调 (仅投递本节点连接或踢掉本节点连接)
     */
    public void onRouteMessage(String message) {
        if (StringUtil.isEmpty(message)) {
            return;
        }

        try {
            ImRouteMessage routeMsg = JSONObject.parseObject(message, ImRouteMessage.class);
            if (routeMsg == null || this.nodeInstanceId.equals(routeMsg.getNodeInstanceId())) {
                // 本节点发出的广播或空包，忽略
                return;
            }

            // 如果是踢下线包，执行本地踢线
            if (routeMsg.getPacket() != null && routeMsg.getPacket().getCmd() == IMCommand.AUTH_KICK) {
                if (StringUtil.isNotEmpty(routeMsg.getSessionOwner()) && !isCurrentRedisOwner(
                        routeMsg.getTargetUserId(), routeMsg.getSessionOwner())) {
                    log.info("忽略已过期的跨节点踢线广播: userId={}", routeMsg.getTargetUserId());
                    return;
                }
                kickUserLocally(routeMsg.getTargetUserId(), null, null);
                return;
            }

            // 订阅端只投递本地连接
            sendPacketLocally(routeMsg.getTargetUserId(), routeMsg.getPacket());
        } catch (Exception e) {
            log.warn("处理 Redis 跨节点路由消息异常: {}", e.getMessage());
        }
    }

    private String newSessionOwner() {
        return nodeInstanceId + ":" + UUID.randomUUID();
    }

    private boolean isCurrentRedisOwner(String userId, String sessionOwner) {
        try {
            if (stringRedisTemplate == null) return false;
            String sessionKey = SESSION_KEY_PREFIX + userId;
            Object currentOwner = stringRedisTemplate.opsForHash().get(sessionKey, "sessionOwner");
            return sessionOwner.equals(currentOwner);
        } catch (Exception e) {
            log.warn("Redis 校验用户 [{}] session 所有权失败: {}", userId, e.getMessage());
            return false;
        }
    }

    private void updateRedisOnlineStatus(String userId, boolean online, String deviceToken, String sessionOwner,
                                         String devicePlatform, String pushChannel) {
        try {
            if (stringRedisTemplate != null) {
                String sessionKey = SESSION_KEY_PREFIX + userId;
                if (online) {
                    Map<String, String> values = new HashMap<>();
                    values.put("online", "1");
                    values.put("sessionOwner", sessionOwner);
                    values.put(FIELD_ACTIVE_AT, String.valueOf(System.currentTimeMillis()));
                    stringRedisTemplate.opsForHash().putAll(sessionKey, values);
                    String normalizedToken = (deviceToken != null && !deviceToken.trim().isEmpty()) ? deviceToken.trim() : null;
                    bindDeviceToken(userId, sessionKey, normalizedToken,
                            PushChannel.normalizePlatform(devicePlatform), normalizePushChannel(pushChannel, userId));
                    stringRedisTemplate.expire(sessionKey, SESSION_TTL_DAYS, TimeUnit.DAYS);
                } else if (StringUtil.isNotEmpty(sessionOwner)) {
                    DefaultRedisScript<Long> script = new DefaultRedisScript<>();
                    script.setResultType(Long.class);
                    script.setScriptText("if redis.call('HGET', KEYS[1], 'sessionOwner') == ARGV[1] then " +
                            "redis.call('HSET', KEYS[1], 'online', '0'); " +
                            "redis.call('EXPIRE', KEYS[1], ARGV[2]); return 1 else return 0 end");
                    stringRedisTemplate.execute(script, Arrays.asList(sessionKey), sessionOwner,
                            String.valueOf(TimeUnit.DAYS.toSeconds(SESSION_TTL_DAYS)));
                }
            }
        } catch (Exception e) {
            log.warn("Redis 更新用户 [{}] session 失败: {}", userId, e.getMessage());
        }
    }
}
