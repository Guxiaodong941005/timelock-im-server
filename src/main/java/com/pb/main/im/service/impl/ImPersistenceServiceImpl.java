package com.pb.main.im.service.impl;

import com.alibaba.fastjson.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.pb.main.im.constant.IMMessageType;
import com.pb.main.im.dto.ImMsgSendDto;
import com.pb.main.im.entity.ImMessage;
import com.pb.main.im.mapper.ImConversationMapper;
import com.pb.main.im.mapper.ImMessageMapper;
import com.pb.main.im.service.ImPersistenceService;
import com.pb.main.im.service.ImSeqConflictException;
import com.pb.main.im.vo.ImPersistResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

/**
 * IM 数据库持久化事务服务实现
 */
@Slf4j
@Service
public class ImPersistenceServiceImpl implements ImPersistenceService {

    @Autowired
    private ImMessageMapper messageMapper;

    @Autowired
    private ImConversationMapper conversationMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ImPersistResult persistMessageAndConversations(String senderId, ImMsgSendDto sendDto, Long serverSeq) {
        String receiverId = sendDto.getReceiverId();
        String convId = IMServiceImpl.buildConversationIdStatic(senderId, receiverId);
        String msgId = UUID.randomUUID().toString().replace("-", "");
        long now = System.currentTimeMillis();
        int msgType = sendDto.getMsgType() != null ? sendDto.getMsgType() : IMMessageType.TEXT;

        // ext 已在 doSendMessage 校验阶段规范为 Map；此处仅序列化落库，不信任任意类型
        String extJson = null;
        if (sendDto.getExt() instanceof Map) {
            try {
                extJson = JSONObject.toJSONString(sendDto.getExt());
            } catch (Exception e) {
                log.warn("ext 序列化异常，按空处理: err={}", e.getMessage());
                extJson = null;
            }
        }

        ImMessage message = new ImMessage();
        message.setMsgId(msgId);
        message.setClientMsgId(sendDto.getClientMsgId());
        message.setConversationId(convId);
        message.setSenderId(senderId);
        message.setReceiverId(receiverId);
        message.setMsgType(msgType);
        message.setContent(sendDto.getContent());
        message.setMediaUrl(sendDto.getMediaUrl());
        message.setMediaDuration(sendDto.getMediaDuration() != null ? sendDto.getMediaDuration() : 0);
        message.setMediaWidth(sendDto.getMediaWidth() != null ? sendDto.getMediaWidth() : 0f);
        message.setMediaHeight(sendDto.getMediaHeight() != null ? sendDto.getMediaHeight() : 0f);
        message.setPlanId(sendDto.getPlanId());
        message.setPlanTitle(sendDto.getPlanTitle());
        message.setPlanType(sendDto.getPlanType());
        message.setPlanStatusDesc(sendDto.getPlanStatusDesc());
        message.setExtJson(extJson);
        message.setServerSeq(serverSeq);
        message.setCreatedAt(now);

        // INSERT IGNORE：DB 唯一约束是幂等最终防线；冲突安全返回0，避免事务被标记 rollback-only
        int inserted = this.messageMapper.insertIgnore(message);
        if (inserted <= 0) {
            ImMessage exist = this.messageMapper.selectOne(
                    new QueryWrapper<ImMessage>().eq("sender_id", senderId).eq("client_msg_id", sendDto.getClientMsgId()).last("LIMIT 1"));
            if (exist != null) {
                log.info("幂等命中已有消息: senderId={}, clientMsgId={}, msgId={}", senderId, sendDto.getClientMsgId(), exist.getMsgId());
                return ImPersistResult.duplicate(exist);
            }
            // 不是 clientMsgId 幂等命中 -> 只能是撞了 uk_conv_seq。消息并未落库，必须失败，绝不回假成功
            log.warn("INSERT IGNORE 未插入且无幂等记录 (seq 冲突): convId={}, serverSeq={}, senderId={}, clientMsgId={}",
                    convId, serverSeq, senderId, sendDto.getClientMsgId());
            throw new ImSeqConflictException("会话 seq 冲突: convId=" + convId + ", serverSeq=" + serverSeq);
        }

        String summary = buildPushBodySummary(msgType, sendDto.getContent());
        if (summary != null && summary.length() > 250) {
            summary = summary.substring(0, 250);
        }

        // 原子更新双方会话 (仅新建时执行，幂等命中绝不重复累加 unread)
        this.conversationMapper.upsertSenderConversation(senderId, convId, receiverId, msgId, summary, now, serverSeq);
        this.conversationMapper.upsertReceiverConversation(receiverId, convId, senderId, msgId, summary, now);

        return ImPersistResult.created(message);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateRevokeInTx(ImMessage msg, String conversationId, String msgId, String summary) {
        // 更新消息表
        msg.setMsgType(IMMessageType.REVOKE);
        msg.setContent("一条消息被撤回");
        this.messageMapper.updateById(msg);

        // 更新会话表最后摘要
        this.conversationMapper.updateLastMsgContentOnRevoke(conversationId, msgId, summary);
    }

    private String buildPushBodySummary(int msgType, String content) {
        switch (msgType) {
            case IMMessageType.IMAGE:
                return "[图片]";
            case IMMessageType.AUDIO:
                return "[语音]";
            case IMMessageType.VIDEO:
                return "[视频]";
            case IMMessageType.PLAN_CARD:
                return "[锁计划卡片]";
            case IMMessageType.REVOKE:
                return "[消息已撤回]";
            case IMMessageType.SYSTEM:
            case IMMessageType.TEXT:
            default:
                return content != null ? content : "";
        }
    }
}
