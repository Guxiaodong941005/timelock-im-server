package com.pb.main.im.ws;

import com.alibaba.fastjson.JSONObject;
import com.pb.main.im.constant.IMCommand;
import com.pb.main.im.dto.ImMsgReadDto;
import com.pb.main.im.dto.ImMsgSendDto;
import com.pb.main.im.dto.ImRevokeDto;
import com.pb.main.im.dto.ImSyncPullDto;
import com.pb.main.im.protocol.IMPacket;
import com.pb.main.im.service.IMService;
import com.pb.main.im.session.SessionManager;
import com.pb.main.im.vo.ImMessageVO;
import com.pb.main.im.vo.ImMsgReadResultVO;
import com.pb.main.im.vo.ImSyncPullVO;
import com.pb.main.util.StringUtil;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.timeout.IdleStateEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * IM WebSocket 协议帧处理器 (Netty 8092 端口)
 * 对齐 iOS TLIMSocketClient 协议规范
 */
@Slf4j
@Component
@ChannelHandler.Sharable
public class IMWebSocketFrameHandler extends SimpleChannelInboundHandler<TextWebSocketFrame> {

    @Autowired
    private SessionManager sessionManager;

    @Autowired
    private IMService imService;

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, TextWebSocketFrame frame) {
        String text = frame.text();
        if (StringUtil.isEmpty(text)) {
            return;
        }

        try {
            JSONObject packet = JSONObject.parseObject(text);
            if (packet == null) {
                return;
            }

            Integer cmd = packet.getInteger("cmd");
            String seq = packet.getString("seq");
            if (seq == null) {
                seq = "";
            }
            JSONObject data = packet.getJSONObject("data");
            if (data == null) {
                data = new JSONObject();
            }

            if (cmd == null) {
                log.warn("收到缺少 cmd 的 IM WebSocket 帧");
                return;
            }

            switch (cmd) {
                case IMCommand.AUTH: // 1001: 鉴权
                    handleAuth(ctx, seq, data);
                    break;

                case IMCommand.HEARTBEAT: // 1003: 心跳保活
                    handleHeartbeat(ctx, seq);
                    break;

                case IMCommand.MSG_SEND: // 2001: 发送单聊消息
                    handleMsgSend(ctx, seq, data);
                    break;

                case IMCommand.MSG_PUSH_ACK: // 2004: 客户端接收确认
                    handleMsgPushAck(ctx, seq, data);
                    break;

                case IMCommand.MSG_READ: // 2005: 已读回执
                    handleMsgRead(ctx, seq, data);
                    break;

                case IMCommand.MSG_REVOKE: // 2007: 消息撤回
                    handleMsgRevoke(ctx, seq, data);
                    break;

                case IMCommand.SYNC_PULL: // 3001: 同步拉取历史消息
                    handleSyncPull(ctx, seq, data);
                    break;

                default:
                    log.warn("收到未知 IM 命令字 cmd: {}", cmd);
                    break;
            }
        } catch (Exception e) {
            log.error("解析 IM WebSocket 帧异常: {}", e.getMessage());
        }
    }

    /**
     * 1001 AUTH 处理
     */
    private void handleAuth(ChannelHandlerContext ctx, String seq, JSONObject data) {
        String userId = data.getString("userId");
        String token = data.getString("token");
        String deviceToken = data.getString("deviceToken");
        String devicePlatform = data.getString("devicePlatform");
        String pushChannel = data.getString("pushChannel");

        // 同一连接允许重复 AUTH (重新绑定 deviceToken)，但不允许中途换账号：否则旧账号的路由仍指向本连接
        String boundUserId = sessionManager.getUserIdByChannel(ctx.channel());
        if (StringUtil.isNotEmpty(boundUserId) && !boundUserId.equals(userId)) {
            log.warn("IM Netty 连接已绑定用户 [{}]，拒绝切换为 [{}]", boundUserId, userId);
            IMPacket<Object> ack = IMPacket.fail(IMCommand.AUTH_ACK, seq, 1004, "连接已绑定其他账号，请重新建立连接");
            ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)))
                    .addListener(ChannelFutureListener.CLOSE);
            return;
        }

        boolean valid = imService.verifyToken(userId, token);
        if (valid) {
            sessionManager.bindNettySession(userId, ctx.channel(), deviceToken, devicePlatform, pushChannel);
            Map<String, Object> ackData = new HashMap<>();
            ackData.put("userId", userId);
            ackData.put("apnsEnvironment", imService.apnsEnvironmentFor(userId, deviceToken));
            IMPacket<Map<String, Object>> ack = IMPacket.success(IMCommand.AUTH_ACK, seq, ackData);
            ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
            log.info("IM Netty 用户 [{}] 鉴权绑定成功", userId);
        } else {
            log.warn("IM Netty 用户 [{}] 鉴权失败，即将断开连接", userId);
            IMPacket<Object> ack = IMPacket.fail(IMCommand.AUTH_ACK, seq, 1004, "Token 校验失败 (AUTH_FAIL)");
            ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)))
                    .addListener(ChannelFutureListener.CLOSE);
        }
    }

    /**
     * 1003 HEARTBEAT 处理
     */
    private void handleHeartbeat(ChannelHandlerContext ctx, String seq) {
        sessionManager.touchActive(sessionManager.getUserIdByChannel(ctx.channel()));
        IMPacket<Map<String, Object>> ack = IMPacket.success(IMCommand.HEARTBEAT_ACK, seq, Collections.emptyMap());
        ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
    }

    /**
     * 2001 MSG_SEND 处理
     */
    private void handleMsgSend(ChannelHandlerContext ctx, String seq, JSONObject data) {
        String userId = sessionManager.getUserIdByChannel(ctx.channel());
        if (StringUtil.isEmpty(userId)) {
            IMPacket<Object> ack = IMPacket.fail(IMCommand.MSG_SEND_ACK, seq, 401, "尚未鉴权");
            ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
            return;
        }

        ImMsgSendDto sendDto = data.toJavaObject(ImMsgSendDto.class);
        if (sendDto == null) {
            sendDto = new ImMsgSendDto();
        }
        sendDto.setSenderId(userId);

        imService.processNettyMessage(ctx.channel(), seq, sendDto);
    }

    /**
     * 2004 MSG_PUSH_ACK 处理
     */
    private void handleMsgPushAck(ChannelHandlerContext ctx, String seq, JSONObject data) {
        String receiverId = sessionManager.getUserIdByChannel(ctx.channel());
        if (StringUtil.isNotEmpty(receiverId)) {
            imService.acknowledgePush(receiverId, data.getString("msgId"));
        }
    }

    /**
     * 2005 MSG_READ 处理：2006 ACK 仅回给上报者；2009 通知由 service 内部下发给消息发送方
     */
    private void handleMsgRead(ChannelHandlerContext ctx, String seq, JSONObject data) {
        String userId = sessionManager.getUserIdByChannel(ctx.channel());
        if (StringUtil.isEmpty(userId)) {
            IMPacket<Object> ack = IMPacket.fail(IMCommand.MSG_READ_ACK, seq, 401, "尚未鉴权");
            ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
            return;
        }

        ImMsgReadDto readDto = data.toJavaObject(ImMsgReadDto.class);
        if (readDto == null) {
            IMPacket<Object> ack = IMPacket.fail(IMCommand.MSG_READ_ACK, seq, 400, "参数非法");
            ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
            return;
        }

        ImMsgReadResultVO result = imService.markRead(userId, readDto);
        if (result.isSuccess()) {
            Map<String, Object> ackData = new HashMap<>();
            ackData.put("conversationId", result.getConversationId());
            ackData.put("peerUserId", result.getPeerUserId());
            ackData.put("readerId", result.getReaderId());
            ackData.put("readSeq", result.getReadSeq());
            IMPacket<Map<String, Object>> ack = IMPacket.success(IMCommand.MSG_READ_ACK, seq, ackData);
            ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
        } else {
            IMPacket<Object> ack = IMPacket.fail(IMCommand.MSG_READ_ACK, seq, result.getCode(), result.getMsg());
            ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
        }
    }

    /**
     * 2007 MSG_REVOKE 处理
     */
    private void handleMsgRevoke(ChannelHandlerContext ctx, String seq, JSONObject data) {
        String userId = sessionManager.getUserIdByChannel(ctx.channel());
        if (StringUtil.isEmpty(userId)) {
            IMPacket<Object> ack = IMPacket.fail(IMCommand.MSG_REVOKE_ACK, seq, 401, "尚未鉴权");
            ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
            return;
        }

        ImRevokeDto revokeDto = data != null ? data.toJavaObject(ImRevokeDto.class) : null;
        if (revokeDto != null) {
            boolean ok = imService.revokeMessage(userId, revokeDto);
            if (ok) {
                IMPacket<Map<String, Object>> ack = IMPacket.success(IMCommand.MSG_REVOKE_ACK, seq, Collections.emptyMap());
                ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
            } else {
                IMPacket<Object> ack = IMPacket.fail(IMCommand.MSG_REVOKE_ACK, seq, 400, "撤回失败或已超过2分钟限制");
                ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
            }
        }
    }

    /**
     * 3001 SYNC_PULL 处理
     */
    private void handleSyncPull(ChannelHandlerContext ctx, String seq, JSONObject data) {
        String userId = sessionManager.getUserIdByChannel(ctx.channel());
        if (StringUtil.isEmpty(userId)) {
            IMPacket<Object> ack = IMPacket.fail(IMCommand.SYNC_PULL_ACK, seq, 401, "尚未鉴权");
            ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
            return;
        }

        ImSyncPullDto pullDto = data.toJavaObject(ImSyncPullDto.class);
        if (pullDto == null) {
            pullDto = new ImSyncPullDto();
        }

        ImSyncPullVO syncResult = imService.syncPull(userId, pullDto);
        IMPacket<ImSyncPullVO> ack = IMPacket.success(IMCommand.SYNC_PULL_ACK, seq, syncResult);
        ctx.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ack)));
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
        if (evt instanceof IdleStateEvent) {
            log.info("IM 连接空闲超时断开: {}", ctx.channel().remoteAddress());
            ctx.close();
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        sessionManager.unbindNettySession(ctx.channel());
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.warn("IM Channel 发生异常: {}, remoteAddress: {}", cause.getMessage(), ctx.channel().remoteAddress());
        ctx.close();
    }
}
