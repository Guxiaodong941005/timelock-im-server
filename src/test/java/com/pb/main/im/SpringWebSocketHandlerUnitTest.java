package com.pb.main.im;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.im.constant.IMCommand;
import com.pb.main.im.service.IMService;
import com.pb.main.im.session.SessionManager;
import com.pb.main.im.ws.SpringWebSocketHandler;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spring WS (8091 /server/im-ws) 空闲治理、未鉴权应答、重复鉴权与心跳续活
 */
@RunWith(MockitoJUnitRunner.class)
public class SpringWebSocketHandlerUnitTest {

    @InjectMocks
    private SpringWebSocketHandler handler;

    @Mock
    private IMService imService;

    @Mock
    private SessionManager sessionManager;

    private WebSocketSession newSession(String id) {
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attrs = new ConcurrentHashMap<>();
        lenient().when(session.getId()).thenReturn(id);
        lenient().when(session.getAttributes()).thenReturn(attrs);
        lenient().when(session.isOpen()).thenReturn(true);
        return session;
    }

    private static TextMessage frame(int cmd, String seq, JSONObject data) {
        JSONObject packet = new JSONObject();
        packet.put("cmd", cmd);
        packet.put("seq", seq);
        packet.put("data", data == null ? new JSONObject() : data);
        return new TextMessage(packet.toJSONString());
    }

