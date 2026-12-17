package com.pb.main.im.service;

import com.pb.main.im.dto.ImMsgSendDto;
import com.pb.main.im.entity.ImMessage;
import com.pb.main.im.vo.ImPersistResult;

/**
 * IM 数据库持久化事务服务
 * 保证消息持久化在独立事务中完成并严格 COMMIT，避免同类 this 调用绕过事务代理
 */
public interface ImPersistenceService {

    /**
     * 事务内落库：INSERT IGNORE 插入消息明细；仅当本次真正新建时原子更新双方会话。
     * 幂等命中已有记录时返回 created=false，绝不重复累加未读或重复 PUSH。
     */
    ImPersistResult persistMessageAndConversations(String senderId, ImMsgSendDto sendDto, Long serverSeq);

    /**
     * 事务内撤回：更新消息状态为撤回，并原子更新会话最后一条消息摘要
     */
    void updateRevokeInTx(ImMessage msg, String conversationId, String msgId, String summary);
}
