package com.pb.main.im.vo;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.Data;

import java.io.Serializable;

/**
 * 清空历史(清空墓碑)处理结果
 */
@Data
@ApiModel("IM 清空历史结果")
public class ImClearHistoryResultVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @ApiModelProperty("是否成功")
    private boolean success;

    @ApiModelProperty("错误码: 0成功 400参数非法 403越权")
    private int code;

    @ApiModelProperty("错误描述")
    private String msg;

    @ApiModelProperty("规范化会话ID (min_max)")
    private String conversationId;

    @ApiModelProperty("对方用户ID")
    private String peerUserId;

    @ApiModelProperty("本次清空到的会话序号(含)")
    private Long clearedBeforeSeq;

    public static ImClearHistoryResultVO fail(int code, String msg) {
        ImClearHistoryResultVO vo = new ImClearHistoryResultVO();
        vo.setSuccess(false);
        vo.setCode(code);
        vo.setMsg(msg);
        return vo;
    }

    public static ImClearHistoryResultVO success(String conversationId, String peerUserId, Long clearedBeforeSeq) {
        ImClearHistoryResultVO vo = new ImClearHistoryResultVO();
        vo.setSuccess(true);
        vo.setCode(0);
        vo.setMsg("success");
        vo.setConversationId(conversationId);
        vo.setPeerUserId(peerUserId);
        vo.setClearedBeforeSeq(clearedBeforeSeq);
        return vo;
    }
}