    private static JSONObject lastSent(WebSocketSession session) throws Exception {
        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session).sendMessage(captor.capture());
        return JSONObject.parseObject(captor.getValue().getPayload());
    }

    private int countRegistered() {
        return (Integer) org.springframework.test.util.ReflectionTestUtils.invokeMethod(handler, "registeredSessionCount");
    }

    @Test
    public void testSweep_ClosesUnauthedConnectionAfterAuthTimeout() throws Exception {
        WebSocketSession session = newSession("s-unauth");
        handler.afterConnectionEstablished(session);
        long now = System.currentTimeMillis();

        // 未到时限：保留
        Assert.assertEquals(0, handler.sweepIdleSessions(now + SpringWebSocketHandler.AUTH_TIMEOUT_MS - 2_000L));
        verify(session, never()).close(any(CloseStatus.class));

        // 超过 15s 仍未鉴权：关闭并解绑
        Assert.assertEquals(1, handler.sweepIdleSessions(now + SpringWebSocketHandler.AUTH_TIMEOUT_MS + 1_000L));
        verify(session).close(CloseStatus.POLICY_VIOLATION);
        verify(sessionManager).unbindSpringSession(session);
        Assert.assertEquals(0, countRegistered());
    }

    @Test
    public void testSweep_ClosesAuthedConnectionIdleFor60s() throws Exception {
        WebSocketSession session = newSession("s-idle");
        handler.afterConnectionEstablished(session);
        session.getAttributes().put(SessionManager.SPRING_WS_USER_ID, "user1001");
        long now = System.currentTimeMillis();

        // 已鉴权连接不受 15s 鉴权时限约束
        Assert.assertEquals(0, handler.sweepIdleSessions(now + SpringWebSocketHandler.AUTH_TIMEOUT_MS + 5_000L));

        Assert.assertEquals(1, handler.sweepIdleSessions(now + SpringWebSocketHandler.IDLE_TIMEOUT_MS + 1_000L));
        verify(session).close(CloseStatus.SESSION_NOT_RELIABLE);
        verify(sessionManager).unbindSpringSession(session);
        Assert.assertEquals(0, countRegistered());
    }

    @Test
    public void testSweep_InboundFrameRefreshesActivity() throws Exception {
        WebSocketSession session = newSession("s-alive");
        handler.afterConnectionEstablished(session);
        session.getAttributes().put(SessionManager.SPRING_WS_USER_ID, "user1001");
        // 把建连/活跃时间拨回 2 分钟前，再收到一帧心跳
        long old = System.currentTimeMillis() - 120_000L;
        session.getAttributes().put("IM_SPRING_WS_CONNECTED_AT", old);
        session.getAttributes().put("IM_SPRING_WS_LAST_ACTIVE_AT", old);

        handler.handleMessage(session, frame(IMCommand.HEARTBEAT, "hb-1", null));

        Assert.assertEquals(0, handler.sweepIdleSessions(System.currentTimeMillis()));
        verify(session, never()).close(any(CloseStatus.class));
        Assert.assertEquals(1, countRegistered());
        verify(sessionManager).touchActive("user1001");
        Assert.assertEquals(IMCommand.HEARTBEAT_ACK, lastSent(session).getIntValue("cmd"));
    }

    @Test
    public void testSweep_StateCleanedEvenWhenCloseThrows() throws Exception {
        WebSocketSession session = newSession("s-broken");
        handler.afterConnectionEstablished(session);
        session.getAttributes().put(SessionManager.SPRING_WS_USER_ID, "user1001");
        doThrow(new java.io.IOException("broken pipe")).when(session).close(any(CloseStatus.class));

        Assert.assertEquals(1, handler.sweepIdleSessions(System.currentTimeMillis() + SpringWebSocketHandler.IDLE_TIMEOUT_MS + 1_000L));
        verify(sessionManager).unbindSpringSession(session);
        Assert.assertEquals(0, countRegistered());
    }

    @Test
    public void testConnectionClosed_RemovesFromRegistryAndUnbinds() throws Exception {
        WebSocketSession session = newSession("s-closed");
        handler.afterConnectionEstablished(session);
        Assert.assertEquals(1, countRegistered());

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
        Assert.assertEquals(0, countRegistered());
        verify(sessionManager).unbindSpringSession(session);
    }

    @Test
    public void testUnauthedMsgRead_Returns401Ack() throws Exception {
        WebSocketSession session = newSession("s-read");
        JSONObject data = new JSONObject();
        data.put("peerUserId", "user1002");
        data.put("readSeq", 3);

        handler.handleMessage(session, frame(IMCommand.MSG_READ, "seq-read", data));

        JSONObject ack = lastSent(session);
        Assert.assertEquals(IMCommand.MSG_READ_ACK, ack.getIntValue("cmd"));
        Assert.assertEquals("seq-read", ack.getString("seq"));
        Assert.assertEquals(401, ack.getIntValue("code"));
        verify(imService, never()).markRead(anyString(), any());
    }

    @Test
    public void testUnauthedMsgRevoke_Returns401Ack() throws Exception {
        WebSocketSession session = newSession("s-revoke");
        JSONObject data = new JSONObject();
        data.put("msgId", "m1");

        handler.handleMessage(session, frame(IMCommand.MSG_REVOKE, "seq-revoke", data));

        JSONObject ack = lastSent(session);
        Assert.assertEquals(IMCommand.MSG_REVOKE_ACK, ack.getIntValue("cmd"));
        Assert.assertEquals("seq-revoke", ack.getString("seq"));
        Assert.assertEquals(401, ack.getIntValue("code"));
        verify(imService, never()).revokeMessage(anyString(), any());
    }

    @Test
    public void testReAuthSameUser_RebindsWithNewDeviceToken() throws Exception {
        WebSocketSession session = newSession("s-reauth");
        session.getAttributes().put(SessionManager.SPRING_WS_USER_ID, "user1001");
        when(imService.verifyToken("user1001", "jwt")).thenReturn(true);
        JSONObject data = new JSONObject();
        data.put("userId", "user1001");
        data.put("token", "jwt");
        data.put("deviceToken", "tokenLate");
        when(imService.apnsEnvironmentFor("user1001", "tokenLate")).thenReturn("sandbox");

        handler.handleMessage(session, frame(IMCommand.AUTH, "seq-auth", data));

        verify(sessionManager).bindSpringSession("user1001", session, "tokenLate", null, null);
        JSONObject ack = lastSent(session);
        Assert.assertEquals(IMCommand.AUTH_ACK, ack.getIntValue("cmd"));
        Assert.assertEquals("sandbox", ack.getJSONObject("data").getString("apnsEnvironment"));
        Assert.assertEquals(0, ack.getIntValue("code"));
        verify(session, never()).close();
    }

    @Test
    public void testAuthWithAndroidPushChannelPassedToBinding() throws Exception {
        WebSocketSession session = newSession("s-android");
        when(imService.verifyToken("user1001", "jwt")).thenReturn(true);
        JSONObject data = new JSONObject();
        data.put("userId", "user1001");
        data.put("token", "jwt");
        data.put("deviceToken", "huawei-reg-token");
        data.put("devicePlatform", "android");
        data.put("pushChannel", "huawei");

        handler.handleMessage(session, frame(IMCommand.AUTH, "seq-auth", data));

        verify(sessionManager).bindSpringSession("user1001", session, "huawei-reg-token", "android", "huawei");
        Assert.assertEquals(0, lastSent(session).getIntValue("code"));
        verify(session, never()).close();
    }

    @Test
    public void pushAckUsesAuthenticatedReceiverOnly() throws Exception {
        WebSocketSession session = newSession("s-ack");
        JSONObject data = new JSONObject();
        data.put("receiverId", "another");
        data.put("msgId", "m1");
        handler.handleMessage(session, frame(IMCommand.MSG_PUSH_ACK, "0", data));
        verify(imService, never()).acknowledgePush(any(), any());

        session.getAttributes().put(SessionManager.SPRING_WS_USER_ID, "recipient");
        handler.handleMessage(session, frame(IMCommand.MSG_PUSH_ACK, "0", data));
        verify(imService).acknowledgePush("recipient", "m1");
        verify(imService, never()).acknowledgePush("another", "m1");
    }

    @Test
    public void testReAuthDifferentUser_RejectedAndClosed() throws Exception {
        WebSocketSession session = newSession("s-switch");
        session.getAttributes().put(SessionManager.SPRING_WS_USER_ID, "user1001");
        JSONObject data = new JSONObject();
        data.put("userId", "user2002");
        data.put("token", "jwt2");

        handler.handleMessage(session, frame(IMCommand.AUTH, "seq-auth2", data));

        verify(sessionManager, never()).bindSpringSession(anyString(), any(), any(), any(), any());
        verify(imService, never()).verifyToken(anyString(), anyString());
        Assert.assertEquals(1004, lastSent(session).getIntValue("code"));
        verify(session).close();
    }
}
