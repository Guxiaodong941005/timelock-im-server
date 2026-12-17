package com.pb.main.im.dto;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.Data;

/**
 * IM 消息同步拉取请求 DTO
 */
@Data
@ApiModel("IM 消息同步拉取请求")
public class ImSyncPullDto {

    @ApiModelProperty("用户ID (可选，服务端优先使用连接鉴权用户)")
    private String userId;

    @ApiModelProperty("会话ID (例如 1001_1002)")
    private String conversationId;

    @ApiModelProperty("对方用户ID (与 conversationId 二选一)")
    private String peerUserId;

    @ApiModelProperty("拉取此序号之后的增量消息 (server_seq > lastSeq)")
    private Long lastSeq;

    @ApiModelProperty("拉取此序号之前的历史消息 (向下翻页, server_seq < beforeSeq)")
    private Long beforeSeq;

    @ApiModelProperty("拉取此时间戳(ms)之前的历史消息")
    private Long beforeTime;

    @ApiModelProperty("每页条数，单会话默认 20，Inbox 同步默认 100，最大 100")
    private Integer limit;
}
