package com.pb.main.im;

import com.pb.main.app.service.RedisService;
import com.pb.main.common.exception.PbException;
import com.pb.main.data.entity.TbBlackUser;
import com.pb.main.data.entity.TbUser;
import com.pb.main.data.service.ITbBlackUserService;
import com.pb.main.data.service.ITbUserService;
import com.pb.main.im.constant.IMMessageType;
import com.pb.main.im.dto.ImMsgReadDto;
import com.pb.main.im.dto.ImMsgSendDto;
import com.pb.main.im.dto.ImRevokeDto;
import com.pb.main.im.dto.ImSyncPullDto;
import com.pb.main.im.entity.ImMessage;
import com.pb.main.im.mapper.ImConversationMapper;
import com.pb.main.im.mapper.ImMessageMapper;
import com.pb.main.im.push.ApnsPushService;
import com.pb.main.im.constant.IMCommand;
import com.pb.main.im.dto.ImClearHistoryDto;
import com.pb.main.im.entity.ImConversation;
import com.pb.main.im.protocol.IMPacket;
import com.pb.main.im.service.ImPersistenceService;
import com.pb.main.im.service.ImSeqConflictException;
import com.pb.main.im.service.impl.IMServiceImpl;
import com.pb.main.im.session.SessionManager;
import com.pb.main.im.vo.ImClearHistoryResultVO;
import com.pb.main.im.vo.ImMessageVO;
import com.pb.main.im.vo.ImMsgReadResultVO;
import com.pb.main.im.vo.ImMsgSendAckVO;
import com.pb.main.im.vo.ImPersistResult;
import com.pb.main.im.vo.ImSyncPullVO;

