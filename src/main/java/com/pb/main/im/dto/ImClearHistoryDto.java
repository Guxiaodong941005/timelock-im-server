package com.pb.main.im.dto;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.Data;

/**
 * IM 清空历史(清空墓碑)请求 DTO
 * 首选 peerUserId；为兼容旧客户端仍接受 conversationId (会校验归属)。
 */
@Data
@ApiModel("IM 清空历史请求")
public class ImClearHistoryDto {

    @ApiModelProperty("对方用户ID (首选)")
    private String peerUserId;

    @ApiModelProperty("规范化会话ID (兼容字段，与 peerUserId 同时传入时必须一致)")
    private String conversationId;
}
