package com.pb.main.im;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.im.constant.IMCommand;
import com.pb.main.im.protocol.IMPacket;
import com.pb.main.im.protocol.ImRouteMessage;
import com.pb.main.im.session.SessionManager;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.util.Attribute;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.HashMap;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class SessionManagerUnitTest {

    @InjectMocks
    private SessionManager sessionManager;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private HashOperations<String, Object, Object> hashOperations;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Before
    public void setUp() {
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    private WebSocketSession openSpringSession(String id) {
        WebSocketSession ws = mock(WebSocketSession.class);
        lenient().when(ws.getId()).thenReturn(id);
        Map<String, Object> attrs = new HashMap<>();
        when(ws.getAttributes()).thenReturn(attrs);
        lenient().when(ws.isOpen()).thenReturn(true);
        return ws;
    }

    @Test
    public void testSingleLogin_KickOldNettyOnNewNettyLogin() {
        Channel ch1 = mock(Channel.class);
        Attribute<String> attr1 = mock(Attribute.class);
        when(ch1.attr(SessionManager.USER_ID_KEY)).thenReturn(attr1);
        Attribute<String> ownerAttr1 = mock(Attribute.class);
        when(ch1.attr(SessionManager.SESSION_OWNER_KEY)).thenReturn(ownerAttr1);
        when(ch1.isActive()).thenReturn(true);
        ChannelFuture future1 = mock(ChannelFuture.class);
        when(ch1.writeAndFlush(any(TextWebSocketFrame.class))).thenReturn(future1);

        Channel ch2 = mock(Channel.class);
        Attribute<String> attr2 = mock(Attribute.class);
        when(ch2.attr(SessionManager.USER_ID_KEY)).thenReturn(attr2);
        Attribute<String> ownerAttr2 = mock(Attribute.class);
        when(ch2.attr(SessionManager.SESSION_OWNER_KEY)).thenReturn(ownerAttr2);
        when(ch2.isActive()).thenReturn(true);

        // First device binds
        sessionManager.bindNettySession("user1001", ch1, "deviceToken1");
        Assert.assertTrue(sessionManager.hasLocalConnection("user1001"));
        Assert.assertEquals(ch1, sessionManager.getLocalChannel("user1001"));

        // Second device binds with same userId
        sessionManager.bindNettySession("user1001", ch2, "deviceToken2");

        // ch1 must be kicked with AUTH_KICK and closed listener added
        ArgumentCaptor<TextWebSocketFrame> frameCaptor = ArgumentCaptor.forClass(TextWebSocketFrame.class);
        verify(ch1, times(1)).writeAndFlush(frameCaptor.capture());
        verify(future1, times(1)).addListener(ChannelFutureListener.CLOSE);

        String frameText = frameCaptor.getValue().text();
        Assert.assertTrue(frameText.contains("\"cmd\":1005") || frameText.contains("\"cmd\": 1005"));
        Assert.assertTrue(frameText.contains("账号已在其他设备登录"));

        // Currently only ch2 remains active in map
        Assert.assertEquals(ch2, sessionManager.getLocalChannel("user1001"));
    }

    @Test
    public void testSingleLogin_KickOldNettyOnNewSpringLogin() {
        Channel ch1 = mock(Channel.class);
        Attribute<String> attr1 = mock(Attribute.class);
        when(ch1.attr(SessionManager.USER_ID_KEY)).thenReturn(attr1);
        Attribute<String> ownerAttr1 = mock(Attribute.class);
        when(ch1.attr(SessionManager.SESSION_OWNER_KEY)).thenReturn(ownerAttr1);
        when(ch1.isActive()).thenReturn(true);
        ChannelFuture future1 = mock(ChannelFuture.class);
        when(ch1.writeAndFlush(any(TextWebSocketFrame.class))).thenReturn(future1);

        WebSocketSession ws1 = mock(WebSocketSession.class);
        Map<String, Object> ws1Attrs = new HashMap<>();
        when(ws1.getAttributes()).thenReturn(ws1Attrs);
        when(ws1.isOpen()).thenReturn(true);

        // Netty connects first
        sessionManager.bindNettySession("user1001", ch1, "deviceToken1");
        Assert.assertTrue(sessionManager.hasLocalConnection("user1001"));

        // Spring WS connects with same userId
        sessionManager.bindSpringSession("user1001", ws1, "deviceToken2");

        // ch1 must be kicked
        verify(ch1, times(1)).writeAndFlush(any(TextWebSocketFrame.class));
        verify(future1, times(1)).addListener(ChannelFutureListener.CLOSE);

        // Netty channel removed, Spring session is active
        Assert.assertNull(sessionManager.getLocalChannel("user1001"));
        Assert.assertTrue(sessionManager.hasLocalConnection("user1001"));
    }

    @Test
    public void testSingleLogin_KickOldSpringOnNewNettyLogin() throws IOException {
        WebSocketSession ws1 = mock(WebSocketSession.class);
        when(ws1.getId()).thenReturn("ws-session-001");
        Map<String, Object> ws1Attrs = new HashMap<>();
        when(ws1.getAttributes()).thenReturn(ws1Attrs);
        when(ws1.isOpen()).thenReturn(true);

        Channel ch1 = mock(Channel.class);
        Attribute<String> attr1 = mock(Attribute.class);
        when(ch1.attr(SessionManager.USER_ID_KEY)).thenReturn(attr1);
        Attribute<String> ownerAttr1 = mock(Attribute.class);
        when(ch1.attr(SessionManager.SESSION_OWNER_KEY)).thenReturn(ownerAttr1);
        when(ch1.isActive()).thenReturn(true);

        // Spring WS connects first
        sessionManager.bindSpringSession("user1001", ws1, "deviceToken1");

        // Netty connects with same userId
        sessionManager.bindNettySession("user1001", ch1, "deviceToken2");

        // ws1 must receive AUTH_KICK and be closed
        ArgumentCaptor<TextMessage> msgCaptor = ArgumentCaptor.forClass(TextMessage.class);
        verify(ws1, times(1)).sendMessage(msgCaptor.capture());
        verify(ws1, times(1)).close();

        String payload = msgCaptor.getValue().getPayload();
        Assert.assertTrue(payload.contains("\"cmd\":1005") || payload.contains("\"cmd\": 1005"));
        Assert.assertTrue(payload.contains("账号已在其他设备登录"));

        Assert.assertEquals(ch1, sessionManager.getLocalChannel("user1001"));
    }

    @Test
    public void testRouteMessage_ClusterKick() {
        Channel ch1 = mock(Channel.class);
        Attribute<String> attr1 = mock(Attribute.class);
        when(ch1.attr(SessionManager.USER_ID_KEY)).thenReturn(attr1);
        Attribute<String> ownerAttr1 = mock(Attribute.class);
        when(ch1.attr(SessionManager.SESSION_OWNER_KEY)).thenReturn(ownerAttr1);
        when(ch1.isActive()).thenReturn(true);
        ChannelFuture future1 = mock(ChannelFuture.class);
        when(ch1.writeAndFlush(any(TextWebSocketFrame.class))).thenReturn(future1);

        sessionManager.bindNettySession("user1001", ch1, null);
        Assert.assertTrue(sessionManager.hasLocalConnection("user1001"));

        // Receive AUTH_KICK route message from another node
        IMPacket<Object> kickPacket = IMPacket.fail(IMCommand.AUTH_KICK, "0", 401, "账号已在其他设备登录");
        ImRouteMessage routeMsg = ImRouteMessage.builder()
                .targetUserId("user1001")
                .packet(kickPacket)
                .nodeInstanceId("other-node-uuid")
                .build();

        sessionManager.onRouteMessage(JSONObject.toJSONString(routeMsg));

        // Local ch1 must be kicked
        verify(ch1, times(1)).writeAndFlush(any(TextWebSocketFrame.class));
        verify(future1, times(1)).addListener(ChannelFutureListener.CLOSE);
        Assert.assertFalse(sessionManager.hasLocalConnection("user1001"));
    }

    @Test
    public void testOldConnectionCloseOnlyMarksOfflineWhenRedisOwnerMatches() {
        Channel oldChannel = mock(Channel.class);
        Attribute<String> userAttr = mock(Attribute.class);
        Attribute<String> ownerAttr = mock(Attribute.class);
        when(oldChannel.attr(SessionManager.USER_ID_KEY)).thenReturn(userAttr);
        when(oldChannel.attr(SessionManager.SESSION_OWNER_KEY)).thenReturn(ownerAttr);
        when(oldChannel.isActive()).thenReturn(true);
        ChannelFuture future = mock(ChannelFuture.class);
        when(oldChannel.writeAndFlush(any(TextWebSocketFrame.class))).thenReturn(future);

        sessionManager.bindNettySession("user1001", oldChannel, "device-token");
        ArgumentCaptor<String> ownerCaptor = ArgumentCaptor.forClass(String.class);
        verify(ownerAttr).set(ownerCaptor.capture());
        String oldOwner = ownerCaptor.getValue();
        Assert.assertTrue(oldOwner.contains(":"));

        when(userAttr.get()).thenReturn("user1001");
        when(ownerAttr.get()).thenReturn(oldOwner);
        ImRouteMessage kick = ImRouteMessage.builder()
                .targetUserId("user1001")
                .packet(IMPacket.fail(IMCommand.AUTH_KICK, "0", 401, "账号已在其他设备登录"))
                .nodeInstanceId("new-owner-node")
                .build();
        sessionManager.onRouteMessage(JSONObject.toJSONString(kick));
        sessionManager.unbindNettySession(oldChannel);

        ArgumentCaptor<DefaultRedisScript> scriptCaptor = ArgumentCaptor.forClass(DefaultRedisScript.class);
        verify(stringRedisTemplate).execute(scriptCaptor.capture(),
                eq(Arrays.asList("im:user:session:user1001")), eq(oldOwner), eq(String.valueOf(TimeUnit.DAYS.toSeconds(SessionManager.SESSION_TTL_DAYS))));
        Assert.assertTrue(scriptCaptor.getValue().getScriptAsString().contains("sessionOwner"));
        Assert.assertTrue(scriptCaptor.getValue().getScriptAsString().contains("ARGV[1]"));
    }

    @Test
    public void testStaleClusterKickDoesNotCloseNewerSession() throws IOException {
        WebSocketSession currentSession = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        when(currentSession.getAttributes()).thenReturn(attributes);
        when(currentSession.getId()).thenReturn("current-session");
        when(currentSession.isOpen()).thenReturn(true);
        sessionManager.bindSpringSession("user1001", currentSession, null);

        when(hashOperations.get("im:user:session:user1001", "sessionOwner"))
                .thenReturn("new-owner");
        ImRouteMessage staleKick = ImRouteMessage.builder()
                .targetUserId("user1001")
                .packet(IMPacket.fail(IMCommand.AUTH_KICK, "0", 401, "账号已在其他设备登录"))
                .nodeInstanceId("old-node")
                .sessionOwner("old-owner")
                .build();

        sessionManager.onRouteMessage(JSONObject.toJSONString(staleKick));

        verify(currentSession, never()).sendMessage(any(TextMessage.class));
        verify(currentSession, never()).close();
        Assert.assertTrue(sessionManager.hasLocalConnection("user1001"));
    }

    // ===================== 上线修复补充用例 =====================

    @Test
    public void testReAuthOnSameSpringSession_RebindsWithoutKickingItself() throws IOException {
        WebSocketSession ws = openSpringSession("ws-same");

        sessionManager.bindSpringSession("user1001", ws, null);
        // APNs token 晚于首次鉴权到达：同一连接再次 AUTH
        sessionManager.bindSpringSession("user1001", ws, "tokenLate");

        verify(ws, never()).sendMessage(any(TextMessage.class));
        verify(ws, never()).close();
        Assert.assertTrue(sessionManager.hasLocalConnection("user1001"));
        Assert.assertNotEquals(Boolean.TRUE, ws.getAttributes().get(SessionManager.SPRING_WS_KICKED));
        verify(hashOperations).put("im:user:session:user1001", "deviceToken", "tokenLate");
    }

    @Test
    public void testReAuthOnSameNettyChannel_RebindsWithoutKickingItself() {
        Channel ch = mock(Channel.class);
        Attribute<String> userAttr = mock(Attribute.class);
        Attribute<String> ownerAttr = mock(Attribute.class);
        when(ch.attr(SessionManager.USER_ID_KEY)).thenReturn(userAttr);
        when(ch.attr(SessionManager.SESSION_OWNER_KEY)).thenReturn(ownerAttr);
        when(ch.isActive()).thenReturn(true);

        sessionManager.bindNettySession("user1001", ch, null);
        sessionManager.bindNettySession("user1001", ch, "tokenLate");

        verify(ch, never()).writeAndFlush(any());
        Assert.assertEquals(ch, sessionManager.getLocalChannel("user1001"));
        verify(hashOperations).put("im:user:session:user1001", "deviceToken", "tokenLate");
    }

    @Test
    public void testBindWithoutDeviceToken_RemovesStaleToken() {
        when(hashOperations.get("im:user:session:user1001", "deviceToken")).thenReturn("oldToken");
        when(valueOperations.get("im:device:token:oldToken")).thenReturn("user1001");
        WebSocketSession ws = openSpringSession("ws-1");

        sessionManager.bindSpringSession("user1001", ws, "  ");

        verify(hashOperations).delete("im:user:session:user1001", "deviceToken");
        verify(stringRedisTemplate).delete("im:device:token:oldToken");
        verify(hashOperations, never()).put(eq("im:user:session:user1001"), eq("deviceToken"), any());
    }

    @Test
    public void testDeviceTokenTakenOverByAnotherUser_ClearsPreviousOwner() {
        // 同一台设备：user1001 登出不彻底/切换账号后 user2002 登录并带上同一个 token
        when(valueOperations.get("im:device:token:sharedToken")).thenReturn("user1001");
        when(hashOperations.get("im:user:session:user1001", "deviceToken")).thenReturn("sharedToken");
        WebSocketSession ws = openSpringSession("ws-2");

        sessionManager.bindSpringSession("user2002", ws, "sharedToken");

        verify(hashOperations).delete("im:user:session:user1001", "deviceToken");
        verify(valueOperations).set("im:device:token:sharedToken", "user2002", SessionManager.SESSION_TTL_DAYS, TimeUnit.DAYS);
        verify(hashOperations).put("im:user:session:user2002", "deviceToken", "sharedToken");
    }

    @Test
    public void testDeviceTokenReverseMappingStale_DoesNotClearPreviousOwnersNewToken() {
        // 反向映射指向 user1001，但 user1001 已换成别的 token：不能误删
        when(valueOperations.get("im:device:token:sharedToken")).thenReturn("user1001");
        when(hashOperations.get("im:user:session:user1001", "deviceToken")).thenReturn("anotherToken");
        WebSocketSession ws = openSpringSession("ws-3");

        sessionManager.bindSpringSession("user2002", ws, "sharedToken");

        verify(hashOperations, never()).delete("im:user:session:user1001", "deviceToken");
        verify(valueOperations).set("im:device:token:sharedToken", "user2002", SessionManager.SESSION_TTL_DAYS, TimeUnit.DAYS);
    }

    @Test
    public void testClearDeviceToken_RemovesTokenAndOwnedReverseMapping() {
        when(hashOperations.get("im:user:session:user1001", "deviceToken")).thenReturn("tok");
        when(valueOperations.get("im:device:token:tok")).thenReturn("user1001");

        sessionManager.clearDeviceToken("user1001");

        verify(hashOperations).delete("im:user:session:user1001", "deviceToken");
        verify(stringRedisTemplate).delete("im:device:token:tok");
    }

    @Test
    public void testClearDeviceToken_KeepsReverseMappingOwnedByOthers() {
        when(hashOperations.get("im:user:session:user1001", "deviceToken")).thenReturn("tok");
        when(valueOperations.get("im:device:token:tok")).thenReturn("user2002");

        sessionManager.clearDeviceToken("user1001");

        verify(hashOperations).delete("im:user:session:user1001", "deviceToken");
        verify(stringRedisTemplate, never()).delete("im:device:token:tok");
    }

    @Test
    public void testIsUserOnline_RedisFlagRequiresFreshActiveAt() {
        String key = "im:user:session:remoteUser";
        when(hashOperations.get(key, "online")).thenReturn("1");

        when(hashOperations.get(key, "activeAt")).thenReturn(String.valueOf(System.currentTimeMillis() - 5_000L));
        Assert.assertTrue(sessionManager.isUserOnline("remoteUser"));

        // 节点异常退出后的残留 online=1：活跃时间已过期
        when(hashOperations.get(key, "activeAt"))
                .thenReturn(String.valueOf(System.currentTimeMillis() - SessionManager.ONLINE_ACTIVE_WINDOW_MS - 1_000L));
        Assert.assertFalse(sessionManager.isUserOnline("remoteUser"));

        when(hashOperations.get(key, "activeAt")).thenReturn(null);
        Assert.assertFalse(sessionManager.isUserOnline("remoteUser"));
    }

    @Test
    public void testIsUserOnline_OfflineFlagIgnoresActiveAt() {
        when(hashOperations.get("im:user:session:remoteUser", "online")).thenReturn("0");
        Assert.assertFalse(sessionManager.isUserOnline("remoteUser"));
        verify(hashOperations, never()).get("im:user:session:remoteUser", "activeAt");
    }

    @Test
    public void testIsUserOnline_LocalConnectionWinsWithoutRedis() {
        WebSocketSession ws = openSpringSession("ws-local");
        sessionManager.bindSpringSession("user1001", ws, null);
        Assert.assertTrue(sessionManager.isUserOnline("user1001"));
        verify(hashOperations, never()).get("im:user:session:user1001", "online");
    }

    @Test
    public void testBindWritesActiveAt() {
        WebSocketSession ws = openSpringSession("ws-active");
        sessionManager.bindSpringSession("user1001", ws, null);

        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(hashOperations).putAll(eq("im:user:session:user1001"), captor.capture());
        Assert.assertEquals("1", captor.getValue().get("online"));
        long activeAt = Long.parseLong(captor.getValue().get("activeAt"));
        Assert.assertTrue(Math.abs(System.currentTimeMillis() - activeAt) < 5_000L);
    }

    @Test
    public void testTouchActive_OnlyForLocallyConnectedUser() {
        sessionManager.touchActive("nobody");
        verify(stringRedisTemplate, never()).execute(any(DefaultRedisScript.class), any(), any());

        WebSocketSession ws = openSpringSession("ws-touch");
        sessionManager.bindSpringSession("user1001", ws, null);
        sessionManager.touchActive("user1001");

        ArgumentCaptor<DefaultRedisScript> scriptCaptor = ArgumentCaptor.forClass(DefaultRedisScript.class);
        verify(stringRedisTemplate).execute(scriptCaptor.capture(), eq(Arrays.asList("im:user:session:user1001")), any());
        Assert.assertTrue(scriptCaptor.getValue().getScriptAsString().contains("activeAt"));
    }

    @Test
    public void testSessionAndTokenOutliveOneWeek() {
        // deviceToken 存在 session hash 里：保留期必须覆盖登录态 (1 年)，否则一周没开 App 的用户收不到离线推送
        Assert.assertTrue(SessionManager.SESSION_TTL_DAYS >= 365);
        WebSocketSession ws = openSpringSession("ws-ttl");

        sessionManager.bindSpringSession("user1001", ws, "tokenA");

        verify(stringRedisTemplate).expire("im:user:session:user1001", SessionManager.SESSION_TTL_DAYS, TimeUnit.DAYS);
        verify(valueOperations).set("im:device:token:tokenA", "user1001", SessionManager.SESSION_TTL_DAYS, TimeUnit.DAYS);
    }

    @Test
    public void testForgetDeviceToken_RemovesTokenFromOwnerAndReverseMapping() {
        // APNs 回 410 Unregistered：App 已卸载，token 作废
        when(valueOperations.get("im:device:token:deadToken")).thenReturn("user1001");
        when(hashOperations.get("im:user:session:user1001", "deviceToken")).thenReturn("deadToken");

        sessionManager.forgetDeviceToken("deadToken");

        verify(hashOperations).delete("im:user:session:user1001", "deviceToken");
        verify(stringRedisTemplate).delete("im:device:token:deadToken");
    }

    @Test
    public void testForgetDeviceToken_OwnerAlreadyRebound_KeepsCurrentToken() {
        // 归属用户已换成新 token：只清反向映射，不能误删对方当前有效的 token
        when(valueOperations.get("im:device:token:deadToken")).thenReturn("user1001");
        when(hashOperations.get("im:user:session:user1001", "deviceToken")).thenReturn("freshToken");

        sessionManager.forgetDeviceToken("deadToken");

        verify(hashOperations, never()).delete("im:user:session:user1001", "deviceToken");
        verify(stringRedisTemplate).delete("im:device:token:deadToken");
    }

    @Test
    public void testForgetDeviceToken_UnknownToken_OnlyDropsMapping() {
        when(valueOperations.get("im:device:token:ghost")).thenReturn(null);

        sessionManager.forgetDeviceToken("ghost");
        sessionManager.forgetDeviceToken("");

        verify(hashOperations, never()).delete(any(), any());
        verify(stringRedisTemplate).delete("im:device:token:ghost");
    }
}
