package com.pb.main.im.service;

import com.pb.main.im.dto.ImClearHistoryDto;
import com.pb.main.im.dto.ImMsgReadDto;
import com.pb.main.im.dto.ImMsgSendDto;
import com.pb.main.im.dto.ImRevokeDto;
import com.pb.main.im.dto.ImSyncPullDto;
import com.pb.main.im.entity.ImMessage;
import com.pb.main.im.vo.ImClearHistoryResultVO;
import com.pb.main.im.vo.ImConversationVO;
import com.pb.main.im.vo.ImConvResolveResultVO;
import com.pb.main.im.vo.ImMessageVO;
import com.pb.main.im.vo.ImMsgReadResultVO;
import com.pb.main.im.vo.ImMsgSendAckVO;
import com.pb.main.im.vo.ImSyncPullVO;
import io.netty.channel.Channel;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;

/**
 * IM 核心业务服务接口
 */
public interface IMService {

    /**
     * 校验 Token 鉴权 (复用现有 JwtUtil 与 Redis Token 逻辑)
     */
    boolean verifyToken(String userId, String token);

    /** 本次 AUTH 对应的 APNs 环境。无有效绑定或推送服务未就绪时返回 unavailable。 */
    String apnsEnvironmentFor(String userId, String deviceToken);

    /** 接收者身份必须来自已鉴权连接。 */
    void acknowledgePush(String receiverId, String msgId);

    /**
     * 处理 Netty WebSocket 上行单聊消息
     */
    void processNettyMessage(Channel senderChannel, String seq, ImMsgSendDto sendDto);

    /**
     * 处理 Spring WebSocket 上行单聊消息
     */
    void processSpringWsMessage(WebSocketSession senderSession, String seq, ImMsgSendDto sendDto);

    /**
     * 兼容原 processUpstreamMessage 签名
     */
    void processUpstreamMessage(Channel senderChannel, String seq, ImMsgSendDto sendDto);

    /**
     * 发送系统消息 (替换原 HXService.sendSysMsg)
     */
    boolean sendSysMsg(String targetUserId, String content);

    /**
     * 业务主动向用户发送单聊消息 (基础参数兼容)
     */
    ImMsgSendAckVO sendPeerMessage(String senderId, String receiverId, int msgType, String content,
                                  String planId, String planTitle, String planType, String planStatusDesc,
                                  String clientMsgId);

    /**
     * 业务主动向用户发送单聊消息 (完整参数)
     */
    ImMsgSendAckVO sendPeerMessage(ImMsgSendDto sendDto);

    /**
     * 获取用户会话列表
     */
    List<ImConversationVO> getConversationList(String userId);

    /**
     * 拉取单聊历史消息 (防 IDOR 越权)
     */
    List<ImMessageVO> pullHistoryMessages(String userId, ImSyncPullDto pullDto);

    /**
     * 离线/增量消息同步拉取 (包含 hasMore, maxSeq 以及消息列表)
     */
    ImSyncPullVO syncPull(String userId, ImSyncPullDto pullDto);

    /**
     * 会话置顶/取消置顶
     */
    boolean pinConversation(String userId, String conversationId, boolean isPinned);

    /**
     * 删除指定会话
     */
    boolean deleteConversation(String userId, String conversationId);

    /**
     * 标记会话已读。
     * readerId 一律取自鉴权 userId；成功后仅向消息发送方下发 2009 MSG_READ_NOTIFY，
     * 2006 ACK 只回给上报者。
     */
    ImMsgReadResultVO markRead(String userId, ImMsgReadDto readDto);

    /**
     * 将 peerUserId/conversationId 统一解析为规范化会话ID (min_max)。
     * 两者都传时必须一致；只有 conversationId 时校验当前用户属于该会话。
     */
    ImConvResolveResultVO resolveConversationId(String userId, String peerUserId, String conversationId);

    /**
     * 清空该用户在某会话的历史 (服务端墓碑)，只影响当前用户自己的会话行
     */
    ImClearHistoryResultVO clearHistory(String userId, ImClearHistoryDto clearDto);

    /**
     * 撤回消息 (支持2分钟时间窗、只能撤回自己的消息、对端在线推/离线拉)
     */
    boolean revokeMessage(String userId, ImRevokeDto revokeDto);

    /**
     * 计算单聊标准化会话 ID (小ID_大ID 升序拼接)
     */
    String buildConversationId(String userId1, String userId2);

    /**
     * 获取下一个会话 sequence (Redis INCR 原子发号，带并发锁 DB 兜底)
     */
    Long getNextServerSeq(String conversationId);

    /**
     * 将 ImMessage 转换为 ImMessageVO
     */
    ImMessageVO toMessageVO(ImMessage message);
}
