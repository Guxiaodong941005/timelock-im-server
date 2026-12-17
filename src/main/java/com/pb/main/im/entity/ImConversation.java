package com.pb.main.im.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.activerecord.Model;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.io.Serializable;
import java.util.Date;

/**
 * IM 用户会话列表实体
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("t_im_conversation")
public class ImConversation extends Model<ImConversation> {

    private static final long serialVersionUID = 1L;

    /**
     * 自增主键
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 归属用户ID
     */
    @TableField("user_id")
    private String userId;

    /**
     * 会话ID (小ID_大ID)
     */
    @TableField("conversation_id")
    private String conversationId;

    /**
     * 对方用户ID
     */
    @TableField("peer_user_id")
    private String peerUserId;

    /**
     * 最后一条消息ID
     */
    @TableField("last_msg_id")
    private String lastMsgId;

    /**
     * 最后消息内容摘要
     */
    @TableField("last_msg_content")
    private String lastMsgContent;

    /**
     * 最后消息时间(毫秒)
     */
    @TableField("last_msg_time")
    private Long lastMsgTime;

    /**
     * 未读数
     */
    @TableField("unread_count")
    private Integer unreadCount;

    /**
     * 置顶状态: 0否 1是
     */
    @TableField("is_top")
    private Integer isTop;

    /**
     * 当前用户已读的最大Seq
     */
    @TableField("read_seq")
    private Long readSeq;

    /**
     * 该用户已清空到的会话序号（含），拉取时需丢弃 server_seq <= 此值的消息
     */
    @TableField("cleared_before_seq")
    private Long clearedBeforeSeq;

    /**
     * 更新时间
     */
    @TableField("updated_at")
    private Date updatedAt;

    @Override
    protected Serializable pkVal() {
        return this.id;
    }
}
