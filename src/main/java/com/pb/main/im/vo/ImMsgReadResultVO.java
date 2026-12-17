package com.pb.main.im.vo;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.Data;

import java.io.Serializable;

/**
 * 已读上报处理结果 (2005 -> 2006 ACK / 2009 MSG_READ_NOTIFY 共用)
 * readerId 始终来自服务端鉴权会话，不可被客户端伪造。
 */
@Data
@ApiModel("IM 已读处理结果")
public class ImMsgReadResultVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @ApiModelProperty("是否成功")
    private boolean success;

    @ApiModelProperty("错误码: 0成功 400参数非法 403越权")
    private int code;

    @ApiModelProperty("错误描述")
    private String msg;

    @ApiModelProperty("规范化会话ID (min_max)")
    private String conversationId;

    @ApiModelProperty("阅读者的对端用户ID (即消息发送方)")
    private String peerUserId;

    @ApiModelProperty("实际阅读者ID (服务端鉴权得到)")
    private String readerId;

    @ApiModelProperty("规范化后的已读 readSeq (>0)")
    private Long readSeq;

    public static ImMsgReadResultVO fail(int code, String msg) {
        ImMsgReadResultVO vo = new ImMsgReadResultVO();
        vo.setSuccess(false);
        vo.setCode(code);
        vo.setMsg(msg);
        return vo;
    }

    public static ImMsgReadResultVO success(String conversationId, String peerUserId, String readerId, Long readSeq) {
        ImMsgReadResultVO vo = new ImMsgReadResultVO();
        vo.setSuccess(true);
        vo.setCode(0);
        vo.setMsg("success");
        vo.setConversationId(conversationId);
        vo.setPeerUserId(peerUserId);
        vo.setReaderId(readerId);
        vo.setReadSeq(readSeq);
        return vo;
    }
}
