package com.pb.main.im;

import com.pb.main.im.constant.IMMessageType;
import com.pb.main.im.dto.ImMsgSendDto;
import com.pb.main.im.entity.ImMessage;
import com.pb.main.im.mapper.ImConversationMapper;
import com.pb.main.im.mapper.ImMessageMapper;
import com.pb.main.im.service.ImSeqConflictException;
import com.pb.main.im.service.impl.ImPersistenceServiceImpl;
import com.pb.main.im.vo.ImPersistResult;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class ImPersistenceServiceUnitTest {

    @InjectMocks
    private ImPersistenceServiceImpl persistenceService;

    @Mock
    private ImMessageMapper messageMapper;

    @Mock
    private ImConversationMapper conversationMapper;

    private ImMsgSendDto textDto() {
        ImMsgSendDto dto = new ImMsgSendDto();
        dto.setReceiverId("user1002");
        dto.setClientMsgId("client_p_1");
        dto.setMsgType(IMMessageType.TEXT);
        dto.setContent("hello");
        return dto;
    }

    @Test
    public void testInsertIgnoredWithoutIdempotentRow_ThrowsSeqConflict() {
        // INSERT IGNORE 返回 0 且 (sender, clientMsgId) 查不到 -> 撞 uk_conv_seq
        when(messageMapper.insertIgnore(any(ImMessage.class))).thenReturn(0);
        when(messageMapper.selectOne(any())).thenReturn(null);

        try {
            persistenceService.persistMessageAndConversations("user1001", textDto(), 7L);
            Assert.fail("seq 冲突不得返回 duplicate 假成功");
        } catch (ImSeqConflictException expected) {
            Assert.assertTrue(expected.getMessage().contains("user1001_user1002"));
        }
        verify(conversationMapper, never()).upsertSenderConversation(anyString(), anyString(), anyString(), anyString(), anyString(), anyLong(), anyLong());
        verify(conversationMapper, never()).upsertReceiverConversation(anyString(), anyString(), anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    public void testInsertIgnoredWithIdempotentRow_ReturnsDuplicate() {
        ImMessage exist = new ImMessage();
        exist.setMsgId("msg_exist");
        exist.setClientMsgId("client_p_1");
        when(messageMapper.insertIgnore(any(ImMessage.class))).thenReturn(0);
        when(messageMapper.selectOne(any())).thenReturn(exist);

        ImPersistResult result = persistenceService.persistMessageAndConversations("user1001", textDto(), 7L);
        Assert.assertFalse(result.isCreated());
        Assert.assertEquals("msg_exist", result.getMessage().getMsgId());
        verify(conversationMapper, never()).upsertReceiverConversation(anyString(), anyString(), anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    public void testInserted_CreatesAndUpsertsBothConversations() {
        when(messageMapper.insertIgnore(any(ImMessage.class))).thenReturn(1);

        ImPersistResult result = persistenceService.persistMessageAndConversations("user1001", textDto(), 7L);
        Assert.assertTrue(result.isCreated());
        Assert.assertEquals(Long.valueOf(7L), result.getMessage().getServerSeq());
        verify(conversationMapper).upsertSenderConversation(eq("user1001"), eq("user1001_user1002"), eq("user1002"), anyString(), eq("hello"), anyLong(), eq(7L));
        verify(conversationMapper).upsertReceiverConversation(eq("user1002"), eq("user1001_user1002"), eq("user1001"), anyString(), eq("hello"), anyLong());
    }
}
