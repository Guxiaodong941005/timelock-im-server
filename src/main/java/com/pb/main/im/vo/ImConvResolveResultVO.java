package com.pb.main.im.vo;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.Data;

import java.io.Serializable;

/**
 * peerUserId/conversationId -> 规范化会话ID 解析结果 (400 参数非法 / 403 越权)
 */
@Data
@ApiModel("IM 会话ID解析结果")
public class ImConvResolveResultVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @ApiModelProperty("是否成功")
    private boolean success;

    @ApiModelProperty("错误码")
    private int code;

    @ApiModelProperty("错误描述")
    private String msg;

    @ApiModelProperty("规范化会话ID (min_max)")
    private String conversationId;

    @ApiModelProperty("对方用户ID")
    private String peerUserId;

    public static ImConvResolveResultVO fail(int code, String msg) {
        ImConvResolveResultVO vo = new ImConvResolveResultVO();
        vo.setSuccess(false);
        vo.setCode(code);
        vo.setMsg(msg);
        return vo;
    }

    public static ImConvResolveResultVO success(String conversationId, String peerUserId) {
        ImConvResolveResultVO vo = new ImConvResolveResultVO();
        vo.setSuccess(true);
        vo.setCode(0);
        vo.setMsg("success");
        vo.setConversationId(conversationId);
        vo.setPeerUserId(peerUserId);
        return vo;
    }
}
