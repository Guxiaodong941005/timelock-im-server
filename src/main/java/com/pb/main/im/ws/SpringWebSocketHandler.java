package com.pb.main.im.ws;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.im.constant.IMCommand;
import com.pb.main.im.dto.ImMsgReadDto;
import com.pb.main.im.dto.ImMsgSendDto;
import com.pb.main.im.dto.ImRevokeDto;
import com.pb.main.im.dto.ImSyncPullDto;
import com.pb.main.im.protocol.IMPacket;
import com.pb.main.im.service.IMService;
import com.pb.main.im.session.SessionManager;
import com.pb.main.im.vo.ImMessageVO;
import com.pb.main.im.vo.ImMsgReadResultVO;
import com.pb.main.im.vo.ImSyncPullVO;
import com.pb.main.util.StringUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Spring WebSocket 处理器 (8091 端口挂载 /server/im-ws)
 * 与 Netty WebSocket (8092) 保持 100% 协议与能力对等，支持 iOS DEBUG 直连
 */
@Slf4j
@Component
public class SpringWebSocketHandler extends TextWebSocketHandler {

    @Autowired
    private IMService imService;

    @Autowired
    private SessionManager sessionManager;

    /** 建连后必须在该时限内完成鉴权，否则关闭 (防止未鉴权连接长期占用资源) */
    public static final long AUTH_TIMEOUT_MS = 15_000L;
    /** 已鉴权连接的入站空闲上限：客户端心跳 20s，60s 无任何入站帧视为半开连接 (与 Netty IdleStateHandler 60s 对齐) */
    public static final long IDLE_TIMEOUT_MS = 60_000L;

    static final String ATTR_CONNECTED_AT = "IM_SPRING_WS_CONNECTED_AT";
    static final String ATTR_LAST_ACTIVE_AT = "IM_SPRING_WS_LAST_ACTIVE_AT";

