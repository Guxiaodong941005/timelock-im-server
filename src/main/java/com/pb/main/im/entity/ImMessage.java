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

/**
 * IM 消息明细实体
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("t_im_message")
public class ImMessage extends Model<ImMessage> {

    private static final long serialVersionUID = 1L;

    /**
     * 自增主键
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 服务端全局消息ID
     */
    @TableField("msg_id")
    private String msgId;

    /**
     * 客户端防重指纹ID
     */
    @TableField("client_msg_id")
    private String clientMsgId;

    /**
     * 会话ID (例如 1001_1002)
     */
    @TableField("conversation_id")
    private String conversationId;

    /**
     * 发送方用户ID
     */
    @TableField("sender_id")
    private String senderId;

    /**
     * 接收方用户ID
     */
    @TableField("receiver_id")
    private String receiverId;

    /**
     * 消息类型: 1文本 2图片 3语音 4视频 5锁计划卡片 6系统 7撤回
     */
    @TableField("msg_type")
    private Integer msgType;

    /**
     * 消息文本内容/摘要
     */
    @TableField("content")
    private String content;

    /**
     * 媒体资源URL
     */
    @TableField("media_url")
    private String mediaUrl;

    /**
     * 语音时长(秒)
     */
    @TableField("media_duration")
    private Integer mediaDuration;

    /**
     * 图片宽度
     */
    @TableField("media_width")
    private Float mediaWidth;

    /**
     * 图片高度
     */
    @TableField("media_height")
    private Float mediaHeight;

    /**
     * 关联锁计划ID
     */
    @TableField("plan_id")
    private String planId;

    /**
     * 锁计划标题
     */
    @TableField("plan_title")
    private String planTitle;

    /**
     * 锁计划类型
     */
    @TableField("plan_type")
    private String planType;

    /**
     * 锁计划状态描述
     */
    @TableField("plan_status_desc")
    private String planStatusDesc;

    /**
     * 受控消息扩展 JSON (服务端规范化后落库：剔除 local_* 前缀、引用快照由服务端重签)
     */
    @TableField("ext_json")
    private String extJson;

    /**
     * 会话内全局单调递增序号
     */
    @TableField("server_seq")
    private Long serverSeq;

    /**
     * 创建时间戳(毫秒)
     */
    @TableField("created_at")
    private Long createdAt;

    @Override
    protected Serializable pkVal() {
        return this.id;
    }
}
