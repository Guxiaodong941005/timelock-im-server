package com.pb.main.im.task;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.pb.main.im.entity.ImMessage;
import com.pb.main.im.mapper.ImConversationMapper;
import com.pb.main.im.mapper.ImMessageMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * IM 历史消息定时清理任务
 * 每天凌晨 3:00 (Asia/Shanghai) 执行，清理超过保留期 (默认 7 天) 的历史消息与过期会话摘要
 */
@Slf4j
@Component
public class ImMessageCleanupTask {

    @Autowired
    private ImMessageMapper messageMapper;

    @Autowired
    private ImConversationMapper conversationMapper;

    @Value("${im.message.retention-days:7}")
    private int retentionDays = 7;

    @Scheduled(cron = "0 0 3 * * ?", zone = "Asia/Shanghai")
    public void cleanupExpiredMessages() {
        long expiredThreshold = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(retentionDays);
        log.info("开始执行 IM 历史消息清理定时任务, retentionDays={}, expiredThreshold={}", retentionDays, expiredThreshold);
        try {
            // 1. 删除超过保留期的历史消息
            QueryWrapper<ImMessage> qw = new QueryWrapper<>();
            qw.lt("created_at", expiredThreshold);
            int deletedCount = this.messageMapper.delete(qw);
            log.info("IM 历史消息清理完成, 成功删除 {} 条过期消息", deletedCount);

            // 2. 清理最后消息已过期的会话摘要
            int updatedConvCount = this.conversationMapper.clearExpiredConversationSummary(expiredThreshold);
            log.info("IM 过期会话摘要清理完成, 影响会话数: {}", updatedConvCount);
        } catch (Exception e) {
            log.error("IM 历史消息清理定时任务执行失败: {}", e.getMessage(), e);
        }
    }
}