    /** 本节点全部 Spring WS 连接 (含未鉴权)，供空闲清扫使用 */
    private final ConcurrentHashMap<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        long now = System.currentTimeMillis();
        session.getAttributes().put(ATTR_CONNECTED_AT, now);
        session.getAttributes().put(ATTR_LAST_ACTIVE_AT, now);
        if (session.getId() != null) {
            sessions.put(session.getId(), session);
        }
        log.info("Spring WebSocket 客户端建立连接: sessionId={}, remoteAddress={}",
                session.getId(), session.getRemoteAddress());
    }

    @Scheduled(fixedDelay = 10_000L)
    public void sweepIdleSessions() {
        sweepIdleSessions(System.currentTimeMillis());
    }

    /**
     * 清扫空闲连接：建连超过 {@link #AUTH_TIMEOUT_MS} 仍未鉴权，或已鉴权但超过 {@link #IDLE_TIMEOUT_MS} 无入站帧。
     * Spring WS 没有 Netty 的 IdleStateHandler；不清扫的话半开连接会一直被当作在线，离线推送永远不触发。
     *
     * @return 本次关闭的连接数
     */
    public int sweepIdleSessions(long now) {
        int closed = 0;
        for (WebSocketSession session : sessions.values()) {
            Map<String, Object> attrs = session.getAttributes();
            boolean authed = StringUtil.isNotEmpty((String) attrs.get(SessionManager.SPRING_WS_USER_ID));
            long connectedAt = attrs.get(ATTR_CONNECTED_AT) instanceof Long ? (Long) attrs.get(ATTR_CONNECTED_AT) : now;
            long lastActiveAt = attrs.get(ATTR_LAST_ACTIVE_AT) instanceof Long ? (Long) attrs.get(ATTR_LAST_ACTIVE_AT) : connectedAt;

            boolean expired = authed ? (now - lastActiveAt >= IDLE_TIMEOUT_MS) : (now - connectedAt >= AUTH_TIMEOUT_MS);
            if (!session.isOpen() || expired) {
                log.info("Spring WS 清扫空闲连接: sessionId={}, authed={}, open={}", session.getId(), authed, session.isOpen());
                closeAndUnbind(session, authed ? CloseStatus.SESSION_NOT_RELIABLE : CloseStatus.POLICY_VIOLATION);
                closed++;
            }
        }
        return closed;
    }

    /**
     * 先摘除注册并解绑在线状态，再关闭底层连接：半开连接上的 close 可能阻塞/抛错，不能让它影响状态清理。
     * 容器随后回调 afterConnectionClosed 时的二次 unbind 是幂等的。
     */
    private void closeAndUnbind(WebSocketSession session, CloseStatus status) {
        if (session.getId() != null) {
            sessions.remove(session.getId());
        }
        sessionManager.unbindSpringSession(session);
        try {
            if (session.isOpen()) {
                session.close(status);
            }
        } catch (Exception e) {
            log.warn("Spring WS 关闭空闲连接异常: sessionId={}, err={}", session.getId(), e.getMessage());
        }
    }

    int registeredSessionCount() {
        return sessions.size();
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        session.getAttributes().put(ATTR_LAST_ACTIVE_AT, System.currentTimeMillis());
        String text = message.getPayload();
        if (StringUtil.isEmpty(text)) {
            return;
        }

        try {
            JSONObject packet = JSONObject.parseObject(text);
            if (packet == null) {
                return;
            }

            Integer cmd = packet.getInteger("cmd");
            String seq = packet.getString("seq");
            if (seq == null) {
                seq = "";
            }
            JSONObject data = packet.getJSONObject("data");
            if (data == null) {
                data = new JSONObject();
            }

            if (cmd == null) {
                return;
            }

            switch (cmd) {
                case IMCommand.AUTH:
                    handleAuth(session, seq, data);
                    break;
                case IMCommand.HEARTBEAT:
                    handleHeartbeat(session, seq);
                    break;
                case IMCommand.MSG_SEND:
                    handleMsgSend(session, seq, data);
                    break;
                case IMCommand.MSG_PUSH_ACK:
                    handleMsgPushAck(session, seq, data);
                    break;
                case IMCommand.MSG_READ:
                    handleMsgRead(session, seq, data);
                    break;
                case IMCommand.MSG_REVOKE:
                    handleMsgRevoke(session, seq, data);
                    break;
                case IMCommand.SYNC_PULL:
                    handleSyncPull(session, seq, data);
                    break;
                default:
                    log.warn("Spring WS 收到未知命令字: {}", cmd);
                    break;
            }
        } catch (Exception e) {
            log.error("Spring WS 解析消息异常: {}", e.getMessage());
        }
    }

    private void handleAuth(WebSocketSession session, String seq, JSONObject data) throws IOException {
        String userId = data.getString("userId");
        String token = data.getString("token");
        String deviceToken = data.getString("deviceToken");
        String devicePlatform = data.getString("devicePlatform");
        String pushChannel = data.getString("pushChannel");

        // 同一连接允许重复 AUTH (重新绑定 deviceToken)，但不允许中途换账号：否则旧账号的路由仍指向本连接
        String boundUserId = (String) session.getAttributes().get(SessionManager.SPRING_WS_USER_ID);
        if (StringUtil.isNotEmpty(boundUserId) && !boundUserId.equals(userId)) {
            log.warn("Spring WS 连接已绑定用户 [{}]，拒绝切换为 [{}]", boundUserId, userId);
            sendToSession(session, IMPacket.fail(IMCommand.AUTH_ACK, seq, 1004, "连接已绑定其他账号，请重新建立连接"));
            session.close();
            return;
        }

        boolean valid = imService.verifyToken(userId, token);
        if (valid) {
            sessionManager.bindSpringSession(userId, session, deviceToken, devicePlatform, pushChannel);

            Map<String, Object> ackData = new HashMap<>();
            ackData.put("userId", userId);
            ackData.put("apnsEnvironment", imService.apnsEnvironmentFor(userId, deviceToken));
            IMPacket<Map<String, Object>> ack = IMPacket.success(IMCommand.AUTH_ACK, seq, ackData);
            sendToSession(session, ack);
            log.info("Spring WS 用户 [{}] 鉴权绑定成功", userId);
        } else {
            log.warn("Spring WS 用户 [{}] 鉴权失败，即将关闭连接", userId);
            IMPacket<Object> ack = IMPacket.fail(IMCommand.AUTH_ACK, seq, 1004, "Token 校验失败 (AUTH_FAIL)");
            sendToSession(session, ack);
            session.close();
        }
    }

    private void handleHeartbeat(WebSocketSession session, String seq) throws IOException {
        sessionManager.touchActive((String) session.getAttributes().get(SessionManager.SPRING_WS_USER_ID));
        IMPacket<Map<String, Object>> ack = IMPacket.success(IMCommand.HEARTBEAT_ACK, seq, Collections.emptyMap());
        sendToSession(session, ack);
    }

    private void handleMsgSend(WebSocketSession session, String seq, JSONObject data) throws IOException {
        String userId = (String) session.getAttributes().get(SessionManager.SPRING_WS_USER_ID);
        if (StringUtil.isEmpty(userId)) {
            IMPacket<Object> ack = IMPacket.fail(IMCommand.MSG_SEND_ACK, seq, 401, "尚未鉴权");
            sendToSession(session, ack);
            return;
        }

        ImMsgSendDto sendDto = data.toJavaObject(ImMsgSendDto.class);
        if (sendDto == null) {
            sendDto = new ImMsgSendDto();
        }
        sendDto.setSenderId(userId);

        // 统一走完整的 processSpringWsMessage 流程 (包含媒体字段、黑名单、幂等、自聊保护)
        imService.processSpringWsMessage(session, seq, sendDto);
    }

    private void handleMsgPushAck(WebSocketSession session, String seq, JSONObject data) {
        String receiverId = (String) session.getAttributes().get(SessionManager.SPRING_WS_USER_ID);
        if (StringUtil.isNotEmpty(receiverId)) {
            imService.acknowledgePush(receiverId, data.getString("msgId"));
        }
    }

    private void handleMsgRead(WebSocketSession session, String seq, JSONObject data) throws IOException {
        String userId = (String) session.getAttributes().get(SessionManager.SPRING_WS_USER_ID);
        if (StringUtil.isEmpty(userId)) {
            sendToSession(session, IMPacket.fail(IMCommand.MSG_READ_ACK, seq, 401, "尚未鉴权"));
            return;
        }

        ImMsgReadDto readDto = data.toJavaObject(ImMsgReadDto.class);
        if (readDto == null) {
            IMPacket<Object> ack = IMPacket.fail(IMCommand.MSG_READ_ACK, seq, 400, "参数非法");
            sendToSession(session, ack);
            return;
        }

        ImMsgReadResultVO result = imService.markRead(userId, readDto);
        if (result.isSuccess()) {
            Map<String, Object> ackData = new HashMap<>();
            ackData.put("conversationId", result.getConversationId());
            ackData.put("peerUserId", result.getPeerUserId());
            ackData.put("readerId", result.getReaderId());
            ackData.put("readSeq", result.getReadSeq());
            IMPacket<Map<String, Object>> ack = IMPacket.success(IMCommand.MSG_READ_ACK, seq, ackData);
            sendToSession(session, ack);
        } else {
            IMPacket<Object> ack = IMPacket.fail(IMCommand.MSG_READ_ACK, seq, result.getCode(), result.getMsg());
            sendToSession(session, ack);
        }
    }

    private void handleMsgRevoke(WebSocketSession session, String seq, JSONObject data) throws IOException {
        String userId = (String) session.getAttributes().get(SessionManager.SPRING_WS_USER_ID);
        if (StringUtil.isEmpty(userId)) {
            sendToSession(session, IMPacket.fail(IMCommand.MSG_REVOKE_ACK, seq, 401, "尚未鉴权"));
            return;
        }

        ImRevokeDto revokeDto = data != null ? data.toJavaObject(ImRevokeDto.class) : null;
        if (revokeDto != null) {
            boolean ok = imService.revokeMessage(userId, revokeDto);
            if (ok) {
                IMPacket<Map<String, Object>> ack = IMPacket.success(IMCommand.MSG_REVOKE_ACK, seq, Collections.emptyMap());
                sendToSession(session, ack);
            } else {
                IMPacket<Object> ack = IMPacket.fail(IMCommand.MSG_REVOKE_ACK, seq, 400, "撤回失败或已超过2分钟限制");
                sendToSession(session, ack);
            }
        }
    }

    private void handleSyncPull(WebSocketSession session, String seq, JSONObject data) throws IOException {
        String userId = (String) session.getAttributes().get(SessionManager.SPRING_WS_USER_ID);
        if (StringUtil.isEmpty(userId)) {
            IMPacket<Object> ack = IMPacket.fail(IMCommand.SYNC_PULL_ACK, seq, 401, "尚未鉴权");
            sendToSession(session, ack);
            return;
        }

        ImSyncPullDto pullDto = data.toJavaObject(ImSyncPullDto.class);
        if (pullDto == null) {
            pullDto = new ImSyncPullDto();
        }

        ImSyncPullVO syncResult = imService.syncPull(userId, pullDto);
        IMPacket<ImSyncPullVO> ack = IMPacket.success(IMCommand.SYNC_PULL_ACK, seq, syncResult);
        sendToSession(session, ack);
    }

    private void sendToSession(WebSocketSession session, IMPacket<?> packet) throws IOException {
        if (session != null && session.isOpen()) {
            synchronized (session) {
                session.sendMessage(new TextMessage(JSONObject.toJSONString(packet)));
            }
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        if (session.getId() != null) {
            sessions.remove(session.getId());
        }
        sessionManager.unbindSpringSession(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("Spring WS 传输异常: sessionId={}, error={}", session.getId(), exception.getMessage());
    }
}
