package com.pb.main.im.controller;

import com.pb.main.common.controller.BaseController;
import com.pb.main.common.vo.ResultCode;
import com.pb.main.common.vo.ResultVO;
import com.pb.main.im.dto.ImClearHistoryDto;
import com.pb.main.im.dto.ImMsgReadDto;
import com.pb.main.im.dto.ImMsgSendDto;
import com.pb.main.im.dto.ImRevokeDto;
import com.pb.main.im.dto.ImSyncPullDto;
import com.pb.main.im.service.IMService;
import com.pb.main.im.vo.ImClearHistoryResultVO;
import com.pb.main.im.vo.ImConversationVO;
import com.pb.main.im.vo.ImConvResolveResultVO;
import com.pb.main.im.vo.ImMessageVO;
import com.pb.main.im.vo.ImMsgReadResultVO;
import com.pb.main.im.vo.ImMsgSendAckVO;
import com.pb.main.im.vo.ImSyncPullVO;
import com.pb.main.util.StringUtil;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * IM 业务 REST 控制器
 * 提供给客户端进行会话拉取、历史同步、已读上报、主动发消息及撤回
 */
@Slf4j
@RestController
@RequestMapping("/server/im-manage")
@Api(tags = "自研 IM 消息与会话管理")
public class ImManageController extends BaseController {

    @Autowired
    private IMService imService;

    private String getCurrentUserId() {
        return (String) request.getSession().getAttribute("currentUser");
    }

    @GetMapping("/conversations")
    @ApiOperation(value = "获取当前用户会话列表")
    public ResultVO<List<ImConversationVO>> getConversations() {
        String userId = getCurrentUserId();
        if (StringUtil.isEmpty(userId)) {
            return ResultVO.fail(ResultCode.RC13008);
        }
        List<ImConversationVO> list = this.imService.getConversationList(userId);
        return ResultVO.success(list);
    }

    @PostMapping("/sync-pull")
    @ApiOperation(value = "增量/离线同步拉取 (支持 hasMore 与 maxSeq)")
    public ResultVO<ImSyncPullVO> syncPull(@RequestBody ImSyncPullDto pullDto) {
        String userId = getCurrentUserId();
        if (StringUtil.isEmpty(userId)) {
            return ResultVO.fail(ResultCode.RC13008);
        }
        ImSyncPullVO vo = this.imService.syncPull(userId, pullDto);
        return ResultVO.success(vo);
    }

    @PostMapping("/pin")
    @ApiOperation(value = "会话置顶/取消置顶 (首选 peerUserId；兼容 conversationId)")
    public ResultVO pinConversation(@RequestParam(value = "peerUserId", required = false) String peerUserId,
                                   @RequestParam(value = "conversationId", required = false) String conversationId,
                                   @RequestParam(value = "isPinned", defaultValue = "true") Boolean isPinned) {
        String userId = getCurrentUserId();
        if (StringUtil.isEmpty(userId)) {
            return ResultVO.fail(ResultCode.RC13008);
        }
        ImConvResolveResultVO resolve = this.imService.resolveConversationId(userId, peerUserId, conversationId);
        if (!resolve.isSuccess()) {
            return ResultVO.fail(resolve.getCode(), resolve.getMsg());
        }
        boolean ok = this.imService.pinConversation(userId, resolve.getConversationId(), isPinned);
        return ok ? ResultVO.success() : ResultVO.fail(ResultCode.RC11002.getCode(), "置顶会话失败或越权访问");
    }

