package com.pb.main.im;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.pb.main.im.mapper.ImConversationMapper;
import com.pb.main.im.mapper.ImMessageMapper;
import com.pb.main.im.task.ImMessageCleanupTask;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class ImMessageCleanupTaskUnitTest {

    @InjectMocks
    private ImMessageCleanupTask cleanupTask;

    @Mock
    private ImMessageMapper messageMapper;

    @Mock
    private ImConversationMapper conversationMapper;

    @Test
    public void cleanupUsesSameRetentionThresholdForMessagesAndConversations() {
        ReflectionTestUtils.setField(cleanupTask, "retentionDays", 7);
        when(messageMapper.delete(any(QueryWrapper.class))).thenReturn(2);
        when(conversationMapper.clearExpiredConversationSummary(any(Long.class))).thenReturn(1);

        long before = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7);
        cleanupTask.cleanupExpiredMessages();
        long after = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7);

        ArgumentCaptor<Long> threshold = ArgumentCaptor.forClass(Long.class);
        verify(conversationMapper).clearExpiredConversationSummary(threshold.capture());
        Assert.assertTrue(threshold.getValue() >= before);
        Assert.assertTrue(threshold.getValue() <= after);
    }

    @Test
    public void expiredConversationSummaryResetIncludesUnreadAndTimestamp() throws Exception {
        byte[] bytes = getClass().getClassLoader()
                .getResourceAsStream("mapper/im/ImConversationMapper.xml").readAllBytes();
        String mapperXml = new String(bytes, StandardCharsets.UTF_8).replaceAll("\\s+", " ");

        Assert.assertTrue(mapperXml.contains("last_msg_content = ''"));
        Assert.assertTrue(mapperXml.contains("last_msg_id = ''"));
        Assert.assertTrue(mapperXml.contains("last_msg_time = 0"));
        Assert.assertTrue(mapperXml.contains("unread_count = 0"));
    }
}
