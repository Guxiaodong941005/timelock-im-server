package com.pb.main.im.dto;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.Data;

/**
 * IM 消息已读请求 DTO
 */
@Data
@ApiModel("IM 消息已读请求")
public class ImMsgReadDto {

    @ApiModelProperty("会话ID (例如 1001_1002)")
    private String conversationId;

    @ApiModelProperty("对方用户ID (可选，与 conversationId 二选一)")
    private String peerUserId;

    @ApiModelProperty("当前已读的最大 serverSeq (可选)")
    private Long readSeq;
}
