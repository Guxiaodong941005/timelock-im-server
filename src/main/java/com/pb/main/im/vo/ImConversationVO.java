package com.pb.main.im.vo;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Date;

/**
 * IM 会话列表展示 VO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ApiModel("IM 会话信息")
public class ImConversationVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @ApiModelProperty("会话ID")
    private String conversationId;

    @ApiModelProperty("对方用户ID")
    private String peerUserId;

    @ApiModelProperty("对方用户昵称")
    private String peerUserName;

    @ApiModelProperty("对方用户头像")
    private String peerHeadImg;

    @ApiModelProperty("最后一条消息ID")
    private String lastMsgId;

    @ApiModelProperty("最后消息内容摘要")
    private String lastMsgContent;

    @ApiModelProperty("最后消息时间(毫秒)")
    private Long lastMsgTime;

    @ApiModelProperty("未读数")
    private Integer unreadCount;

    @ApiModelProperty("置顶状态: 0否 1是")
    private Integer isTop;

    @ApiModelProperty("当前用户已读的最大Seq")
    private Long readSeq;

    @ApiModelProperty("当前用户已清空到的会话序号 (含)，客户端拉取时低于等于此值的消息不应恢复")
    private Long clearedBeforeSeq;

    @ApiModelProperty("更新时间")
    private Date updatedAt;
}
