package com.pb.main.im.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.pb.main.im.entity.ImConversation;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * IM 用户会话 Mapper
 */
public interface ImConversationMapper extends BaseMapper<ImConversation> {

    /**
     * 原子插入/更新接收方会话 (unread_count + 1)
     */
    int upsertReceiverConversation(@Param("userId") String userId,
                                  @Param("conversationId") String conversationId,
                                  @Param("peerUserId") String peerUserId,
                                  @Param("lastMsgId") String lastMsgId,
                                  @Param("lastMsgContent") String lastMsgContent,
                                  @Param("lastMsgTime") Long lastMsgTime);

    /**
     * 原子插入/更新发送方会话 (unread_count 不变，readSeq 更新)
     */
    int upsertSenderConversation(@Param("userId") String userId,
                                @Param("conversationId") String conversationId,
                                @Param("peerUserId") String peerUserId,
                                @Param("lastMsgId") String lastMsgId,
                                @Param("lastMsgContent") String lastMsgContent,
                                @Param("lastMsgTime") Long lastMsgTime,
                                @Param("readSeq") Long readSeq);

    /**
     * 标记会话已读 (更新 readSeq 并将未读数重置为0)
     */
    int markRead(@Param("userId") String userId,
                 @Param("conversationId") String conversationId,
                 @Param("readSeq") Long readSeq);

    /**
     * 撤回消息时更新最后消息摘要
     */
    int updateLastMsgContentOnRevoke(@Param("conversationId") String conversationId,
                                    @Param("msgId") String msgId,
                                    @Param("newContent") String newContent);

    /**
     * 清理过期会话的最后一条消息摘要
     */
    int clearExpiredConversationSummary(@Param("expiredThreshold") Long expiredThreshold);

    /**
     * 更新会话置顶状态
     */
    int updatePinStatus(@Param("userId") String userId,
                        @Param("conversationId") String conversationId,
                        @Param("isTop") Integer isTop);

    /**
     * 删除指定用户的会话
     */
    int deleteConversation(@Param("userId") String userId,
                           @Param("conversationId") String conversationId);

    /**
     * 查询指定用户在某会话的当前 read_seq (判断已读是否推进)
     */
    Long selectReadSeq(@Param("userId") String userId,
                       @Param("conversationId") String conversationId);

    /**
     * 查询指定用户在某会话的清空墓碑 cleared_before_seq
     */
    Long selectClearedBeforeSeq(@Param("userId") String userId,
                                @Param("conversationId") String conversationId);

    /**
     * 查询指定用户所有非零清空墓碑 (conversation_id, cleared_before_seq)，用于 Inbox 拉取过滤
     */
    java.util.List<ImConversation> selectClearedTombstones(@Param("userId") String userId);

    /**
     * 会话双方 read_seq / cleared_before_seq 的最大值 (走 uk_user_conv 索引)，用作发号下界
     */
    @Select("SELECT IFNULL(MAX(GREATEST(IFNULL(read_seq, 0), IFNULL(cleared_before_seq, 0))), 0) "
            + "FROM t_im_conversation WHERE conversation_id = #{conversationId} AND user_id IN (#{userA}, #{userB})")
    Long selectSeqFloorByUsers(@Param("conversationId") String conversationId,
                               @Param("userA") String userA,
                               @Param("userB") String userB);

    /**
     * 同上，会话 ID 无法拆出双方 userId 时的兜底 (无 conversation_id 前缀索引，仅在发号 key 缺失时调用)
     */
    @Select("SELECT IFNULL(MAX(GREATEST(IFNULL(read_seq, 0), IFNULL(cleared_before_seq, 0))), 0) "
            + "FROM t_im_conversation WHERE conversation_id = #{conversationId}")
    Long selectSeqFloorByConversationId(@Param("conversationId") String conversationId);

    /**
     * 用户全部会话的未读数之和 (离线推送角标；走 user_id 前缀索引)
     */
    @Select("SELECT IFNULL(SUM(unread_count), 0) FROM t_im_conversation WHERE user_id = #{userId}")
    Long selectTotalUnread(@Param("userId") String userId);

    /**
     * 清空该用户在该会话的历史: 推进墓碑、重置已读/未读/摘要 (不动另一方)
     */
    int clearHistory(@Param("userId") String userId,
                     @Param("conversationId") String conversationId,
                     @Param("clearedSeq") Long clearedSeq);
}
