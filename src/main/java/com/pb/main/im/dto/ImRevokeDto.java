package com.pb.main.im.dto;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.Data;

/**
 * IM 消息撤回请求 DTO
 */
@Data
@ApiModel("IM 消息撤回请求")
public class ImRevokeDto {

    @ApiModelProperty("服务端全局消息ID")
    private String msgId;

    @ApiModelProperty("客户端防重ID (可选)")
    private String clientMsgId;

    @ApiModelProperty("会话ID (可选)")
    private String conversationId;
}
