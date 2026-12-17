package com.pb.main.im.dto;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.Data;

/**
 * IM 上行发送消息 DTO
 */
@Data
@ApiModel("IM 发送消息请求")
public class ImMsgSendDto {

    @ApiModelProperty("客户端生成的消息唯一ID")
    private String clientMsgId;

    @ApiModelProperty("接收方用户ID")
    private String receiverId;

    @ApiModelProperty("发送方用户ID")
    private String senderId;

    @ApiModelProperty("消息类型: 1文本 2图片 3语音 4视频 5锁计划卡片 6系统 7撤回")
    private Integer msgType;

    @ApiModelProperty("文本内容")
    private String content;

    @ApiModelProperty("客户端时间戳(毫秒)")
    private Long timestamp;

    @ApiModelProperty("媒体资源URL")
    private String mediaUrl;

    @ApiModelProperty("语音时长(秒)")
    private Integer mediaDuration;

    @ApiModelProperty("图片/媒体宽度")
    private Float mediaWidth;

    @ApiModelProperty("图片/媒体高度")
    private Float mediaHeight;

    @ApiModelProperty("关联锁计划ID")
    private String planId;

    @ApiModelProperty("锁计划标题")
    private String planTitle;

    @ApiModelProperty("锁计划类型")
    private String planType;

    @ApiModelProperty("锁计划状态描述")
    private String planStatusDesc;

    @ApiModelProperty("发送者昵称")
    private String senderName;

    @ApiModelProperty("发送者头像")
    private String senderAvatar;

    @ApiModelProperty("扩展透传数据")
    private Object ext;
}
