package com.pb.main.im;

import com.pb.main.app.service.RedisService;
import com.pb.main.data.entity.TbUser;
import com.pb.main.data.service.ITbBlackUserService;
import com.pb.main.data.service.ITbUserService;
import com.pb.main.im.dto.ImMsgSendDto;
import com.pb.main.im.mapper.ImConversationMapper;
import com.pb.main.im.mapper.ImMessageMapper;
import com.pb.main.im.push.ApnsPushService;
import com.pb.main.im.service.ImPersistenceService;
import com.pb.main.im.service.ImSeqConflictException;
import com.pb.main.im.service.impl.IMServiceImpl;
import com.pb.main.im.session.SessionManager;
import com.pb.main.common.exception.PbException;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Redis 发号路径：key 存在不查库；key 缺失按 DB 下界 (消息表 MAX 与会话游标取大) 初始化；seq 冲突后重置发号 key。
 */
@RunWith(MockitoJUnitRunner.class)
public class IMServiceSeqRedisUnitTest {

    private static final String CONV = "user1001_user1002";
    private static final String SEQ_KEY = "im:conv:" + CONV + ":seq";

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
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private ITbUserService userService;
    @Mock
    private ITbBlackUserService blackUserService;
    @Mock
    private ApnsPushService apnsPushService;

    /** 记录每次脚本调用的 (是否热路径, 参数) */
    private final List<Object[]> scriptCalls = new ArrayList<>();

    private void stubScripts(final long fastResult, final long seedResult) {
        when(stringRedisTemplate.execute(any(RedisScript.class), anyList(), any())).thenAnswer(invocation -> {
            RedisScript<?> script = invocation.getArgument(0);
            Object[] raw = invocation.getArguments();
            boolean fast = script.getScriptAsString().contains("return -1");
            scriptCalls.add(new Object[]{fast, raw.length > 2 ? raw[2] : null, invocation.getArgument(1)});
            return fast ? fastResult : seedResult;
        });
    }

    @Test
    public void testKeyExists_IncrWithoutTouchingDb() {
        stubScripts(8L, -999L);

        Assert.assertEquals(Long.valueOf(8L), imService.getNextServerSeq(CONV));

        Assert.assertEquals(1, scriptCalls.size());
        Assert.assertEquals(Boolean.TRUE, scriptCalls.get(0)[0]);
        Assert.assertEquals(java.util.Collections.singletonList(SEQ_KEY), scriptCalls.get(0)[2]);
        verify(messageMapper, never()).selectMaxSeqByConversationId(anyString());
        verify(conversationMapper, never()).selectSeqFloorByUsers(anyString(), anyString(), anyString());
    }

    @Test
    public void testKeyMissing_SeedsFromConversationCursorFloor() {
        stubScripts(-1L, 501L);
        when(messageMapper.selectMaxSeqByConversationId(CONV)).thenReturn(0L);
        when(conversationMapper.selectSeqFloorByUsers(CONV, "user1001", "user1002")).thenReturn(500L);

        Assert.assertEquals(Long.valueOf(501L), imService.getNextServerSeq(CONV));

        Assert.assertEquals(2, scriptCalls.size());
        Assert.assertEquals(Boolean.TRUE, scriptCalls.get(0)[0]);
        Assert.assertEquals(Boolean.FALSE, scriptCalls.get(1)[0]);
        // 初始化值必须是会话游标 500，而不是消息表的 0
        Assert.assertEquals("500", scriptCalls.get(1)[1]);
    }

    @Test
    public void testKeyMissing_SeedsFromMessageMaxWhenHigher() {
        stubScripts(-1L, 78L);
        when(messageMapper.selectMaxSeqByConversationId(CONV)).thenReturn(77L);
        when(conversationMapper.selectSeqFloorByUsers(CONV, "user1001", "user1002")).thenReturn(10L);

        Assert.assertEquals(Long.valueOf(78L), imService.getNextServerSeq(CONV));
        Assert.assertEquals("77", scriptCalls.get(1)[1]);
    }

    @Test
    public void testSeqConflict_ResetsSeqKeyAndReleasesDedupAndFails() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any(TimeUnit.class))).thenReturn(true);
        stubScripts(5L, -999L);
        TbUser receiver = new TbUser();
        receiver.setId("user1002");
        when(userService.getById("user1002")).thenReturn(receiver);
        when(imPersistenceService.persistMessageAndConversations(eq("user1001"), any(), eq(5L)))
                .thenThrow(new ImSeqConflictException("conflict"));

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId("user1001");
        sendDto.setReceiverId("user1002");
        sendDto.setClientMsgId("client_conflict_2");
        sendDto.setContent("hi");

        try {
            imService.sendPeerMessage(sendDto);
            Assert.fail("seq 冲突必须失败");
        } catch (PbException e) {
            Assert.assertEquals(500, e.getCode());
        }

        // 发号 key 被丢弃，下次按 DB 下界重新初始化
        verify(stringRedisTemplate).delete(SEQ_KEY);
        // dedup key 以 owner CAS 释放 (第 3 次脚本调用: 热路径发号 + 释放)
        boolean released = false;
        for (Object[] call : scriptCalls) {
            Object keys = call[2];
            if (keys instanceof List && ((List<?>) keys).contains("im:msg:dedup:user1001:client_conflict_2")) {
                released = true;
            }
        }
        Assert.assertTrue("seq 冲突后必须释放 dedup key 以允许同 clientMsgId 重试", released);
        verify(sessionManager, never()).sendPacket(any(), any());
    }
}