    @PostMapping("/delete-conversation")
    @ApiOperation(value = "删除会话 (首选 peerUserId；兼容 conversationId)")
    public ResultVO deleteConversationPost(@RequestParam(value = "peerUserId", required = false) String peerUserId,
                                          @RequestParam(value = "conversationId", required = false) String conversationId) {
        String userId = getCurrentUserId();
        if (StringUtil.isEmpty(userId)) {
            return ResultVO.fail(ResultCode.RC13008);
        }
        ImConvResolveResultVO resolve = this.imService.resolveConversationId(userId, peerUserId, conversationId);
        if (!resolve.isSuccess()) {
            return ResultVO.fail(resolve.getCode(), resolve.getMsg());
        }
        boolean ok = this.imService.deleteConversation(userId, resolve.getConversationId());
        return ok ? ResultVO.success() : ResultVO.fail(ResultCode.RC11002.getCode(), "删除会话失败或越权访问");
    }

    @PostMapping("/clear-history")
    @ApiOperation(value = "清空聊天记录 (服务端墓碑；仅影响当前用户)")
    public ResultVO<ImClearHistoryResultVO> clearHistory(@RequestBody ImClearHistoryDto clearDto) {
        String userId = getCurrentUserId();
        if (StringUtil.isEmpty(userId)) {
            return ResultVO.fail(ResultCode.RC13008);
        }
        ImClearHistoryResultVO result = this.imService.clearHistory(userId, clearDto);
        return result.isSuccess() ? ResultVO.success(result) : ResultVO.fail(result.getCode(), result.getMsg());
    }

    @DeleteMapping("/conversation/{conversationId}")
    @ApiOperation(value = "删除会话 (RESTful 路由)")
    public ResultVO deleteConversationRest(@PathVariable("conversationId") String conversationId) {
        return deleteConversationPost(null, conversationId);
    }

    @PostMapping("/history")
    @ApiOperation(value = "拉取单聊历史消息 (分页/增量，防 IDOR 越权)")
    public ResultVO<List<ImMessageVO>> getHistory(@RequestBody ImSyncPullDto pullDto) {
        String userId = getCurrentUserId();
        if (StringUtil.isEmpty(userId)) {
            return ResultVO.fail(ResultCode.RC13008);
        }
        List<ImMessageVO> list = this.imService.pullHistoryMessages(userId, pullDto);
        return ResultVO.success(list);
    }

    @PostMapping("/read")
    @ApiOperation(value = "标记会话已读 (readSeq>0；成功后会向对端下发 2009 已读通知)")
    public ResultVO markRead(@RequestBody ImMsgReadDto readDto) {
        String userId = getCurrentUserId();
        if (StringUtil.isEmpty(userId)) {
            return ResultVO.fail(ResultCode.RC13008);
        }
        ImMsgReadResultVO result = this.imService.markRead(userId, readDto);
        return result.isSuccess() ? ResultVO.success(result) : ResultVO.fail(result.getCode(), result.getMsg());
    }

    @PostMapping("/send")
    @ApiOperation(value = "REST 渠道发送消息 (兜底/备用，包含完整媒体字段与幂等校验)")
    public ResultVO<ImMsgSendAckVO> sendMessage(@RequestBody ImMsgSendDto sendDto) {
        String userId = getCurrentUserId();
        if (StringUtil.isEmpty(userId)) {
            return ResultVO.fail(ResultCode.RC13008);
        }
        if (sendDto == null) {
            sendDto = new ImMsgSendDto();
        }
        sendDto.setSenderId(userId);

        ImMsgSendAckVO ackVO = this.imService.sendPeerMessage(sendDto);
        return ResultVO.success(ackVO);
    }

    @PostMapping("/revoke")
    @ApiOperation(value = "撤回消息 (2分钟时间限制，仅限发送者)")
    public ResultVO revokeMessage(@RequestBody ImRevokeDto revokeDto) {
        String userId = getCurrentUserId();
        if (StringUtil.isEmpty(userId)) {
            return ResultVO.fail(ResultCode.RC13008);
        }
        boolean ok = this.imService.revokeMessage(userId, revokeDto);
        if (ok) {
            return ResultVO.success();
        } else {
            return ResultVO.fail(ResultCode.RC11002.getCode(), "撤回失败或消息不存在/已超过2分钟限制");
        }
    }
}
