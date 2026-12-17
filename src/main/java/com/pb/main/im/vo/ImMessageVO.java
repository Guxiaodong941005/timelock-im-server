package com.pb.main.im.vo;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Map;

/**
 * IM 下发推送消息 / 消息详情 VO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ApiModel("IM 推送消息数据")
public class ImMessageVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @ApiModelProperty("服务端全局消息ID")
    private String msgId;

    @ApiModelProperty("客户端消息唯一ID")
    private String clientMsgId;

    @ApiModelProperty("会话ID")
    private String conversationId;

    @ApiModelProperty("发送方用户ID")
    private String senderId;

    @ApiModelProperty("接收方用户ID")
    private String receiverId;

    @ApiModelProperty("消息类型: 1文本 2图片 3语音 4视频 5锁计划卡片 6系统 7撤回")
    private Integer msgType;

    @ApiModelProperty("消息文本内容/摘要")
    private String content;

    @ApiModelProperty("媒体资源URL")
    private String mediaUrl;

    @ApiModelProperty("语音时长(秒)")
    private Integer mediaDuration;

    @ApiModelProperty("图片宽度")
    private Float mediaWidth;

    @ApiModelProperty("图片高度")
    private Float mediaHeight;

    @ApiModelProperty("关联锁计划ID")
    private String planId;

    @ApiModelProperty("锁计划标题")
    private String planTitle;

    @ApiModelProperty("锁计划类型")
    private String planType;

    @ApiModelProperty("锁计划状态描述")
    private String planStatusDesc;

    @ApiModelProperty("会话内单调递增序号")
    private Long serverSeq;

    @ApiModelProperty("受控消息扩展字段 (服务端规范化后下发，不含任何 local_* 本地键)")
    private Map<String, Object> ext;

    @ApiModelProperty("创建时间戳(毫秒)")
    private Long timestamp;

    @ApiModelProperty("发送方昵称 (可选)")
    private String senderName;

    @ApiModelProperty("发送方头像 (可选)")
    private String senderAvatar;
}
