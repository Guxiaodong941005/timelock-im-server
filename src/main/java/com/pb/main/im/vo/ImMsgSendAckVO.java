package com.pb.main.im.vo;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * IM 消息发送响应 VO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ApiModel("IM 消息发送响应")
public class ImMsgSendAckVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @ApiModelProperty("客户端消息唯一ID")
    private String clientMsgId;

    @ApiModelProperty("服务端全局消息ID")
    private String msgId;

    @ApiModelProperty("会话内单调递增序号")
    private Long serverSeq;

    @ApiModelProperty("服务端时间戳(毫秒)")
    private Long timestamp;

    @ApiModelProperty("落库后的完整媒体地址 (可选，仅图片/语音/视频消息返回)")
    private String mediaUrl;
}
