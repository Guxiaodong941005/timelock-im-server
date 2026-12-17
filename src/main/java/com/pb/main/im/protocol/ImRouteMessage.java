package com.pb.main.im.protocol;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * IM 跨节点集群路由消息包
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ImRouteMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 目标接收方用户ID
     */
    private String targetUserId;

    /**
     * 下发的 IM 协议包
     */
    private IMPacket<?> packet;

    /**
     * 来源节点实例 ID (用于防止来源节点重复发送)
     */
    private String nodeInstanceId;

    /**
     * 发起踢线的新会话所有权标识；用于忽略乱序到达的旧踢线广播
     */
    private String sessionOwner;
}