import java.util.HashMap;
import java.util.Map;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.List;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.scheduling.TaskScheduler;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class IMServiceUnitTest {

    @InjectMocks
    private IMServiceImpl imService;

    @Mock
    private ImMessageMapper messageMapper;

    @Mock
    private ImConversationMapper conversationMapper;

    @Mock
    private ImPersistenceService imPersistenceService;

    @Mock
    private SessionManager sessionManager;

    @Mock
    private RedisService redisService;

    @Mock
    private ITbUserService userService;

    @Mock
    private ITbBlackUserService blackUserService;

    @Mock
    private ApnsPushService apnsPushService;

    @Mock
    private TaskScheduler taskScheduler;

    @Before
    public void setUp() {
    }

    @Test
    public void testBuildConversationId() {
        Assert.assertEquals("1001_1002", imService.buildConversationId("1001", "1002"));
        Assert.assertEquals("1001_1002", imService.buildConversationId("1002", "1001"));
        Assert.assertEquals("1001_SYSTEM", imService.buildConversationId("1001", "SYSTEM"));
        Assert.assertEquals("1001_SYSTEM", imService.buildConversationId("SYSTEM", "1001"));
    }

    @Test
    public void testHistoryIdorProtection_UnauthorizedUser() {
        // User "user999" attempts to query history of "user1001_user1002"
        ImSyncPullDto pullDto = new ImSyncPullDto();
        pullDto.setConversationId("user1001_user1002");

        List<ImMessageVO> result = imService.pullHistoryMessages("user999", pullDto);
        Assert.assertNotNull(result);
        Assert.assertTrue(result.isEmpty());
    }

    @Test
    public void testHistoryIdorProtection_ForgedConvId() {
        // User "user1001" attempts to query history with forged conversation "user888_user999"
        ImSyncPullDto pullDto = new ImSyncPullDto();
        pullDto.setConversationId("user888_user999");

        List<ImMessageVO> result = imService.pullHistoryMessages("user1001", pullDto);
        Assert.assertNotNull(result);
        Assert.assertTrue(result.isEmpty());
    }

    @Test
    public void testSyncPull_InboxMode_ReturnsUserMessages() {
        // iOS AUTH reconnect inbox sync: no convId and no peerUserId
        ImSyncPullDto pullDto = new ImSyncPullDto();
        pullDto.setUserId("user1001");
        pullDto.setLastSeq(0L);
        pullDto.setLimit(50);

        ImMessage msg1 = new ImMessage();
        msg1.setMsgId("msg_1");
        msg1.setSenderId("user1001");
        msg1.setReceiverId("user1002");
        msg1.setConversationId("user1001_user1002");
        msg1.setServerSeq(1L);
        msg1.setCreatedAt(1700000001000L);
        msg1.setMsgType(IMMessageType.TEXT);
        msg1.setContent("hello 1");

        ImMessage msg2 = new ImMessage();
        msg2.setMsgId("msg_2");
        msg2.setSenderId("user1003");
        msg2.setReceiverId("user1001");
        msg2.setConversationId("user1001_user1003");
        msg2.setServerSeq(5L);
        msg2.setCreatedAt(1700000002000L);
        msg2.setMsgType(IMMessageType.TEXT);
        msg2.setContent("hello 2");

        // Mapper returns descending list [msg2, msg1]
        java.util.List<ImMessage> dbList = new java.util.ArrayList<>();
        dbList.add(msg2);
        dbList.add(msg1);

        when(messageMapper.selectList(any())).thenReturn(dbList);

        List<ImMessageVO> result = imService.pullHistoryMessages("user1001", pullDto);
        Assert.assertNotNull(result);
        Assert.assertEquals(2, result.size());
        // Reversed to ascending order: msg1 first, msg2 second
        Assert.assertEquals("msg_1", result.get(0).getMsgId());
        Assert.assertEquals("msg_2", result.get(1).getMsgId());
    }

    @Test
    public void testSyncPull_SingleConv_IncrementalWithLastSeq() {
        // iOS single conversation incremental sync with peerUserId & lastSeq
        ImSyncPullDto pullDto = new ImSyncPullDto();
        pullDto.setPeerUserId("user1002");
        pullDto.setLastSeq(10L);
        pullDto.setLimit(20);

        ImMessage msg = new ImMessage();
        msg.setMsgId("msg_incr_11");
        msg.setSenderId("user1002");
        msg.setReceiverId("user1001");
        msg.setConversationId("user1001_user1002");
        msg.setServerSeq(11L);
        msg.setCreatedAt(1700000010000L);
        msg.setMsgType(IMMessageType.TEXT);
        msg.setContent("incremental message");

        when(messageMapper.selectList(any())).thenReturn(java.util.Collections.singletonList(msg));

        List<ImMessageVO> result = imService.pullHistoryMessages("user1001", pullDto);
        Assert.assertNotNull(result);
        Assert.assertEquals(1, result.size());
        Assert.assertEquals("msg_incr_11", result.get(0).getMsgId());
        Assert.assertEquals(Long.valueOf(11L), result.get(0).getServerSeq());
    }

    @Test
    public void testHistory_SevenDayRetentionFilter() {
        ImSyncPullDto pullDto = new ImSyncPullDto();
        pullDto.setPeerUserId("user1002");
        pullDto.setLimit(20);

        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ImMessage>> qwCaptor =
                org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper.class);

        imService.pullHistoryMessages("user1001", pullDto);

        Mockito.verify(messageMapper, Mockito.times(1)).selectList(qwCaptor.capture());
        com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ImMessage> capturedQw = qwCaptor.getValue();
        String sql = capturedQw.getCustomSqlSegment();
        // SQL generated by QueryWrapper must include created_at >= parameter
        Assert.assertTrue(sql.contains("created_at") && sql.contains(">="));
    }

    @Test
    public void testHistoryIdorProtection_MismatchPeerAndConvId() {
        // User "user1001" queries with peerUserId "user1002" but forged convId "user2001_user2002"
        ImSyncPullDto pullDto = new ImSyncPullDto();
        pullDto.setPeerUserId("user1002");
        pullDto.setConversationId("user2001_user2002");

        List<ImMessageVO> result = imService.pullHistoryMessages("user1001", pullDto);
        Assert.assertNotNull(result);
        Assert.assertTrue(result.isEmpty());
    }

    @Test
    public void testMarkReadIdorProtection() {
        // User "user999" tries to mark read on "user1001_user1002"
        ImMsgReadDto readDto = new ImMsgReadDto();
        readDto.setConversationId("user1001_user1002");

        imService.markRead("user999", readDto);
        // Verify mapper was not called for unauthorized conv
        Mockito.verify(conversationMapper, Mockito.never()).markRead(any(), any(), any());
    }

    @Test
    public void testRevoke_OverTwoMinutes() {
        // Message created 3 minutes ago
        ImMessage msg = new ImMessage();
        msg.setMsgId("msg_123");
        msg.setSenderId("user1001");
        msg.setReceiverId("user1002");
        msg.setConversationId("user1001_user1002");
        msg.setCreatedAt(System.currentTimeMillis() - 180 * 1000L);
        msg.setMsgType(IMMessageType.TEXT);

        when(messageMapper.selectOne(any())).thenReturn(msg);

        ImRevokeDto revokeDto = new ImRevokeDto();
        revokeDto.setMsgId("msg_123");

        boolean ok = imService.revokeMessage("user1001", revokeDto);
        Assert.assertFalse(ok);
    }

    @Test
    public void testRevoke_NotSender() {
        // Message created by user1002, user1001 tries to revoke
        ImMessage msg = new ImMessage();
        msg.setMsgId("msg_123");
        msg.setSenderId("user1002");
        msg.setReceiverId("user1001");
        msg.setConversationId("user1001_user1002");
        msg.setCreatedAt(System.currentTimeMillis() - 30 * 1000L);
        msg.setMsgType(IMMessageType.TEXT);

        when(messageMapper.selectOne(any())).thenReturn(msg);

        ImRevokeDto revokeDto = new ImRevokeDto();
        revokeDto.setMsgId("msg_123");

        boolean ok = imService.revokeMessage("user1001", revokeDto);
        Assert.assertFalse(ok);
    }

    @Test
    public void testRevoke_Success() {
        // Message created 30s ago by user1001
        ImMessage msg = new ImMessage();
        msg.setMsgId("msg_123");
        msg.setSenderId("user1001");
        msg.setReceiverId("user1002");
        msg.setConversationId("user1001_user1002");
        msg.setCreatedAt(System.currentTimeMillis() - 30 * 1000L);
        msg.setMsgType(IMMessageType.TEXT);

        when(messageMapper.selectOne(any())).thenReturn(msg);

        ImRevokeDto revokeDto = new ImRevokeDto();
        revokeDto.setMsgId("msg_123");

        boolean ok = imService.revokeMessage("user1001", revokeDto);
        Assert.assertTrue(ok);

        // Verify DB update in separate transaction
        Mockito.verify(imPersistenceService, Mockito.times(1)).updateRevokeInTx(eq(msg), eq("user1001_user1002"), eq("msg_123"), eq("[消息已撤回]"));

        // Verify PUSH to receiver ONLY (no PUSH to sender)
        Mockito.verify(sessionManager, Mockito.times(1)).sendPacket(eq("user1002"), any());
        Mockito.verify(sessionManager, Mockito.never()).sendPacket(eq("user1001"), any());
    }

    @Test
    public void testSend_Success_PushesOnlyToReceiver_NoPushToSender() {
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);
        when(blackUserService.findByUserIdAndBlackUserId("user1002", "user1001")).thenReturn(null);

        ImMessage msg = new ImMessage();
        msg.setMsgId("msg_new_999");
        msg.setClientMsgId("client_req_002");
        msg.setSenderId("user1001");
        msg.setReceiverId("user1002");
        msg.setConversationId("user1001_user1002");
        msg.setServerSeq(55L);
        msg.setCreatedAt(System.currentTimeMillis());
        msg.setMsgType(IMMessageType.TEXT);
        msg.setContent("hello test");

        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), any())).thenReturn(ImPersistResult.created(msg));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setClientMsgId("client_req_002");
        sendDto.setContent("hello test");

        ImMsgSendAckVO ack = imService.sendPeerMessage(sendDto);
        Assert.assertNotNull(ack);
        Assert.assertEquals("msg_new_999", ack.getMsgId());
        Assert.assertEquals(Long.valueOf(55L), ack.getServerSeq());

        // Verify PUSH to receiver ONLY (no PUSH to sender)
        Mockito.verify(sessionManager, Mockito.times(1)).sendPacket(eq("user1002"), any());
        Mockito.verify(sessionManager, Mockito.never()).sendPacket(eq("user1001"), any());
    }

    @Test(expected = PbException.class)
    public void testSend_SelfChatPrevention() {
        // user1001 tries to send message to user1001
        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1001");
        sendDto.setContent("hello myself");

        imService.sendPeerMessage(sendDto);
    }

    @Test(expected = PbException.class)
    public void testSend_NonExistentReceiver() {
        when(userService.getById("non_exist_user")).thenReturn(null);

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("non_exist_user");
        sendDto.setContent("hello");

        imService.sendPeerMessage(sendDto);
    }

    @Test(expected = PbException.class)
    public void testSend_BlacklistRejection() {
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);

        TbBlackUser black = new TbBlackUser();
        black.setUserId("user1002");
        black.setBlackUserId("user1001");
        when(blackUserService.findByUserIdAndBlackUserId("user1002", "user1001")).thenReturn(black);

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setContent("hello");

        imService.sendPeerMessage(sendDto);
    }

    @Test
    public void testSend_IdempotencyDuplicate() {
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);
        when(blackUserService.findByUserIdAndBlackUserId("user1002", "user1001")).thenReturn(null);

        ImMessage existingMsg = new ImMessage();
        existingMsg.setMsgId("msg_existing_888");
        existingMsg.setClientMsgId("client_req_001");
        existingMsg.setServerSeq(42L);
        existingMsg.setCreatedAt(1700000000000L);

        when(messageMapper.selectOne(any())).thenReturn(existingMsg);

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setClientMsgId("client_req_001");
        sendDto.setContent("hello again");

        ImMsgSendAckVO ack = imService.sendPeerMessage(sendDto);
        Assert.assertNotNull(ack);
        Assert.assertEquals("msg_existing_888", ack.getMsgId());
        Assert.assertEquals(Long.valueOf(42L), ack.getServerSeq());
        Assert.assertEquals(Long.valueOf(1700000000000L), ack.getTimestamp());
    }

    @Test
    public void testSyncPull_HasMoreAndMaxSeq() {
        ImSyncPullDto pullDto = new ImSyncPullDto();
        pullDto.setPeerUserId("user1002");
        pullDto.setLastSeq(10L);
        pullDto.setLimit(2);

        ImMessage msg1 = new ImMessage();
        msg1.setMsgId("msg_11");
        msg1.setSenderId("user1002");
        msg1.setReceiverId("user1001");
        msg1.setConversationId("user1001_user1002");
        msg1.setServerSeq(11L);
        msg1.setCreatedAt(1700000010000L);
        msg1.setMsgType(IMMessageType.TEXT);
        msg1.setContent("msg 11");

        ImMessage msg2 = new ImMessage();
        msg2.setMsgId("msg_12");
        msg2.setSenderId("user1002");
        msg2.setReceiverId("user1001");
        msg2.setConversationId("user1001_user1002");
        msg2.setServerSeq(12L);
        msg2.setCreatedAt(1700000011000L);
        msg2.setMsgType(IMMessageType.TEXT);
        msg2.setContent("msg 12");

        ImMessage msg3 = new ImMessage();
        msg3.setMsgId("msg_13");
        msg3.setSenderId("user1002");
        msg3.setReceiverId("user1001");
        msg3.setConversationId("user1001_user1002");
        msg3.setServerSeq(13L);
        msg3.setCreatedAt(1700000012000L);
        msg3.setMsgType(IMMessageType.TEXT);
        msg3.setContent("msg 13");

        // DB returns 3 rows (limit + 1), so hasMore should be true
        when(messageMapper.selectList(any())).thenReturn(new java.util.ArrayList<>(java.util.Arrays.asList(msg1, msg2, msg3)));

        ImSyncPullVO result = imService.syncPull("user1001", pullDto);
        Assert.assertNotNull(result);
        Assert.assertTrue(result.getHasMore());
        Assert.assertEquals(2, result.getMessages().size());
        Assert.assertEquals(Long.valueOf(12L), result.getMaxSeq());
        Assert.assertEquals("msg_11", result.getMessages().get(0).getMsgId());
        Assert.assertEquals("msg_12", result.getMessages().get(1).getMsgId());
    }

    @Test
    public void testSend_SensitiveWordFiltering() {
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);
        when(blackUserService.findByUserIdAndBlackUserId("user1002", "user1001")).thenReturn(null);

        ImMessage savedMsg = new ImMessage();
        savedMsg.setMsgId("msg_filtered_1");
        savedMsg.setClientMsgId("client_sensitive_1");
        savedMsg.setSenderId("user1001");
        savedMsg.setReceiverId("user1002");
        savedMsg.setConversationId("user1001_user1002");
        savedMsg.setServerSeq(88L);
        savedMsg.setCreatedAt(System.currentTimeMillis());
        savedMsg.setMsgType(IMMessageType.TEXT);
        savedMsg.setContent("请不要涉黄或买卖枪支！");

        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), any())).thenReturn(ImPersistResult.created(savedMsg));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setClientMsgId("client_sensitive_1");
        sendDto.setMsgType(IMMessageType.TEXT);
        sendDto.setContent("请不要涉黄或买卖枪支！");

        ImMsgSendAckVO ack = imService.sendPeerMessage(sendDto);
        Assert.assertNotNull(ack);
        // The DTO content should have been filtered before persistence
        Assert.assertTrue(sendDto.getContent().contains("***"));
        Assert.assertFalse(sendDto.getContent().contains("涉黄"));
        Assert.assertFalse(sendDto.getContent().contains("枪支"));
    }

    @Test(expected = PbException.class)
    public void testSend_AntiSpoofing_UserSendsSystemType() {
        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setMsgType(IMMessageType.SYSTEM); // Forbidden for normal users
        sendDto.setContent("Fake system announcement");

        imService.sendPeerMessage(sendDto);
    }

    @Test(expected = PbException.class)
    public void testSend_AntiSpoofing_UserClaimsSystemSenderId() {
        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("SYSTEM"); // Normal client attempting to spoof SYSTEM
        sendDto.setReceiverId("user1002");
        sendDto.setMsgType(IMMessageType.TEXT);
        sendDto.setContent("Spoofed message");

        // When called via sendPeerMessage without system auth
        imService.sendPeerMessage(sendDto);
    }

    @Test(expected = PbException.class)
    public void testSend_NonTextValidation_InvalidVoiceDuration() {
        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setMsgType(IMMessageType.AUDIO);
        sendDto.setMediaUrl("http://domain.com/voice.mp3");
        sendDto.setMediaDuration(0); // Invalid duration <= 0

        imService.sendPeerMessage(sendDto);
    }

    @Test(expected = PbException.class)
    public void testSend_NonTextValidation_MissingPlanId() {
        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setMsgType(IMMessageType.PLAN_CARD);
        sendDto.setPlanId(""); // Missing planId

        imService.sendPeerMessage(sendDto);
    }

    @Test
    public void testPinConversation_SuccessAndIdor() {
        when(conversationMapper.updatePinStatus("user1001", "user1001_user1002", 1)).thenReturn(1);

        // Success
        boolean ok = imService.pinConversation("user1001", "user1001_user1002", true);
        Assert.assertTrue(ok);

        // IDOR attempt by user999
        boolean fail = imService.pinConversation("user999", "user1001_user1002", true);
        Assert.assertFalse(fail);
    }

    @Test
    public void testDeleteConversation_SuccessAndIdor() {
        when(conversationMapper.deleteConversation("user1001", "user1001_user1002")).thenReturn(1);

        // Success
        boolean ok = imService.deleteConversation("user1001", "user1001_user1002");
        Assert.assertTrue(ok);

        // IDOR attempt by user999
        boolean fail = imService.deleteConversation("user999", "user1001_user1002");
        Assert.assertFalse(fail);
    }

    // ================= 2009 MSG_READ_NOTIFY / ext / 幂等 / 清空墓碑 回归 =================

    @Test
    public void testMarkRead_ReadSeqZeroRejected() {
        ImMsgReadDto readDto = new ImMsgReadDto();
        readDto.setPeerUserId("user1002");
        readDto.setReadSeq(0L);

        ImMsgReadResultVO result = imService.markRead("user1001", readDto);
        Assert.assertFalse(result.isSuccess());
        Assert.assertEquals(400, result.getCode());
        Mockito.verify(conversationMapper, Mockito.never()).markRead(any(), any(), any());
        // readSeq<=0 绝不能向对端下发 2009
        Mockito.verify(sessionManager, Mockito.never()).sendPacket(any(), any());
    }

    @Test
    public void testMarkRead_SuccessNotifiesSender2009() {
        // user1001(reader) 上报读到 seq=8，对端(user1002, 发送方)应收到一次 2009
        ImMsgReadDto readDto = new ImMsgReadDto();
        readDto.setPeerUserId("user1002");
        readDto.setReadSeq(8L);

        when(messageMapper.selectMaxSeqByConversationIdAndReceiver("user1001_user1002", "user1001")).thenReturn(9L);
        when(conversationMapper.selectReadSeq("user1001", "user1001_user1002")).thenReturn(5L);

        ImMsgReadResultVO result = imService.markRead("user1001", readDto);
        Assert.assertTrue(result.isSuccess());
        Assert.assertEquals("user1001_user1002", result.getConversationId());
        Assert.assertEquals("user1002", result.getPeerUserId());
        Assert.assertEquals("user1001", result.getReaderId());
        Assert.assertEquals(Long.valueOf(8L), result.getReadSeq());

        Mockito.verify(conversationMapper, Mockito.times(1)).markRead(eq("user1001"), eq("user1001_user1002"), eq(8L));
        org.mockito.ArgumentCaptor<IMPacket> pktCaptor = org.mockito.ArgumentCaptor.forClass(IMPacket.class);
        Mockito.verify(sessionManager, Mockito.times(1)).sendPacket(eq("user1002"), pktCaptor.capture());
        Assert.assertEquals(IMCommand.MSG_READ_NOTIFY, pktCaptor.getValue().getCmd().intValue());
    }

    @Test
    public void testMarkRead_NoAdvanceNoNotify() {
        ImMsgReadDto readDto = new ImMsgReadDto();
        readDto.setPeerUserId("user1002");
        readDto.setReadSeq(5L);

        when(messageMapper.selectMaxSeqByConversationIdAndReceiver("user1001_user1002", "user1001")).thenReturn(9L);
        when(conversationMapper.selectReadSeq("user1001", "user1001_user1002")).thenReturn(5L);

        ImMsgReadResultVO result = imService.markRead("user1001", readDto);
        Assert.assertTrue(result.isSuccess());
        // 未前进不通知
        Mockito.verify(sessionManager, Mockito.never()).sendPacket(any(), any());
    }

    @Test
    public void testMarkRead_ClampOversizedSeq() {
        ImMsgReadDto readDto = new ImMsgReadDto();
        readDto.setPeerUserId("user1002");
        readDto.setReadSeq(999999L);

        when(messageMapper.selectMaxSeqByConversationIdAndReceiver("user1001_user1002", "user1001")).thenReturn(7L);
        when(conversationMapper.selectReadSeq("user1001", "user1001_user1002")).thenReturn(0L);

        ImMsgReadResultVO result = imService.markRead("user1001", readDto);
        Assert.assertTrue(result.isSuccess());
        Assert.assertEquals(Long.valueOf(7L), result.getReadSeq());
        Mockito.verify(conversationMapper, Mockito.times(1)).markRead(eq("user1001"), eq("user1001_user1002"), eq(7L));
    }

    @Test
    public void testMarkRead_ForeignConversationForbidden() {
        ImMsgReadDto readDto = new ImMsgReadDto();
        readDto.setConversationId("user2001_user2002");
        readDto.setReadSeq(10L);

        ImMsgReadResultVO result = imService.markRead("user1001", readDto);
        Assert.assertFalse(result.isSuccess());
        Assert.assertEquals(403, result.getCode());
        Mockito.verify(conversationMapper, Mockito.never()).markRead(any(), any(), any());
    }

    @Test
    public void testMarkRead_SelfPeerRejected() {
        ImMsgReadDto readDto = new ImMsgReadDto();
        readDto.setPeerUserId("user1001");
        readDto.setReadSeq(3L);

        ImMsgReadResultVO result = imService.markRead("user1001", readDto);
        Assert.assertFalse(result.isSuccess());
        Assert.assertEquals(400, result.getCode());
    }

    @Test
    public void testSend_ExtNormalization_StripsLocalAndForgesReply() {
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);
        when(blackUserService.findByUserIdAndBlackUserId("user1002", "user1001")).thenReturn(null);

        // 原消息真实存在 (by msg_id + conversation_id)
        ImMessage origin = new ImMessage();
        origin.setMsgId("origin_msg_1");
        origin.setSenderId("user1002");
        origin.setContent("原消息真实内容");
        origin.setConversationId("user1001_user1002");

        // selectOne 调用顺序: 第一次 = 引用原文查询(返回 origin)，第二次 = dedup 幂等检查(返回 null)
        when(messageMapper.selectOne(any())).thenReturn(origin, (ImMessage) null);

        ImMessage persisted = new ImMessage();
        persisted.setMsgId("msg_reply_1");
        persisted.setClientMsgId("client_reply_1");
        persisted.setSenderId("user1001");
        persisted.setReceiverId("user1002");
        persisted.setConversationId("user1001_user1002");
        persisted.setServerSeq(9L);
        persisted.setCreatedAt(System.currentTimeMillis());
        persisted.setMsgType(IMMessageType.TEXT);
        persisted.setContent("回复内容");

        org.mockito.ArgumentCaptor<ImMsgSendDto> dtoCaptor = org.mockito.ArgumentCaptor.forClass(ImMsgSendDto.class);
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), dtoCaptor.capture(), any()))
                .thenReturn(ImPersistResult.created(persisted));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setClientMsgId("client_reply_1");
        sendDto.setMsgType(IMMessageType.TEXT);
        sendDto.setContent("回复内容");
        Map<String, Object> ext = new HashMap<>();
        ext.put("reply_msg_id", "origin_msg_1");
        ext.put("reply_text", "伪造的引用文字");
        ext.put("reply_user", "伪造的引用用户");
        ext.put("local_thumbnail_path", "/var/mobile/forged.jpg");
        sendDto.setExt(ext);

        ImMsgSendAckVO ack = imService.sendPeerMessage(sendDto);
        Assert.assertNotNull(ack);

        Map<String, Object> capturedExt = (Map<String, Object>) dtoCaptor.getValue().getExt();
        Assert.assertNotNull(capturedExt);
        Assert.assertEquals("origin_msg_1", capturedExt.get("reply_msg_id"));
        // 服务端重签引用快照
        Assert.assertEquals("原消息真实内容", capturedExt.get("reply_text"));
        Assert.assertEquals("user1002", capturedExt.get("reply_sender_id"));
        Assert.assertEquals(Boolean.TRUE, capturedExt.get("reply_available"));
        // 伪造字段与本地字段不得入库
        Assert.assertFalse(capturedExt.containsKey("reply_user"));
        Assert.assertFalse(capturedExt.containsKey("local_thumbnail_path"));
    }

    @Test
    public void testSend_ReplyCrossConversationUnavailable() {
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);
        when(blackUserService.findByUserIdAndBlackUserId("user1002", "user1001")).thenReturn(null);

        // 引用查询在该会话内查不到 -> reply_available=false
        when(messageMapper.selectOne(any())).thenReturn(null);

        ImMessage persisted = new ImMessage();
        persisted.setMsgId("msg_reply_x");
        persisted.setClientMsgId("client_reply_x");
        persisted.setSenderId("user1001");
        persisted.setReceiverId("user1002");
        persisted.setConversationId("user1001_user1002");
        persisted.setServerSeq(10L);
        persisted.setCreatedAt(System.currentTimeMillis());
        persisted.setMsgType(IMMessageType.TEXT);
        persisted.setContent("回复内容2");

        org.mockito.ArgumentCaptor<ImMsgSendDto> dtoCaptor = org.mockito.ArgumentCaptor.forClass(ImMsgSendDto.class);
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), dtoCaptor.capture(), any()))
                .thenReturn(ImPersistResult.created(persisted));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setClientMsgId("client_reply_x");
        sendDto.setMsgType(IMMessageType.TEXT);
        sendDto.setContent("回复内容2");
        Map<String, Object> ext = new HashMap<>();
        ext.put("reply_msg_id", "other_conv_msg");
        ext.put("reply_text", "伪造文字");
        sendDto.setExt(ext);

        imService.sendPeerMessage(sendDto);

        Map<String, Object> capturedExt = (Map<String, Object>) dtoCaptor.getValue().getExt();
        Assert.assertNotNull(capturedExt);
        Assert.assertEquals(Boolean.FALSE, capturedExt.get("reply_available"));
        Assert.assertFalse(capturedExt.containsKey("reply_text"));
        Assert.assertFalse(capturedExt.containsKey("reply_user"));
    }

    @Test
    public void testSend_ExtArrayTreatedAsEmpty() {
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);
        when(blackUserService.findByUserIdAndBlackUserId("user1002", "user1001")).thenReturn(null);

        when(messageMapper.selectOne(any())).thenReturn(null);
        ImMessage persisted = new ImMessage();
        persisted.setMsgId("msg_ext_arr");
        persisted.setClientMsgId("client_ext_arr");
        persisted.setSenderId("user1001");
        persisted.setReceiverId("user1002");
        persisted.setConversationId("user1001_user1002");
        persisted.setServerSeq(20L);
        persisted.setMsgType(IMMessageType.TEXT);
        persisted.setContent("hi");
        persisted.setCreatedAt(System.currentTimeMillis());

        org.mockito.ArgumentCaptor<ImMsgSendDto> dtoCaptor = org.mockito.ArgumentCaptor.forClass(ImMsgSendDto.class);
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), dtoCaptor.capture(), any()))
                .thenReturn(ImPersistResult.created(persisted));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setClientMsgId("client_ext_arr");
        sendDto.setContent("hi");
        sendDto.setExt(java.util.Arrays.asList(1, 2, 3)); // 数组 ext 按空处理，不 500

        ImMsgSendAckVO ack = imService.sendPeerMessage(sendDto);
        Assert.assertNotNull(ack);
        Assert.assertNull(dtoCaptor.getValue().getExt());
    }

    @Test
    public void testSend_VideoValidation() {
        // 缺 mediaUrl
        ImMsgSendDto noUrl = new ImMsgSendDto();
        noUrl.setSenderId("user1001");
        noUrl.setReceiverId("user1002");
        noUrl.setMsgType(IMMessageType.VIDEO);
        noUrl.setContent("[视频]");
        noUrl.setMediaDuration(10);
        try {
            imService.sendPeerMessage(noUrl);
            Assert.fail("should reject video without mediaUrl");
        } catch (PbException e) {
            Assert.assertEquals(400, e.getCode());
        }

        // mediaUrl 非 http/https
        ImMsgSendDto badUrl = new ImMsgSendDto();
        badUrl.setSenderId("user1001");
        badUrl.setReceiverId("user1002");
        badUrl.setMsgType(IMMessageType.VIDEO);
        badUrl.setMediaUrl("file:///var/mobile/x.mp4");
        badUrl.setMediaDuration(10);
        try {
            imService.sendPeerMessage(badUrl);
            Assert.fail("should reject non-http video url");
        } catch (PbException e) {
            Assert.assertEquals(400, e.getCode());
        }

        // duration = 0
        ImMsgSendDto zeroDur = new ImMsgSendDto();
        zeroDur.setSenderId("user1001");
        zeroDur.setReceiverId("user1002");
        zeroDur.setMsgType(IMMessageType.VIDEO);
        zeroDur.setMediaUrl("https://cdn.example.com/v.mp4");
        zeroDur.setMediaDuration(0);
        try {
            imService.sendPeerMessage(zeroDur);
            Assert.fail("should reject video with duration=0");
        } catch (PbException e) {
            Assert.assertEquals(400, e.getCode());
        }
    }

    @Test
    public void testSend_IdempotentRaceReturnsNoDuplicatePush() {
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);

        // 并发另一侧已落库 -> created=false
        ImMessage exist = new ImMessage();
        exist.setMsgId("msg_race_1");
        exist.setClientMsgId("client_race_1");
        exist.setSenderId("user1001");
        exist.setServerSeq(30L);
        exist.setCreatedAt(1700000100000L);
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), any()))
                .thenReturn(ImPersistResult.duplicate(exist));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setClientMsgId("client_race_1");
        sendDto.setContent("race");

        ImMsgSendAckVO ack = imService.sendPeerMessage(sendDto);
        Assert.assertNotNull(ack);
        Assert.assertEquals("msg_race_1", ack.getMsgId());
        // duplicate 不得重复 PUSH
        Mockito.verify(sessionManager, Mockito.never()).sendPacket(any(), any());
    }

    @Test
    public void testClearHistory_AdvancesTombstone() {
        when(messageMapper.selectMaxSeqByConversationId("user1001_user1002")).thenReturn(10L);
        when(conversationMapper.clearHistory(eq("user1001"), eq("user1001_user1002"), eq(10L))).thenReturn(1);

        ImClearHistoryDto dto = new ImClearHistoryDto();
        dto.setPeerUserId("user1002");
        ImClearHistoryResultVO result = imService.clearHistory("user1001", dto);
        Assert.assertTrue(result.isSuccess());
        Assert.assertEquals(Long.valueOf(10L), result.getClearedBeforeSeq());
        Mockito.verify(conversationMapper, Mockito.times(1)).clearHistory(eq("user1001"), eq("user1001_user1002"), eq(10L));
    }

    @Test
    public void testClearHistory_ForeignConversationForbidden() {
        ImClearHistoryDto dto = new ImClearHistoryDto();
        dto.setConversationId("user8888_user9999");
        ImClearHistoryResultVO result = imService.clearHistory("user1001", dto);
        Assert.assertFalse(result.isSuccess());
        Assert.assertEquals(403, result.getCode());
        Mockito.verify(conversationMapper, Mockito.never()).clearHistory(any(), any(), any());
    }

    @Test
    public void testSyncPull_RespectsClearedTombstone() {
        ImSyncPullDto pullDto = new ImSyncPullDto();
        pullDto.setPeerUserId("user1002");
        pullDto.setLastSeq(3L);
        pullDto.setLimit(20);

        when(conversationMapper.selectClearedBeforeSeq("user1001", "user1001_user1002")).thenReturn(10L);
        when(messageMapper.selectList(any())).thenReturn(java.util.Collections.emptyList());

        imService.syncPull("user1001", pullDto);

        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ImMessage>> captor =
                org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper.class);
        Mockito.verify(messageMapper).selectList(captor.capture());
        String sql = captor.getValue().getCustomSqlSegment();
        // 墓碑过滤与 lastSeq 条件均需出现 (参数为占位符，不直接出现数值)
        int occurrences = 0;
        for (int i = 0; i < sql.length() - "server_seq".length(); i++) {
            if (sql.startsWith("server_seq", i)) occurrences++;
        }
        Assert.assertTrue("墓碑过滤应当与 lastSeq 共同约束 server_seq: " + sql, occurrences >= 2);
        Assert.assertTrue(sql.contains(">"));
    }

    @Test
    public void testToMessageVO_ExtRoundTrip() {
        ImMessage msg = new ImMessage();
        msg.setMsgId("msg_ext_rt");
        msg.setClientMsgId("c_ext_rt");
        msg.setConversationId("user1001_user1002");
        msg.setSenderId("user1001");
        msg.setReceiverId("user1002");
        msg.setMsgType(IMMessageType.TEXT);
        msg.setContent("hi");
        msg.setServerSeq(1L);
        msg.setCreatedAt(1700000200000L);
        msg.setExtJson("{\"thumbnail_url\":\"https://a/b.jpg\",\"reply_available\":true}");

        ImMessageVO vo = imService.toMessageVO(msg);
        Assert.assertNotNull(vo.getExt());
        Assert.assertEquals("https://a/b.jpg", vo.getExt().get("thumbnail_url"));

        // 损坏 ext_json 降级为空 ext，不抛异常
        msg.setExtJson("{broken json");
        ImMessageVO vo2 = imService.toMessageVO(msg);
        Assert.assertNull(vo2.getExt());
    }



    // ===================== 上线修复补充用例 =====================

    private void stubReceiverOk() {
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);
    }

    private ImMessage persistedMessage(int msgType, String mediaUrl) {
        ImMessage msg = new ImMessage();
        msg.setMsgId("msg_media_1");
        msg.setClientMsgId("client_media_1");
        msg.setSenderId("user1001");
        msg.setReceiverId("user1002");
        msg.setConversationId("user1001_user1002");
        msg.setServerSeq(9L);
        msg.setCreatedAt(1700000200000L);
        msg.setMsgType(msgType);
        msg.setMediaUrl(mediaUrl);
        return msg;
    }

    @Test
    public void testSend_SeqConflictReturns500NotFakeSuccess() {
        stubReceiverOk();
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), any()))
                .thenThrow(new ImSeqConflictException("seq conflict"));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setClientMsgId("client_conflict_1");
        sendDto.setContent("hello");

        try {
            imService.sendPeerMessage(sendDto);
            Assert.fail("seq 冲突必须失败，不能回成功 ACK");
        } catch (PbException e) {
            Assert.assertEquals(500, e.getCode());
        }
        Mockito.verify(sessionManager, Mockito.never()).sendPacket(any(), any());
    }

    @Test
    public void testNextServerSeq_DbFallbackUsesConversationCursorFloor() {
        // 消息已被保留期清理 (MAX=0)，但会话表游标停在 500：新 seq 不得回退到 500 以下
        when(messageMapper.selectMaxSeqByConversationId("user1001_user1002")).thenReturn(0L);
        when(conversationMapper.selectSeqFloorByUsers("user1001_user1002", "user1001", "user1002")).thenReturn(500L);

        Assert.assertEquals(Long.valueOf(501L), imService.getNextServerSeq("user1001_user1002"));
    }

    @Test
    public void testNextServerSeq_DbFallbackUsesMessageMaxWhenHigher() {
        when(messageMapper.selectMaxSeqByConversationId("user1001_user1002")).thenReturn(42L);
        when(conversationMapper.selectSeqFloorByUsers("user1001_user1002", "user1001", "user1002")).thenReturn(40L);

        Assert.assertEquals(Long.valueOf(43L), imService.getNextServerSeq("user1001_user1002"));
    }

    @Test
    public void testRevoke_ByClientMsgIdIsScopedToSender() {
        when(messageMapper.selectOne(any())).thenReturn(null);

        ImRevokeDto revokeDto = new ImRevokeDto();
        revokeDto.setClientMsgId("client_x");
        Assert.assertFalse(imService.revokeMessage("user1001", revokeDto));

        ArgumentCaptor<Wrapper<ImMessage>> captor = ArgumentCaptor.forClass(Wrapper.class);
        Mockito.verify(messageMapper).selectOne(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        Assert.assertTrue(sql, sql.contains("sender_id"));
        Assert.assertTrue(sql, sql.contains("client_msg_id"));
    }

    @Test
    public void testRevoke_ByMsgIdNotScopedBySenderColumn() {
        when(messageMapper.selectOne(any())).thenReturn(null);

        ImRevokeDto revokeDto = new ImRevokeDto();
        revokeDto.setMsgId("msg_x");
        Assert.assertFalse(imService.revokeMessage("user1001", revokeDto));

        ArgumentCaptor<Wrapper<ImMessage>> captor = ArgumentCaptor.forClass(Wrapper.class);
        Mockito.verify(messageMapper).selectOne(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        Assert.assertTrue(sql, sql.contains("msg_id"));
        Assert.assertFalse(sql, sql.contains("sender_id"));
    }

    @Test
    public void testSend_TextOverLimitRejected() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < IMServiceImpl.TEXT_MAX_LENGTH + 1; i++) {
            sb.append('a');
        }
        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setContent(sb.toString());

        try {
            imService.sendPeerMessage(sendDto);
            Assert.fail("超长文本必须被拒绝");
        } catch (PbException e) {
            Assert.assertEquals(400, e.getCode());
            Assert.assertTrue(e.getMsg(), e.getMsg().contains(String.valueOf(IMServiceImpl.TEXT_MAX_LENGTH)));
        }
        Mockito.verify(imPersistenceService, Mockito.never()).persistMessageAndConversations(any(), any(), any());
    }

    @Test
    public void testSend_TextAtLimitAccepted() {
        stubReceiverOk();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < IMServiceImpl.TEXT_MAX_LENGTH; i++) {
            sb.append('a');
        }
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), any()))
                .thenReturn(ImPersistResult.created(persistedMessage(IMMessageType.TEXT, null)));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setContent(sb.toString());

        ImMsgSendAckVO ack = imService.sendPeerMessage(sendDto);
        Assert.assertEquals("msg_media_1", ack.getMsgId());
        Assert.assertNull("文本消息 ACK 不带 mediaUrl", ack.getMediaUrl());
    }

    @Test
    public void testSend_ImageRelativeKeyCompletedWithQiniuDomain() {
        ReflectionTestUtils.setField(imService, "qiniuDomain", "http://pic.example.com/");
        stubReceiverOk();
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), any()))
                .thenReturn(ImPersistResult.created(persistedMessage(IMMessageType.IMAGE, "http://pic.example.com/abc123.jpg")));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setMsgType(IMMessageType.IMAGE);
        sendDto.setMediaUrl("abc123.jpg");

        ImMsgSendAckVO ack = imService.sendPeerMessage(sendDto);

        ArgumentCaptor<ImMsgSendDto> dtoCaptor = ArgumentCaptor.forClass(ImMsgSendDto.class);
        Mockito.verify(imPersistenceService).persistMessageAndConversations(eq("user1001"), dtoCaptor.capture(), any());
        Assert.assertEquals("http://pic.example.com/abc123.jpg", dtoCaptor.getValue().getMediaUrl());
        Assert.assertEquals("http://pic.example.com/abc123.jpg", ack.getMediaUrl());
    }

    @Test
    public void testSend_VoiceRelativeKeyCompletedAndAbsoluteUrlUntouched() {
        ReflectionTestUtils.setField(imService, "qiniuDomain", "https://cdn.example.com");
        stubReceiverOk();
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), any()))
                .thenReturn(ImPersistResult.created(persistedMessage(IMMessageType.VOICE, "https://cdn.example.com/v.m4a")));

        ImMsgSendDto relative = new ImMsgSendDto();
        relative.setSenderId("user1001");
        relative.setReceiverId("user1002");
        relative.setMsgType(IMMessageType.VOICE);
        relative.setMediaUrl("/v.m4a");
        relative.setMediaDuration(3);
        imService.sendPeerMessage(relative);

        ImMsgSendDto absolute = new ImMsgSendDto();
        absolute.setSenderId("user1001");
        absolute.setReceiverId("user1002");
        absolute.setMsgType(IMMessageType.VOICE);
        absolute.setMediaUrl("http://other.example.com/x.m4a");
        absolute.setMediaDuration(3);
        imService.sendPeerMessage(absolute);

        ArgumentCaptor<ImMsgSendDto> dtoCaptor = ArgumentCaptor.forClass(ImMsgSendDto.class);
        Mockito.verify(imPersistenceService, Mockito.times(2)).persistMessageAndConversations(eq("user1001"), dtoCaptor.capture(), any());
        Assert.assertEquals("https://cdn.example.com/v.m4a", dtoCaptor.getAllValues().get(0).getMediaUrl());
        Assert.assertEquals("http://other.example.com/x.m4a", dtoCaptor.getAllValues().get(1).getMediaUrl());
    }

    @Test
    public void testSend_RelativeKeyKeptWhenQiniuDomainEmpty() {
        ReflectionTestUtils.setField(imService, "qiniuDomain", "");
        stubReceiverOk();
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), any()))
                .thenReturn(ImPersistResult.created(persistedMessage(IMMessageType.IMAGE, "abc123.jpg")));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setMsgType(IMMessageType.IMAGE);
        sendDto.setMediaUrl("abc123.jpg");
        imService.sendPeerMessage(sendDto);

        ArgumentCaptor<ImMsgSendDto> dtoCaptor = ArgumentCaptor.forClass(ImMsgSendDto.class);
        Mockito.verify(imPersistenceService).persistMessageAndConversations(eq("user1001"), dtoCaptor.capture(), any());
        Assert.assertEquals("abc123.jpg", dtoCaptor.getValue().getMediaUrl());
    }

    @Test
    public void testSend_DuplicateAcksCarryStoredMediaUrl() {
        stubReceiverOk();

        // 1) DB 已存在同 clientMsgId
        ImMessage exist = persistedMessage(IMMessageType.IMAGE, "http://pic.example.com/dup.jpg");
        when(messageMapper.selectOne(any())).thenReturn(exist);
        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setMsgType(IMMessageType.IMAGE);
        sendDto.setMediaUrl("http://pic.example.com/dup.jpg");
        sendDto.setClientMsgId("client_media_1");
        ImMsgSendAckVO dbDupAck = imService.sendPeerMessage(sendDto);
        Assert.assertEquals("http://pic.example.com/dup.jpg", dbDupAck.getMediaUrl());
        Assert.assertEquals("client_media_1", dbDupAck.getClientMsgId());

        // 2) 持久化阶段幂等命中 (created=false)
        when(messageMapper.selectOne(any())).thenReturn(null);
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), any()))
                .thenReturn(ImPersistResult.duplicate(exist));
        ImMsgSendAckVO raceDupAck = imService.sendPeerMessage(sendDto);
        Assert.assertEquals("http://pic.example.com/dup.jpg", raceDupAck.getMediaUrl());
        Mockito.verify(sessionManager, Mockito.never()).sendPacket(any(), any());
    }

    @Test
    public void testToMessageVO_SystemSenderGetsDisplayName() {
        ImMessage sys = new ImMessage();
        sys.setMsgId("m_sys");
        sys.setSenderId("SYSTEM");
        sys.setReceiverId("user1001");
        sys.setMsgType(IMMessageType.SYSTEM);
        Assert.assertEquals("系统通知", imService.toMessageVO(sys).getSenderName());

        ImMessage normal = new ImMessage();
        normal.setMsgId("m_user");
        normal.setSenderId("user1002");
        normal.setReceiverId("user1001");
        Assert.assertNull(imService.toMessageVO(normal).getSenderName());
    }

    private ImMsgSendDto stubOfflineTextSend(String clientMsgId, String content) {
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);

        ImMessage msg = new ImMessage();
        msg.setMsgId("msg_" + clientMsgId);
        msg.setClientMsgId(clientMsgId);
        msg.setSenderId("user1001");
        msg.setReceiverId("user1002");
        msg.setConversationId("user1001_user1002");
        msg.setServerSeq(7L);
        msg.setCreatedAt(System.currentTimeMillis());
        msg.setMsgType(IMMessageType.TEXT);
        msg.setContent(content);
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), any())).thenReturn(ImPersistResult.created(msg));
        // 接收方不在线
        when(sessionManager.sendPacket(eq("user1002"), any())).thenReturn(false);

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setClientMsgId(clientMsgId);
        sendDto.setContent(content);
        return sendDto;
    }

    @Test
    public void testOfflinePush_BadgeIsReceiverTotalUnread() {
        ImMsgSendDto sendDto = stubOfflineTextSend("push_badge_1", "在吗");
        when(sessionManager.getDeviceToken("user1002")).thenReturn("receiverToken");
        when(conversationMapper.selectTotalUnread("user1002")).thenReturn(5L);

        imService.sendPeerMessage(sendDto);

        Mockito.verify(apnsPushService).sendPushNotification(eq("receiverToken"), any(), eq("在吗"), eq("user1001_user1002"), eq(5));
    }

    @Test
    public void testOfflinePush_BadgeFallsBackToOneWhenCountUnavailable() {
        ImMsgSendDto sendDto = stubOfflineTextSend("push_badge_2", "hello");
        when(sessionManager.getDeviceToken("user1002")).thenReturn("receiverToken");
        when(conversationMapper.selectTotalUnread("user1002")).thenThrow(new RuntimeException("db down"));

        ImMsgSendAckVO ack = imService.sendPeerMessage(sendDto);

        // 角标查询失败不能影响发送结果
        Assert.assertEquals("msg_push_badge_2", ack.getMsgId());
        Mockito.verify(apnsPushService).sendPushNotification(eq("receiverToken"), any(), eq("hello"), eq("user1001_user1002"), eq(1));
    }

    @Test
    public void testOfflinePush_SkippedWhenReceiverHasNoDeviceToken() {
        ImMsgSendDto sendDto = stubOfflineTextSend("push_badge_3", "hello");
        when(sessionManager.getDeviceToken("user1002")).thenReturn(null);

        imService.sendPeerMessage(sendDto);

        Mockito.verify(apnsPushService, Mockito.never()).sendPushNotification(any(), any(), any(), any(), Mockito.anyInt());
        Mockito.verify(conversationMapper, Mockito.never()).selectTotalUnread(any());
    }

    @Test
    public void authReportsOnlyBoundAndAvailableApnsEnvironment() {
        String token = "1234567890abcdef1234567890abcdef";
        Assert.assertEquals("unavailable", imService.apnsEnvironmentFor("receiver", token));
        when(apnsPushService.isClientAvailable()).thenReturn(true);
        when(apnsPushService.getEnvironment()).thenReturn("sandbox");
        when(sessionManager.getDeviceToken("receiver")).thenReturn("different", token);
        Assert.assertEquals("unavailable", imService.apnsEnvironmentFor("receiver", token));
        Assert.assertEquals("sandbox", imService.apnsEnvironmentFor("receiver", token));
    }

    @SuppressWarnings("unchecked")
    private Runnable scheduleOnlinePush(boolean immediateAck) {
        ImMsgSendDto sendDto = stubOfflineTextSend("waiting", "hello");
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = Mockito.mock(ValueOperations.class);
        ReflectionTestUtils.setField(imService, "stringRedisTemplate", redis);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(any(), any(), eq(5L), eq(TimeUnit.MINUTES))).thenReturn(true);
        Set<String> pending = new HashSet<>();
        Mockito.doAnswer(call -> {
            pending.add(call.getArgument(0));
            return null;
        }).when(values).set(any(), eq("1"), eq(30L), eq(TimeUnit.SECONDS));
        when(redis.delete(Mockito.anyString())).thenAnswer(call -> pending.remove(call.getArgument(0)));
        when(apnsPushService.isClientAvailable()).thenReturn(true);
        when(sessionManager.getDeviceToken("user1002")).thenReturn("originalToken");
        when(sessionManager.sendPacket(eq("user1002"), any())).thenAnswer(call -> {
            if (immediateAck) imService.acknowledgePush("user1002", "msg_waiting");
            return true;
        });
        Assert.assertEquals("msg_waiting", imService.sendPeerMessage(sendDto).getMsgId());
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        Mockito.verify(taskScheduler).schedule(task.capture(), any(Date.class));
        Mockito.verify(apnsPushService, Mockito.never()).sendPushNotification(any(), any(), any(), any(), Mockito.anyInt());
        return task.getValue();
    }

    @Test
    public void immediatePushAckPreventsFallback() {
        scheduleOnlinePush(true).run();
        Mockito.verify(messageMapper, Mockito.never()).countUnreadForPush(any(), any());
        Mockito.verify(apnsPushService, Mockito.never()).sendPushNotification(any(), any(), any(), any(), Mockito.anyInt());
    }

    @Test
    public void missingAckTriggersOnePushAndOtherUsersCannotCancelIt() {
        Runnable timeout = scheduleOnlinePush(false);
        imService.acknowledgePush("another", "msg_waiting");
        when(messageMapper.countUnreadForPush("user1002", "msg_waiting")).thenReturn(1);
        timeout.run();
        timeout.run();
        Mockito.verify(apnsPushService).sendPushNotification(eq("originalToken"), any(), eq("hello"), eq("user1001_user1002"), eq(1));
    }

    @Test
    public void noFallbackForReadClearedOrRevokedMessages() {
        Runnable timeout = scheduleOnlinePush(false);
        when(messageMapper.countUnreadForPush("user1002", "msg_waiting")).thenReturn(0);
        timeout.run();
        Mockito.verify(apnsPushService, Mockito.never()).sendPushNotification(any(), any(), any(), any(), Mockito.anyInt());
    }

    @Test
    public void noFallbackAfterTokenReassigned() {
        Runnable timeout = scheduleOnlinePush(false);
        when(messageMapper.countUnreadForPush("user1002", "msg_waiting")).thenReturn(1);
        when(sessionManager.getDeviceToken("user1002")).thenReturn("newToken");
        timeout.run();
        Mockito.verify(apnsPushService, Mockito.never()).sendPushNotification(any(), any(), any(), any(), Mockito.anyInt());
    }

    @Test
    public void testOnlineReceiver_NoApnsPush() {
        ImMsgSendDto sendDto = stubOfflineTextSend("push_badge_4", "hello");
        when(sessionManager.sendPacket(eq("user1002"), any())).thenReturn(true);

        imService.sendPeerMessage(sendDto);

        Mockito.verify(apnsPushService, Mockito.never()).sendPushNotification(any(), any(), any(), any(), Mockito.anyInt());
    }
}
