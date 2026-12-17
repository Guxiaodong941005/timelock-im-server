package com.pb.main.im.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.pb.main.im.entity.ImMessage;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * IM 消息明细 Mapper
 */
public interface ImMessageMapper extends BaseMapper<ImMessage> {

    @Select("SELECT IFNULL(MAX(server_seq), 0) FROM t_im_message WHERE conversation_id = #{conversationId}")
    Long selectMaxSeqByConversationId(@Param("conversationId") String conversationId);

    /**
     * 查询会话中被指定用户接收的最大 server_seq (已读上报 clamp 使用)
     */
    @Select("SELECT IFNULL(MAX(server_seq), 0) FROM t_im_message WHERE conversation_id = #{conversationId} AND receiver_id = #{receiverId}")
    Long selectMaxSeqByConversationIdAndReceiver(@Param("conversationId") String conversationId,
                                                 @Param("receiverId") String receiverId);

    /**
     * 幂等插入消息明细 (INSERT IGNORE，唯一键冲突返回 0，不产生 DuplicateKeyException/rollback-only)
     */
    int insertIgnore(ImMessage message);

    /** 仅超时补推时查询，排除已读、已清空、已撤回或已删除的消息。 */
    @Select("SELECT COUNT(*) FROM t_im_message m JOIN t_im_conversation c "
            + "ON c.conversation_id = m.conversation_id AND c.user_id = m.receiver_id "
            + "WHERE m.receiver_id = #{receiverId} AND m.msg_id = #{msgId} AND m.msg_type != 7 "
            + "AND c.unread_count > 0 AND m.server_seq > IFNULL(c.read_seq, 0) "
            + "AND m.server_seq > IFNULL(c.cleared_before_seq, 0)")
    int countUnreadForPush(@Param("receiverId") String receiverId, @Param("msgId") String msgId);
}
