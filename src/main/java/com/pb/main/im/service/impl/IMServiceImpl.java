package com.pb.main.im.service.impl;

import com.alibaba.fastjson.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.CollectionUtils;
import com.pb.main.app.service.RedisService;
import com.pb.main.common.exception.PbException;
import com.pb.main.data.entity.TbBlackUser;
import com.pb.main.data.entity.TbUser;
import com.pb.main.data.service.ITbBlackUserService;
import com.pb.main.data.service.ITbUserService;
import com.pb.main.im.constant.IMCommand;
import com.pb.main.im.constant.IMMessageType;
import com.pb.main.im.dto.ImClearHistoryDto;
import com.pb.main.im.dto.ImMsgReadDto;
import com.pb.main.im.dto.ImMsgSendDto;
import com.pb.main.im.dto.ImRevokeDto;
import com.pb.main.im.dto.ImSyncPullDto;
import com.pb.main.im.entity.ImConversation;
import com.pb.main.im.entity.ImMessage;
import com.pb.main.im.mapper.ImConversationMapper;
import com.pb.main.im.mapper.ImMessageMapper;
import com.pb.main.im.protocol.IMPacket;
import com.pb.main.im.push.ApnsPushService;
import com.pb.main.im.push.ImPushRouter;
import com.pb.main.im.service.IMService;
import com.pb.main.im.service.ImPersistenceService;
import com.pb.main.im.service.ImSeqConflictException;
import com.pb.main.im.session.SessionManager;
import com.pb.main.im.vo.ImClearHistoryResultVO;
import com.pb.main.im.vo.ImConversationVO;
import com.pb.main.im.vo.ImConvResolveResultVO;
import com.pb.main.im.vo.ImMessageVO;
import com.pb.main.im.vo.ImMsgReadResultVO;
import com.pb.main.im.vo.ImMsgSendAckVO;
import com.pb.main.im.vo.ImPersistResult;
import com.pb.main.im.vo.ImSyncPullVO;
import com.pb.main.util.JwtUtil;
import com.pb.main.util.SensitiveWordFilter;
import com.pb.main.util.StringUtil;
import io.netty.channel.Channel;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * IM 核心业务服务实现类
 */
@Slf4j
@Service
public class IMServiceImpl implements IMService {

    public static final String SYS_USER_ID = "SYSTEM";

    @Autowired
    private ImMessageMapper messageMapper;

    @Autowired
    private ImConversationMapper conversationMapper;

    @Autowired
    private ImPersistenceService imPersistenceService;

    @Autowired
    private SessionManager sessionManager;

    @Autowired
    private RedisService redisService;

    @Autowired(required = false)
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private ITbUserService userService;

    @Autowired
    private ITbBlackUserService blackUserService;

    @Autowired
    private ApnsPushService apnsPushService;
    @Autowired
    private ImPushRouter imPushRouter;

    @Autowired
    @Qualifier("taskScheduler")
    private TaskScheduler taskScheduler;

    private static final long PUSH_ACK_TIMEOUT_MS = 5_000L;

    @Value("${qiniu.domain:}")
    private String qiniuDomain;

    @Value("${im.message.retention-days:7}")
    private int retentionDays = 7;

    /**
     * 轻量级敏感词/涉黄涉恐关键字过滤器
     */
    private volatile SensitiveWordFilter sensitiveWordFilter;

    private static final Set<String> DEFAULT_SENSITIVE_WORDS = new HashSet<>(Arrays.asList(
            "涉黄", "涉恐", "枪支", "弹药", "冰毒", "海洛因", "色情", "买春", "卖淫", "法轮功",
            "暴恐", "反共", "办假证", "炸弹", "恐怖袭击", "毒品", "代孕", "洗钱", "赌博"
    ));

    private void initSensitiveWordFilterIfNeeded() {
        if (this.sensitiveWordFilter == null) {
            synchronized (this) {
                if (this.sensitiveWordFilter == null) {
                    Set<String> words = new HashSet<>(DEFAULT_SENSITIVE_WORDS);
                    try {
                        if (redisService != null) {
                            List<String> redisKeywords = (List) redisService.getValue("KEYWORD");
                            if (CollectionUtils.isNotEmpty(redisKeywords)) {
                                words.addAll(redisKeywords);
                            }
                            List<String> filterWords = (List) redisService.getValue("FILTER_WORD");
                            if (CollectionUtils.isNotEmpty(filterWords)) {
                                words.addAll(filterWords);
                            }
                        }
                    } catch (Exception e) {
                        log.warn("加载 Redis 敏感词异常，使用默认词库: {}", e.getMessage());
                    }
                    this.sensitiveWordFilter = new SensitiveWordFilter(words);
                }
            }
        }
    }

    /**
     * 对文本内容进行敏感词过滤，命中敏感词替换为 ***
     */
    public String filterSensitiveWords(String text) {
        if (StringUtil.isEmpty(text)) {
            return text;
        }
        initSensitiveWordFilterIfNeeded();
        if (this.sensitiveWordFilter == null) {
            return text;
        }
        List<Map.Entry<String, Integer>> hits = this.sensitiveWordFilter.findAllSensitiveWords(text);
        if (CollectionUtils.isEmpty(hits)) {
            return text;
        }
        String result = text;
        for (Map.Entry<String, Integer> entry : hits) {
            String word = entry.getKey();
            if (StringUtil.isNotEmpty(word)) {
                result = result.replaceAll("(?i)" + Pattern.quote(word), "***");
            }
        }
        return result;
    }

    /**
     * 发号器并发锁 (DB 兜底时使用)
     */
    private final ConcurrentHashMap<String, Object> convLocks = new ConcurrentHashMap<>();

    /**
     * Redis Lua 原子发号脚本：
     * 若 key 不存在，先用 DB 最大 seq 初始化，再执行 INCR；若存在直接执行 INCR。
     */
    private static final String INCR_SEQ_LUA =
            "if redis.call('EXISTS', KEYS[1]) == 0 then\n" +
            "    redis.call('SET', KEYS[1], ARGV[1])\n" +
            "end\n" +
            "return redis.call('INCR', KEYS[1])";

    /**
     * 热路径发号脚本：key 已存在直接 INCR；不存在返回 -1，由调用方查库取下界后再走 {@link #INCR_SEQ_LUA}。
     * 避免每次发送都 SELECT MAX。
     */
    private static final String INCR_SEQ_IF_EXISTS_LUA =
            "if redis.call('EXISTS', KEYS[1]) == 1 then\n" +
            "    return redis.call('INCR', KEYS[1])\n" +
            "end\n" +
            "return -1";

    /** 文本消息长度上限 (字符) */
    public static final int TEXT_MAX_LENGTH = 5000;

    private static final String SYS_USER_NAME = "系统通知";

    /**
     * 幂等 key CAS 释放脚本：仅当 value 等于本请求 owner token 时才删除，允许同 clientMsgId 重试
     */
    private static final String RELEASE_DEDUP_LUA =
            "if redis.call('GET', KEYS[1]) == ARGV[1] then\n" +
            "    return redis.call('DEL', KEYS[1])\n" +
            "else\n" +
            "    return 0\n" +
            "end";

    /** ext 序列化长度上限 (16 KiB) */
    private static final int EXT_MAX_JSON_LENGTH = 16 * 1024;

    /** 引用快照原文截断长度 */
    private static final int REPLY_SNAPSHOT_MAX_LENGTH = 200;

    /** 视频消息时长上限 (秒) */
    private static final int VIDEO_MAX_DURATION_SECONDS = 600;

    private static final String EXT_KEY_REPLY_MSG_ID = "reply_msg_id";
    private static final String EXT_KEY_REPLY_AVAILABLE = "reply_available";
    private static final String EXT_KEY_REPLY_TEXT = "reply_text";
    private static final String EXT_KEY_REPLY_SENDER_ID = "reply_sender_id";

    /**
     * 校验 Token 鉴权 (复用现有 JwtUtil 与 Redis Token 逻辑)
     */
    @Override
    public boolean verifyToken(String userId, String token) {
        if (StringUtil.isEmpty(userId) || StringUtil.isEmpty(token)) {
            return false;
        }

        try {
            if (!JwtUtil.verify(token)) {
                log.warn("IM 鉴权失败: JWT 签名验证不通过, userId: {}", userId);
                return false;
            }

            String tokenUserId = JwtUtil.getId(token);
            if (!userId.equals(tokenUserId)) {
                log.warn("IM 鉴权失败: Token 中的 userId [{}] 与请求 userId [{}] 不一致", tokenUserId, userId);
                return false;
            }

            Object cachedToken = this.redisService.getValue(userId);
            if (cachedToken == null || !token.equals(String.valueOf(cachedToken))) {
                log.warn("IM 鉴权失败: Redis 中 Token 已失效或不匹配, userId: {}", userId);
                return false;
            }

            return true;
        } catch (Exception e) {
            log.error("IM 校验 Token 出现异常: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 计算单聊标准化会话 ID (小ID_大ID 升序拼接)
     */
    public static String buildConversationIdStatic(String userId1, String userId2) {
        if (userId1 == null) userId1 = "";
        if (userId2 == null) userId2 = "";
        return userId1.compareTo(userId2) < 0 ? userId1 + "_" + userId2 : userId2 + "_" + userId1;
    }

    @Override
    public String buildConversationId(String userId1, String userId2) {
        return buildConversationIdStatic(userId1, userId2);
    }

    /**
     * 会话 seq 下界：max(消息表 MAX(server_seq), 会话表 MAX(read_seq, cleared_before_seq))。
     * 消息被保留期清理 + Redis key 丢失后，仅凭消息表会让 seq 回退到已读/清空游标之下，
     * 导致新消息被墓碑过滤、已读无法推进，因此必须把会话表游标也算进下界。
     */
    long resolveSeqFloor(String conversationId) {
        Long msgMax = this.messageMapper.selectMaxSeqByConversationId(conversationId);
        long floor = (msgMax != null && msgMax > 0) ? msgMax : 0L;

        Long convFloor = null;
        String[] parts = conversationId == null ? new String[0] : conversationId.split("_");
        if (parts.length == 2) {
            // 命中 uk_user_conv (user_id, conversation_id)，避免全表扫描
            convFloor = this.conversationMapper.selectSeqFloorByUsers(conversationId, parts[0], parts[1]);
        } else {
            convFloor = this.conversationMapper.selectSeqFloorByConversationId(conversationId);
        }
        if (convFloor != null && convFloor > floor) {
            floor = convFloor;
        }
        return floor;
    }

    private static String seqKey(String conversationId) {
        return "im:conv:" + conversationId + ":seq";
    }

    /**
     * 获取下一个会话 sequence (Redis INCR 原子发号，带并发锁 DB 兜底)
     */
    @Override
    public Long getNextServerSeq(String conversationId) {
        String seqKey = seqKey(conversationId);
        try {
            if (stringRedisTemplate != null) {
                // 热路径：key 存在时不查库
                DefaultRedisScript<Long> fast = new DefaultRedisScript<>();
                fast.setScriptText(INCR_SEQ_IF_EXISTS_LUA);
                fast.setResultType(Long.class);
                Long seq = stringRedisTemplate.execute(fast, Collections.singletonList(seqKey));
                if (seq != null && seq > 0) {
                    return seq;
                }

                // key 缺失：以 DB 下界初始化后再 INCR (并发下由 Lua 保证只初始化一次)
                long initialVal = resolveSeqFloor(conversationId);
                DefaultRedisScript<Long> seed = new DefaultRedisScript<>();
                seed.setScriptText(INCR_SEQ_LUA);
                seed.setResultType(Long.class);
                seq = stringRedisTemplate.execute(seed, Collections.singletonList(seqKey), String.valueOf(initialVal));
                if (seq != null && seq > 0) {
                    return seq;
                }
            }
        } catch (Exception e) {
            log.warn("Redis 发号器异常，切换至 DB 兜底发号. conversationId: {}, err: {}", conversationId, e.getMessage());
        }

        // DB 兜底：并发保护锁 (跨节点并发由 uk_conv_seq + 持久化冲突异常兜底)
        Object lock = convLocks.computeIfAbsent(conversationId, k -> new Object());
        synchronized (lock) {
            return resolveSeqFloor(conversationId) + 1L;
        }
    }

    /**
     * seq 冲突后丢弃 Redis 发号 key，让下一次发送按 DB 下界重新初始化 (自愈陈旧/回退的发号器)
     */
    private void resetSeqKey(String conversationId) {
        if (stringRedisTemplate == null) {
            return;
        }
        try {
            stringRedisTemplate.delete(seqKey(conversationId));
        } catch (Exception e) {
            log.warn("重置会话发号 key 失败: conversationId={}, err={}", conversationId, e.getMessage());
        }
    }

    /**
     * 媒体地址补全：允许客户端上送七牛相对 key (uploadPic 返回的文件名)，统一落库为完整 URL。
     * 已是 http/https 或未配置 qiniu.domain 时保持原值。
     */
    String completeMediaUrl(String mediaUrl) {
        if (StringUtil.isEmpty(mediaUrl)) {
            return mediaUrl;
        }
        String url = mediaUrl.trim();
        if (url.isEmpty() || url.startsWith("http://") || url.startsWith("https://")) {
            return url;
        }
        if (StringUtil.isEmpty(qiniuDomain) || qiniuDomain.trim().isEmpty()) {
            return url;
        }
        String domain = qiniuDomain.trim();
        while (domain.endsWith("/")) {
            domain = domain.substring(0, domain.length() - 1);
        }
        while (url.startsWith("/")) {
            url = url.substring(1);
        }
        return domain + "/" + url;
    }

    private static ImMsgSendAckVO buildAck(ImMessage message) {
        return ImMsgSendAckVO.builder()
                .clientMsgId(message.getClientMsgId())
                .msgId(message.getMsgId())
                .serverSeq(message.getServerSeq())
                .timestamp(message.getCreatedAt())
                .mediaUrl(StringUtil.isNotEmpty(message.getMediaUrl()) ? message.getMediaUrl() : null)
                .build();
    }

    /**
     * 内部发送结果包装类
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    private static class SendResult {
        private boolean success;
        private int code;
        private String msg;
        private ImMsgSendAckVO ackVO;

        public static SendResult ok(ImMsgSendAckVO ackVO) {
            return new SendResult(true, 0, "success", ackVO);
        }

        public static SendResult fail(int code, String msg) {
            return new SendResult(false, code, msg, null);
        }
    }

    /**
     * 核心单聊发送逻辑 (校验 -> 幂等 -> 事务落库提交 -> 下行 PUSH -> 组装 ACK)
     */
    private SendResult doSendMessage(String senderId, ImMsgSendDto sendDto) {
        if (StringUtil.isEmpty(senderId)) {
            return SendResult.fail(401, "未鉴权或登录已失效");
        }

        if (sendDto == null) {
            return SendResult.fail(400, "消息参数不能为空");
        }

        // 1. 校验发送方身份，禁止普通客户端发送 SYSTEM 伪造系统消息
        boolean isSystemSender = SYS_USER_ID.equalsIgnoreCase(senderId);
        if (!isSystemSender) {
            if (sendDto.getMsgType() != null && sendDto.getMsgType() == IMMessageType.SYSTEM) {
                log.warn("防伪造系统消息拦截: 普通用户 [{}] 尝试发送 SYSTEM 消息类型", senderId);
                return SendResult.fail(403, "普通客户端禁止发送系统消息");
            }
            if (SYS_USER_ID.equalsIgnoreCase(sendDto.getSenderId())) {
                log.warn("防伪造系统消息拦截: 普通用户 [{}] 尝试伪造 senderId 为 SYSTEM", senderId);
                return SendResult.fail(403, "禁止伪造系统身份发送消息");
            }
        }
        sendDto.setSenderId(senderId);

        String receiverId = sendDto.getReceiverId();
        if (StringUtil.isEmpty(receiverId)) {
            return SendResult.fail(400, "接收方ID不能为空");
        }

        // 自聊保护：禁止自己给自己发送消息
        if (senderId.equals(receiverId)) {
            return SendResult.fail(400, "不能给自己发送消息");
        }

        // 2. 针对非文本类消息与文本消息进行基础参数合法性校验及敏感词过滤
        int msgType = sendDto.getMsgType() != null ? sendDto.getMsgType() : IMMessageType.TEXT;
        sendDto.setMsgType(msgType);
        switch (msgType) {
            case IMMessageType.TEXT:
                if (StringUtil.isEmpty(sendDto.getContent()) || sendDto.getContent().trim().isEmpty()) {
                    return SendResult.fail(400, "文本消息内容不能为空");
                }
                if (sendDto.getContent().length() > TEXT_MAX_LENGTH) {
                    return SendResult.fail(400, "文本消息过长，最多 " + TEXT_MAX_LENGTH + " 字");
                }
                // 敏感词/涉黄涉恐关键字过滤：命中替换为 ***
                sendDto.setContent(filterSensitiveWords(sendDto.getContent()));
                break;
            case IMMessageType.IMAGE:
                String imgUrl = StringUtil.isNotEmpty(sendDto.getMediaUrl()) ? sendDto.getMediaUrl() : sendDto.getContent();
                if (StringUtil.isEmpty(imgUrl) || imgUrl.trim().isEmpty()) {
                    return SendResult.fail(400, "图片消息缺少有效媒体地址");
                }
                sendDto.setMediaUrl(completeMediaUrl(imgUrl));
                if (StringUtil.isEmpty(sendDto.getContent())) {
                    sendDto.setContent("[图片]");
                }
                break;
            case IMMessageType.VOICE:
                String voiceUrl = StringUtil.isNotEmpty(sendDto.getMediaUrl()) ? sendDto.getMediaUrl() : sendDto.getContent();
                if (StringUtil.isEmpty(voiceUrl) || voiceUrl.trim().isEmpty()) {
                    return SendResult.fail(400, "语音消息缺少有效媒体地址");
                }
                sendDto.setMediaUrl(completeMediaUrl(voiceUrl));
                if (sendDto.getMediaDuration() == null || sendDto.getMediaDuration() <= 0) {
                    return SendResult.fail(400, "语音消息时长必须大于0");
                }
                if (StringUtil.isEmpty(sendDto.getContent())) {
                    sendDto.setContent("[语音]");
                }
                break;
            case IMMessageType.VIDEO:
                // content 仅是「[视频]」摘要，不得作为绕过 mediaUrl 校验的替代值
                String videoUrl = sendDto.getMediaUrl();
                if (StringUtil.isEmpty(videoUrl) || videoUrl.trim().isEmpty()
                        || !(videoUrl.startsWith("http://") || videoUrl.startsWith("https://"))) {
                    return SendResult.fail(400, "视频消息缺少合法的 http/https 媒体地址");
                }
                sendDto.setMediaUrl(videoUrl.trim());
                if (sendDto.getMediaDuration() == null || sendDto.getMediaDuration() <= 0
                        || sendDto.getMediaDuration() > VIDEO_MAX_DURATION_SECONDS) {
                    return SendResult.fail(400, "视频时长必须在 1~" + VIDEO_MAX_DURATION_SECONDS + " 秒之间");
                }
                if ((sendDto.getMediaWidth() != null && sendDto.getMediaWidth() <= 0)
                        || (sendDto.getMediaHeight() != null && sendDto.getMediaHeight() <= 0)) {
                    return SendResult.fail(400, "视频宽高若提供必须均大于0");
                }
                if (StringUtil.isEmpty(sendDto.getContent())) {
                    sendDto.setContent("[视频]");
                }
                break;
            case IMMessageType.PLAN_CARD:
                if (StringUtil.isEmpty(sendDto.getPlanId()) || sendDto.getPlanId().trim().isEmpty()) {
                    return SendResult.fail(400, "计划卡片缺少关联计划ID");
                }
                if (StringUtil.isEmpty(sendDto.getPlanTitle())) {
                    sendDto.setPlanTitle("锁定计划");
                } else {
                    sendDto.setPlanTitle(filterSensitiveWords(sendDto.getPlanTitle()));
                }
                if (StringUtil.isEmpty(sendDto.getContent())) {
                    sendDto.setContent("[计划卡片]");
                }
                break;
            case IMMessageType.SYSTEM:
                if (StringUtil.isEmpty(sendDto.getContent()) || sendDto.getContent().trim().isEmpty()) {
                    return SendResult.fail(400, "系统消息内容不能为空");
                }
                break;
            case IMMessageType.REVOKE:
                return SendResult.fail(400, "撤回消息不能通过发送接口发起，请使用撤回接口");
            default:
                return SendResult.fail(400, "不支持的消息类型: " + msgType);
        }

        // 接收方存在性校验
        if (!SYS_USER_ID.equals(receiverId)) {
            TbUser receiver = this.userService.getById(receiverId);
            if (receiver == null) {
                return SendResult.fail(404, "接收方用户不存在");
            }
        }

        // 黑名单校验 (发送方被接收方拉黑则禁止发送)
        if (!SYS_USER_ID.equals(senderId)) {
            TbBlackUser blackUser = this.blackUserService.findByUserIdAndBlackUserId(receiverId, senderId);
            if (blackUser != null) {
                log.warn("用户 [{}] 已被用户 [{}] 拉黑，消息发送拦截", senderId, receiverId);
                return SendResult.fail(403, "已被对方加入黑名单");
            }
        }

        String clientMsgId = sendDto.getClientMsgId();
        if (StringUtil.isEmpty(clientMsgId)) {
            clientMsgId = UUID.randomUUID().toString().replace("-", "");
            sendDto.setClientMsgId(clientMsgId);
        }

        String convId = buildConversationId(senderId, receiverId);

        // ext 规范化：非字典当空、剔除 local_* 键、引用由服务端重签、超限 400
        Map<String, Object> normalizedExt;
        try {
            normalizedExt = normalizeExt(sendDto.getExt());
            normalizedExt = normalizeReplyExt(normalizedExt, convId);
        } catch (PbException pe) {
            return SendResult.fail(pe.getCode(), pe.getMsg());
        }
        sendDto.setExt(normalizedExt);

        // 客户端指纹幂等去重：value 使用本请求 owner token (不再是固定 "1")，失败后仅允本人释放
        String dedupKey = "im:msg:dedup:" + senderId + ":" + clientMsgId;
        String ownerToken = UUID.randomUUID().toString().replace("-", "");
        boolean redisUsable = stringRedisTemplate != null;
        boolean acquiredDedup;
        if (!redisUsable) {
            // Redis 不可用：依靠 DB 唯一约束 (INSERT IGNORE) 作为最终防重线
            acquiredDedup = true;
        } else {
            try {
                Boolean isNew = stringRedisTemplate.opsForValue().setIfAbsent(dedupKey, ownerToken, 5, TimeUnit.MINUTES);
                acquiredDedup = Boolean.TRUE.equals(isNew);
            } catch (Exception e) {
                log.warn("Redis 幂等防重异常，降级为 DB 唯一约束防重: {}", e.getMessage());
                redisUsable = false;
                acquiredDedup = true;
            }
        }

        // 检查数据库是否已存在该 (sender_id, client_msg_id)
        QueryWrapper<ImMessage> q = new QueryWrapper<>();
        q.eq("sender_id", senderId).eq("client_msg_id", clientMsgId).last("LIMIT 1");
        ImMessage exist = this.messageMapper.selectOne(q);
        if (exist != null) {
            log.info("检测到重复消息发送，返回已有 ACK: senderId={}, clientMsgId={}", senderId, clientMsgId);
            ImMsgSendAckVO ackVO = buildAck(exist);
            ackVO.setClientMsgId(clientMsgId);
            return SendResult.ok(ackVO);
        }
        if (!acquiredDedup) {
            // 并发竞态：同一 clientMsgId 正在被另一请求处理中，且 DB 还查不到 -> 返回可重试错误，绝不继续发号/落库
            log.warn("幂等竞态拦截: senderId={}, clientMsgId={} 正在由其他请求处理", senderId, clientMsgId);
            return SendResult.fail(409, "同一消息正在处理中，请稍后重试 (retryAfterMs=500)");
        }

        Long serverSeq = getNextServerSeq(convId);

        // 事务落库持久化 (调用独立 @Service，确保事务在返回前已完全 COMMIT)
        ImPersistResult persistResult;
        try {
            persistResult = this.imPersistenceService.persistMessageAndConversations(senderId, sendDto, serverSeq);
        } catch (ImSeqConflictException sce) {
            // 撞了 uk_conv_seq：发号器陈旧/并发兜底冲突。绝不能回假成功；重置发号器并让客户端带同一 clientMsgId 重试
            log.warn("IM 消息 seq 冲突，已重置发号器: convId={}, serverSeq={}, senderId={}", convId, serverSeq, senderId);
            resetSeqKey(convId);
            releaseDedupKeyIfOwner(dedupKey, ownerToken, redisUsable);
            return SendResult.fail(500, "消息保存失败，请重试");
        } catch (Exception e) {
            log.error("持久化 IM 消息异常: senderId={}, receiverId={}, err={}", senderId, receiverId, e.getMessage(), e);
            // 当前 owner 释放 dedup key (CAS)，允许同 clientMsgId 重试
            releaseDedupKeyIfOwner(dedupKey, ownerToken, redisUsable);
            return SendResult.fail(500, "消息保存失败");
        }

        ImMessage message = persistResult.getMessage();
        if (!persistResult.isCreated()) {
            // 幂等命中已有记录 (并发另一侧先落库)：只返已有 ACK，绝不重复更新会话 / 重复 PUSH
            return SendResult.ok(buildAck(message));
        }

        // 持久化成功：dedup key 改为 DONE:<msgId>，保留短 TTL 吸收客户端重复提交
        if (redisUsable) {
            try {
                stringRedisTemplate.opsForValue().set(dedupKey, "DONE:" + message.getMsgId(), 5, TimeUnit.MINUTES);
            } catch (Exception e) {
                log.warn("幂等 DONE 标记写入失败 (不影响主流程): {}", e.getMessage());
            }
        }

        // 持久化并成功提交后，执行下行 PUSH 给接收方 (全部多端与跨节点，若离线走 APNs)
        ImMessageVO pushMsgVO = toMessageVO(message);
        if (StringUtil.isNotEmpty(sendDto.getSenderName())) {
            pushMsgVO.setSenderName(sendDto.getSenderName());
        }
        if (StringUtil.isNotEmpty(sendDto.getSenderAvatar())) {
            pushMsgVO.setSenderAvatar(sendDto.getSenderAvatar());
        }

        IMPacket<ImMessageVO> pushPacket = IMPacket.success(IMCommand.MSG_PUSH, "0", pushMsgVO);
        // 写入 socket 或命中 Redis 在线标记均不代表已经送达。先登记，避免快速 ACK 先于登记到达。
        String pendingToken = registerPendingPush(receiverId, message.getMsgId());
        boolean sent = sessionManager.sendPacket(receiverId, pushPacket);
        if (!sent) {
            // 离线：按设备绑定路由到 APNs 或国内厂商通道。
            // 无任何可用推送通路时跳过，避免为无绑定设备白查一次未读总数。
            if (imPushRouter.isOfflinePushAvailable(receiverId)) {
                imPushRouter.sendOfflinePush(receiverId, "新消息通知", buildPushBodySummary(message.getMsgType(), message.getContent()),
                        message.getConversationId(), resolvePushBadge(receiverId));
            }
        } else if (pendingToken != null) {
            schedulePushFallback(message, pendingToken);
        }

        // 构造当前连接的 ACK 数据 (无需向发送方 PUSH)
        return SendResult.ok(buildAck(message));
    }

    @Override
    public String apnsEnvironmentFor(String userId, String deviceToken) {
        if (!apnsPushService.isClientAvailable() || deviceToken == null || deviceToken.length() < 32
                || !deviceToken.equals(sessionManager.getDeviceToken(userId))) {
            return "unavailable";
        }
        return apnsPushService.getEnvironment();
    }

    private static String pendingPushKey(String receiverId, String msgId) {
        return "im:push:pending:" + receiverId + ":" + msgId;
    }

    private String registerPendingPush(String receiverId, String msgId) {
        if (stringRedisTemplate == null || !imPushRouter.isOfflinePushAvailable(receiverId)) return null;
        String token = sessionManager.getDeviceToken(receiverId);
        if (StringUtil.isEmpty(token)) return null;
        try {
            // Redis 仅保存短期标记，跨节点的 2004 可直接取消补推。异常退出也会自动清理。
            stringRedisTemplate.opsForValue().set(pendingPushKey(receiverId, msgId), "1", 30, TimeUnit.SECONDS);
            return token;
        } catch (Exception e) {
            log.warn("登记 IM 推送回执失败: msgId={}, err={}", msgId, e.getMessage());
            return null;
        }
    }

    @Override
    public void acknowledgePush(String receiverId, String msgId) {
        if (stringRedisTemplate == null || StringUtil.isEmpty(receiverId) || StringUtil.isEmpty(msgId)
                || msgId.length() > 64 || msgId.contains(":")) return;
        try {
            stringRedisTemplate.delete(pendingPushKey(receiverId, msgId));
        } catch (Exception e) {
            log.warn("取消 IM 补推失败: msgId={}, err={}", msgId, e.getMessage());
        }
    }

    private void schedulePushFallback(ImMessage message, String token) {
        String receiverId = message.getReceiverId();
        String msgId = message.getMsgId();
        try {
            taskScheduler.schedule(() -> {
                try {
                    // 与 ACK 竞争同一个 DEL，只有仍未确认的消息能进入补推。
                    if (!Boolean.TRUE.equals(stringRedisTemplate.delete(pendingPushKey(receiverId, msgId)))) return;
                    if (messageMapper.countUnreadForPush(receiverId, msgId) == 0) return;
                    if (!token.equals(sessionManager.getDeviceToken(receiverId))) return;
                    imPushRouter.sendOfflinePush(receiverId, "新消息通知", buildPushBodySummary(message.getMsgType(), message.getContent()),
                            message.getConversationId(), resolvePushBadge(receiverId));
                } catch (Exception e) {
                    log.warn("IM 回执超时补推失败: msgId={}, err={}", msgId, e.getMessage());
                }
            }, new Date(System.currentTimeMillis() + PUSH_ACK_TIMEOUT_MS));
        } catch (Exception e) {
            log.warn("调度 IM 补推失败: msgId={}, err={}", msgId, e.getMessage());
        }
    }

    /**
     * 离线推送角标 = 接收方全部会话未读数之和 (本条消息的 +1 已随事务提交)；查询失败时退回 1
     */
    private int resolvePushBadge(String receiverId) {
        try {
            Long total = this.conversationMapper.selectTotalUnread(receiverId);
            if (total != null && total > 0) {
                return (int) Math.min(total, 9999L);
            }
        } catch (Exception e) {
            log.warn("查询用户 [{}] 未读总数失败，角标退回 1: {}", receiverId, e.getMessage());
        }
        return 1;
    }

    /**
     * 规范化 ext：非 Map 一律按空；剔除 local_* 前缀键与不可 JSON 序列化的值；
     * 封面 thumbnail_url 必须是 http/https；序列化总长超限抛 400。
     */
    private Map<String, Object> normalizeExt(Object rawExt) {
        if (rawExt == null) {
            return null;
        }
        if (!(rawExt instanceof Map)) {
            // 非法输入不离库，按空处理
            return null;
        }
        Map<?, ?> src = (Map<?, ?>) rawExt;
        Map<String, Object> dst = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : src.entrySet()) {
            if (!(entry.getKey() instanceof String)) {
                continue;
            }
            String key = (String) entry.getKey();
            if (key.startsWith("local_")) {
                // 客户端本地字段严禁入库/下沉
                continue;
            }
            Object value = entry.getValue();
            if (value == null || value instanceof String || value instanceof Number
                    || value instanceof Boolean || value instanceof Map || value instanceof List) {
                if ("thumbnail_url".equals(key)) {
                    if (value instanceof String
                            && (((String) value).startsWith("http://") || ((String) value).startsWith("https://"))) {
                        dst.put(key, value);
                    } else {
                        log.warn("丢弃非法封面 thumbnail_url 值");
                    }
                    continue;
                }
                dst.put(key, value);
            }
        }
        if (dst.isEmpty()) {
            return null;
        }
        String json;
        try {
            json = JSONObject.toJSONString(dst);
        } catch (Exception e) {
            throw new PbException(400, "ext 无法序列化为 JSON");
        }
        if (json.length() > EXT_MAX_JSON_LENGTH) {
            throw new PbException(400, "ext 超过 " + (EXT_MAX_JSON_LENGTH / 1024) + "KiB 限制");
        }
        return dst;
    }

    /**
     * 引用规范化：reply_msg_id 仅预留原始引用语义；reply_text/reply_sender_id 由
     * 服务端在同一规范会话内查原消息重签；查不到/跨会话时 reply_available=false。
     * 客户端的 reply_user/reply_text 一文不值。
     */
    private Map<String, Object> normalizeReplyExt(Map<String, Object> ext, String conversationId) {
        if (ext == null) {
            return null;
        }
        // 客户端传来的 reply_user 永不采信
        ext.remove("reply_user");

        Object replyIdObj = ext.get(EXT_KEY_REPLY_MSG_ID);
        String replyMsgId = replyIdObj == null ? null : String.valueOf(replyIdObj);
        if (StringUtil.isEmpty(replyMsgId)) {
            ext.remove(EXT_KEY_REPLY_AVAILABLE);
            ext.remove(EXT_KEY_REPLY_TEXT);
            ext.remove(EXT_KEY_REPLY_SENDER_ID);
            return ext.isEmpty() ? null : ext;
        }

        ImMessage origin = null;
        try {
            origin = this.messageMapper.selectOne(new QueryWrapper<ImMessage>()
                    .eq("msg_id", replyMsgId)
                    .eq("conversation_id", conversationId)
                    .ne("msg_type", IMMessageType.REVOKE)
                    .last("LIMIT 1"));
        } catch (Exception e) {
            log.warn("查询引用原消息异常: replyMsgId={}, err={}", replyMsgId, e.getMessage());
        }

        if (origin != null) {
            String snapshot = origin.getContent() == null ? "" : origin.getContent();
            if (snapshot.length() > REPLY_SNAPSHOT_MAX_LENGTH) {
                snapshot = snapshot.substring(0, REPLY_SNAPSHOT_MAX_LENGTH);
            }
            ext.put(EXT_KEY_REPLY_TEXT, snapshot);
            ext.put(EXT_KEY_REPLY_SENDER_ID, origin.getSenderId());
            ext.put(EXT_KEY_REPLY_AVAILABLE, Boolean.TRUE);
        } else {
            ext.remove(EXT_KEY_REPLY_TEXT);
            ext.remove(EXT_KEY_REPLY_SENDER_ID);
            ext.put(EXT_KEY_REPLY_AVAILABLE, Boolean.FALSE);
        }
        return ext;
    }

    /**
     * CAS 释放幂等 dedup key：仅当前 owner 可删，避免误删其他请求的占位
     */
    private void releaseDedupKeyIfOwner(String dedupKey, String ownerToken, boolean redisUsable) {
        if (!redisUsable || stringRedisTemplate == null) {
            return;
        }
        try {
            DefaultRedisScript<Long> script = new DefaultRedisScript<>();
            script.setScriptText(RELEASE_DEDUP_LUA);
            script.setResultType(Long.class);
            stringRedisTemplate.execute(script, Collections.singletonList(dedupKey), ownerToken);
        } catch (Exception e) {
            log.warn("释放幂等 dedup key 异常: {}", e.getMessage());
        }
    }

    /**
     * 处理 Netty WebSocket 上行单聊消息
     */
    @Override
    public void processNettyMessage(Channel senderChannel, String seq, ImMsgSendDto sendDto) {
        String senderId = sessionManager.getUserIdByChannel(senderChannel);
        if (StringUtil.isEmpty(senderId)) {
            senderId = sendDto.getSenderId();
        }

        SendResult result = doSendMessage(senderId, sendDto);
        if (result.isSuccess()) {
            IMPacket<ImMsgSendAckVO> ackPacket = IMPacket.success(IMCommand.MSG_SEND_ACK, seq, result.getAckVO());
            senderChannel.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(ackPacket)));
        } else {
            IMPacket<Object> failAck = IMPacket.fail(IMCommand.MSG_SEND_ACK, seq, result.getCode(), result.getMsg());
            senderChannel.writeAndFlush(new TextWebSocketFrame(JSONObject.toJSONString(failAck)));
        }
    }

    /**
     * 兼容原 processUpstreamMessage
     */
    @Override
    public void processUpstreamMessage(Channel senderChannel, String seq, ImMsgSendDto sendDto) {
        processNettyMessage(senderChannel, seq, sendDto);
    }

    /**
     * 处理 Spring WebSocket 上行单聊消息
     */
    @Override
    public void processSpringWsMessage(WebSocketSession senderSession, String seq, ImMsgSendDto sendDto) {
        String senderId = (String) senderSession.getAttributes().get(SessionManager.SPRING_WS_USER_ID);
        if (StringUtil.isEmpty(senderId)) {
            senderId = sendDto.getSenderId();
        }

        SendResult result = doSendMessage(senderId, sendDto);
        try {
            if (result.isSuccess()) {
                IMPacket<ImMsgSendAckVO> ackPacket = IMPacket.success(IMCommand.MSG_SEND_ACK, seq, result.getAckVO());
                sendToSpringSession(senderSession, ackPacket);
            } else {
                IMPacket<Object> failAck = IMPacket.fail(IMCommand.MSG_SEND_ACK, seq, result.getCode(), result.getMsg());
                sendToSpringSession(senderSession, failAck);
            }
        } catch (Exception e) {
            log.warn("Spring WS 发送 ACK 异常: {}", e.getMessage());
        }
    }

    private void sendToSpringSession(WebSocketSession session, IMPacket<?> packet) throws IOException {
        if (session != null && session.isOpen()) {
            synchronized (session) {
                session.sendMessage(new TextMessage(JSONObject.toJSONString(packet)));
            }
        }
    }

    /**
     * 业务主动向用户发送单聊消息 (基础重载)
     */
    @Override
    public ImMsgSendAckVO sendPeerMessage(String senderId, String receiverId, int msgType, String content,
                                          String planId, String planTitle, String planType, String planStatusDesc,
                                          String clientMsgId) {
        if (SYS_USER_ID.equalsIgnoreCase(senderId)) {
            throw new PbException(403, "禁止伪造系统身份发送单聊消息");
        }

        ImMsgSendDto sendDto = new ImMsgSendDto();
        sendDto.setSenderId(senderId);
        sendDto.setReceiverId(receiverId);
        sendDto.setMsgType(msgType);
        sendDto.setContent(content);
        sendDto.setPlanId(planId);
        sendDto.setPlanTitle(planTitle);
        sendDto.setPlanType(planType);
        sendDto.setPlanStatusDesc(planStatusDesc);
        sendDto.setClientMsgId(clientMsgId);

        return sendPeerMessage(sendDto);
    }

    /**
     * 业务主动向用户发送单聊消息 (完整对象支持媒体字段)
     */
    @Override
    public ImMsgSendAckVO sendPeerMessage(ImMsgSendDto sendDto) {
        if (sendDto == null) {
            throw new PbException(400, "参数不能为空");
        }
        if (SYS_USER_ID.equalsIgnoreCase(sendDto.getSenderId())) {
            throw new PbException(403, "禁止伪造系统身份发送单聊消息");
        }

        SendResult result = doSendMessage(sendDto.getSenderId(), sendDto);
        if (!result.isSuccess()) {
            throw new PbException(result.getCode(), result.getMsg());
        }
        return result.getAckVO();
    }

    /**
     * 发送系统消息 (替换原 HXService.sendSysMsg)
     */
    @Override
    public boolean sendSysMsg(String targetUserId, String content) {
        if (StringUtil.isEmpty(targetUserId) || StringUtil.isEmpty(content)) {
            return false;
        }

        try {
            ImMsgSendDto sendDto = new ImMsgSendDto();
            sendDto.setSenderId(SYS_USER_ID);
            sendDto.setReceiverId(targetUserId);
            sendDto.setMsgType(IMMessageType.SYSTEM);
            sendDto.setContent(content);
            sendDto.setSenderName("系统通知");

            SendResult result = doSendMessage(SYS_USER_ID, sendDto);
            return result.isSuccess();
        } catch (Exception e) {
            log.error("发送系统消息失败: targetUserId={}, error={}", targetUserId, e.getMessage(), e);
            return false;
        }
    }

    /**
     * 获取用户会话列表
     */
    @Override
    public List<ImConversationVO> getConversationList(String userId) {
        if (StringUtil.isEmpty(userId)) {
            return Collections.emptyList();
        }

        QueryWrapper<ImConversation> qw = new QueryWrapper<>();
        qw.eq("user_id", userId)
                .orderByDesc("is_top")
                .orderByDesc("last_msg_time");
        List<ImConversation> convList = this.conversationMapper.selectList(qw);
        if (CollectionUtils.isEmpty(convList)) {
            return Collections.emptyList();
        }

        // 批量获取 peerUser 信息
        Set<String> peerUserIds = convList.stream()
                .map(ImConversation::getPeerUserId)
                .filter(id -> !SYS_USER_ID.equals(id))
                .collect(Collectors.toSet());

        Map<String, TbUser> userMap = new HashMap<>();
        if (!peerUserIds.isEmpty()) {
            Collection<TbUser> users = this.userService.listByIds(peerUserIds);
            if (CollectionUtils.isNotEmpty(users)) {
                userMap = users.stream().collect(Collectors.toMap(TbUser::getId, u -> u));
            }
        }

        final Map<String, TbUser> finalUserMap = userMap;
        return convList.stream().map(c -> {
            ImConversationVO vo = ImConversationVO.builder()
                    .conversationId(c.getConversationId())
                    .peerUserId(c.getPeerUserId())
                    .lastMsgId(c.getLastMsgId())
                    .lastMsgContent(c.getLastMsgContent())
                    .lastMsgTime(c.getLastMsgTime())
                    .unreadCount(c.getUnreadCount() != null ? c.getUnreadCount() : 0)
                    .isTop(c.getIsTop() != null ? c.getIsTop() : 0)
                    .readSeq(c.getReadSeq() != null ? c.getReadSeq() : 0L)
                    .clearedBeforeSeq(c.getClearedBeforeSeq() != null ? c.getClearedBeforeSeq() : 0L)
                    .updatedAt(c.getUpdatedAt())
                    .build();

            if (SYS_USER_ID.equals(c.getPeerUserId())) {
                vo.setPeerUserName("系统通知");
                vo.setPeerHeadImg(qiniuDomain + "/system_notify.png");
            } else {
                TbUser peer = finalUserMap.get(c.getPeerUserId());
                if (peer != null) {
                    vo.setPeerUserName(peer.getUserName());
                    vo.setPeerHeadImg(StringUtil.isNotEmpty(peer.getHeadImg()) ? qiniuDomain + "/" + peer.getHeadImg() : "");
                }
            }
            return vo;
        }).collect(Collectors.toList());
    }

    /**
     * 校验当前用户是否属于该会话双方之一 (防 IDOR 越权)
     */
    private boolean isUserInConversation(String userId, String convId) {
        if (StringUtil.isEmpty(userId) || StringUtil.isEmpty(convId)) {
            return false;
        }
        String[] parts = convId.split("_");
        if (parts.length != 2) {
            return false;
        }
        String part1 = parts[0];
        String part2 = parts[1];
        if (!userId.equals(part1) && !userId.equals(part2)) {
            return false;
        }
        return convId.equals(buildConversationId(part1, part2));
    }

    /**
     * 会话置顶/取消置顶 (带 IDOR 越权校验)
     */
    @Override
    public boolean pinConversation(String userId, String conversationId, boolean isPinned) {
        if (StringUtil.isEmpty(userId) || StringUtil.isEmpty(conversationId)) {
            return false;
        }
        if (!isUserInConversation(userId, conversationId)) {
            log.warn("IDOR 越权拦截: 用户 [{}] 尝试置顶不属于自己的会话 [{}]", userId, conversationId);
            return false;
        }
        return this.conversationMapper.updatePinStatus(userId, conversationId, isPinned ? 1 : 0) > 0;
    }

    /**
     * 删除指定会话 (带 IDOR 越权校验)
     */
    @Override
    public boolean deleteConversation(String userId, String conversationId) {
        if (StringUtil.isEmpty(userId) || StringUtil.isEmpty(conversationId)) {
            return false;
        }
        if (!isUserInConversation(userId, conversationId)) {
            log.warn("IDOR 越权拦截: 用户 [{}] 尝试删除不属于自己的会话 [{}]", userId, conversationId);
            return false;
        }
        return this.conversationMapper.deleteConversation(userId, conversationId) > 0;
    }

    /**
     * 拉取单聊历史消息 (向后兼容原接口)
     */
    @Override
    public List<ImMessageVO> pullHistoryMessages(String userId, ImSyncPullDto pullDto) {
        ImSyncPullVO vo = syncPull(userId, pullDto);
        return vo != null && vo.getMessages() != null ? vo.getMessages() : Collections.emptyList();
    }

    /**
     * 增量/离线消息同步拉取 (支持 hasMore 与 maxSeq)
     */
    @Override
    public ImSyncPullVO syncPull(String userId, ImSyncPullDto pullDto) {
        if (StringUtil.isEmpty(userId)) {
            return ImSyncPullVO.builder().messages(Collections.emptyList()).hasMore(false).maxSeq(0L).build();
        }
        if (pullDto == null) {
            pullDto = new ImSyncPullDto();
        }

        // 7 天保留时间下界过滤
        long retentionThreshold = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(retentionDays);

        String convId = pullDto.getConversationId();
        String peerUserId = pullDto.getPeerUserId();

        // 1. 如果指定了 peerUserId 或 conversationId，走单会话拉取
        if (StringUtil.isNotEmpty(peerUserId) || StringUtil.isNotEmpty(convId)) {
            if (StringUtil.isNotEmpty(peerUserId)) {
                String computedConvId = buildConversationId(userId, peerUserId);
                if (StringUtil.isNotEmpty(convId) && !convId.equals(computedConvId)) {
                    log.warn("用户 [{}] 请求历史消息参数不匹配: convId={}, peerUserId={}", userId, convId, peerUserId);
                    return ImSyncPullVO.builder().messages(Collections.emptyList()).hasMore(false).maxSeq(0L).build();
                }
                convId = computedConvId;
            } else {
                if (!isUserInConversation(userId, convId)) {
                    log.warn("IDOR 越权拦截: 用户 [{}] 尝试读取不属于自己的会话历史 [{}]", userId, convId);
                    return ImSyncPullVO.builder().messages(Collections.emptyList()).hasMore(false).maxSeq(0L).build();
                }
            }

            int limit = pullDto.getLimit() != null && pullDto.getLimit() > 0 ? Math.min(pullDto.getLimit(), 100) : 20;

            // 清空墓碑：只能看到该用户清理点之后的消息
            Long clearedBeforeSeqObj = this.conversationMapper.selectClearedBeforeSeq(userId, convId);
            long clearedBeforeSeq = clearedBeforeSeqObj != null ? clearedBeforeSeqObj : 0L;

            QueryWrapper<ImMessage> qw = new QueryWrapper<>();
            qw.eq("conversation_id", convId);
            qw.ge("created_at", retentionThreshold);
            if (clearedBeforeSeq > 0) {
                qw.gt("server_seq", clearedBeforeSeq);
            }

            if (pullDto.getLastSeq() != null && pullDto.getLastSeq() >= 0) {
                // 增量同步: server_seq > lastSeq，按 server_seq 升序，拉取 limit + 1 条判断 hasMore
                qw.gt("server_seq", Math.max(pullDto.getLastSeq(), clearedBeforeSeq));
                qw.orderByAsc("server_seq");
                qw.last("LIMIT " + (limit + 1));
                List<ImMessage> list = this.messageMapper.selectList(qw);
                boolean hasMore = false;
                if (list != null && list.size() > limit) {
                    hasMore = true;
                    list = new ArrayList<>(list.subList(0, limit));
                }
                Long maxSeq = (list != null && !list.isEmpty()) ? list.get(list.size() - 1).getServerSeq() : (pullDto.getLastSeq() != null ? pullDto.getLastSeq() : 0L);
                List<ImMessageVO> voList = (list == null) ? Collections.emptyList() : list.stream().map(this::toMessageVO).collect(Collectors.toList());
                return ImSyncPullVO.builder().messages(voList).hasMore(hasMore).maxSeq(maxSeq).build();
            } else if (pullDto.getBeforeSeq() != null && pullDto.getBeforeSeq() > 0) {
                // 历史翻页: server_seq < beforeSeq，按 server_seq 降序
                qw.lt("server_seq", pullDto.getBeforeSeq());
                qw.orderByDesc("server_seq");
                qw.last("LIMIT " + (limit + 1));
                List<ImMessage> list = this.messageMapper.selectList(qw);
                boolean hasMore = false;
                if (list != null && list.size() > limit) {
                    hasMore = true;
                    list = new ArrayList<>(list.subList(0, limit));
                }
                if (list != null && !list.isEmpty()) {
                    Collections.reverse(list);
                }
                Long maxSeq = (list != null && !list.isEmpty()) ? list.get(list.size() - 1).getServerSeq() : 0L;
                List<ImMessageVO> voList = (list == null) ? Collections.emptyList() : list.stream().map(this::toMessageVO).collect(Collectors.toList());
                return ImSyncPullVO.builder().messages(voList).hasMore(hasMore).maxSeq(maxSeq).build();
            } else if (pullDto.getBeforeTime() != null && pullDto.getBeforeTime() > 0) {
                // 按时间翻页: created_at < beforeTime，按 server_seq 降序
                qw.lt("created_at", pullDto.getBeforeTime());
                qw.orderByDesc("server_seq");
                qw.last("LIMIT " + (limit + 1));
                List<ImMessage> list = this.messageMapper.selectList(qw);
                boolean hasMore = false;
                if (list != null && list.size() > limit) {
                    hasMore = true;
                    list = new ArrayList<>(list.subList(0, limit));
                }
                if (list != null && !list.isEmpty()) {
                    Collections.reverse(list);
                }
                Long maxSeq = (list != null && !list.isEmpty()) ? list.get(list.size() - 1).getServerSeq() : 0L;
                List<ImMessageVO> voList = (list == null) ? Collections.emptyList() : list.stream().map(this::toMessageVO).collect(Collectors.toList());
                return ImSyncPullVO.builder().messages(voList).hasMore(hasMore).maxSeq(maxSeq).build();
            } else {
                // 默认最新消息: 从最新往回 limit 条，按 server_seq 降序取后升序返回
                qw.orderByDesc("server_seq");
                qw.last("LIMIT " + (limit + 1));
                List<ImMessage> list = this.messageMapper.selectList(qw);
                boolean hasMore = false;
                if (list != null && list.size() > limit) {
                    hasMore = true;
                    list = new ArrayList<>(list.subList(0, limit));
                }
                if (list != null && !list.isEmpty()) {
                    Collections.reverse(list);
                }
                Long maxSeq = (list != null && !list.isEmpty()) ? list.get(list.size() - 1).getServerSeq() : 0L;
                List<ImMessageVO> voList = (list == null) ? Collections.emptyList() : list.stream().map(this::toMessageVO).collect(Collectors.toList());
                return ImSyncPullVO.builder().messages(voList).hasMore(hasMore).maxSeq(maxSeq).build();
            }
        }

        // 2. 两者都空：全量/重连 Inbox 收件箱同步模式
        int limit = pullDto.getLimit() != null && pullDto.getLimit() > 0 ? Math.min(pullDto.getLimit(), 100) : 100;

        QueryWrapper<ImMessage> qw = new QueryWrapper<>();
        qw.and(wrapper -> wrapper.eq("sender_id", userId).or().eq("receiver_id", userId));
        qw.ge("created_at", retentionThreshold);
        if (pullDto.getBeforeTime() != null && pullDto.getBeforeTime() > 0) {
            qw.lt("created_at", pullDto.getBeforeTime());
        }
        // 全量 Inbox 同样必须尊重每个会话的清空墓碑 (按当前用户维度)
        List<ImConversation> tombstones = this.conversationMapper.selectClearedTombstones(userId);
        if (CollectionUtils.isNotEmpty(tombstones)) {
            for (ImConversation tomb : tombstones) {
                if (StringUtil.isNotEmpty(tomb.getConversationId()) && tomb.getClearedBeforeSeq() != null && tomb.getClearedBeforeSeq() > 0) {
                    Long clearedSeq = tomb.getClearedBeforeSeq();
                    String tombConvId = tomb.getConversationId();
                    // 过滤 (conversation_id = tombConvId AND server_seq <= clearedSeq)，
                    // 即保留 conversation_id != tombConvId OR server_seq > clearedSeq
                    qw.and(w -> w.ne("conversation_id", tombConvId).or().gt("server_seq", clearedSeq));
                }
            }
        }
        qw.orderByDesc("created_at").orderByDesc("id");
        qw.last("LIMIT " + (limit + 1));

        List<ImMessage> list = this.messageMapper.selectList(qw);
        boolean hasMore = false;
        if (list != null && list.size() > limit) {
            hasMore = true;
            list = new ArrayList<>(list.subList(0, limit));
        }

        if (list != null && !list.isEmpty()) {
            Collections.reverse(list);
        }

        Long maxSeq = 0L;
        if (list != null) {
            for (ImMessage m : list) {
                if (m.getServerSeq() != null && m.getServerSeq() > maxSeq) {
                    maxSeq = m.getServerSeq();
                }
            }
        }

        List<ImMessageVO> voList = (list == null) ? Collections.emptyList() : list.stream().map(this::toMessageVO).collect(Collectors.toList());
        return ImSyncPullVO.builder().messages(voList).hasMore(hasMore).maxSeq(maxSeq).build();
    }

    /**
     * 统一解析 peerUserId/conversationId -> 规范会话ID
     */
    @Override
    public ImConvResolveResultVO resolveConversationId(String userId, String peerUserId, String conversationId) {
        if (StringUtil.isEmpty(userId)) {
            return ImConvResolveResultVO.fail(401, "未鉴权");
        }
        String convId = null;
        String peer = null;

        if (StringUtil.isNotEmpty(peerUserId)) {
            peer = peerUserId;
            if (userId.equals(peerUserId)) {
                return ImConvResolveResultVO.fail(400, "不能对自己操作非自聊会话");
            }
            convId = buildConversationId(userId, peerUserId);
            if (StringUtil.isNotEmpty(conversationId) && !conversationId.equals(convId)) {
                return ImConvResolveResultVO.fail(400, "peerUserId 与 conversationId 不一致");
            }
        } else if (StringUtil.isNotEmpty(conversationId)) {
            if (!isUserInConversation(userId, conversationId)) {
                log.warn("IDOR 越权拦截: 用户 [{}] 访问不属于自己的会话 [{}]", userId, conversationId);
                return ImConvResolveResultVO.fail(403, "无权访问该会话");
            }
            convId = conversationId;
            String[] parts = conversationId.split("_");
            if (parts.length == 2) {
                peer = userId.equals(parts[0]) ? parts[1] : parts[0];
            }
        } else {
            return ImConvResolveResultVO.fail(400, "peerUserId 或 conversationId 至少提供一个");
        }
        return ImConvResolveResultVO.success(convId, peer);
    }

    /**
     * 标记会话已读 (2005)：
     * - readerId 始终为鉴权 userId，readSeq<=0 直接拒绝 (不再推断为会话最大值)
     * - 过大 readSeq 允许 clamp 至「接收方为当前用户」的已存在最大 seq
     * - 仅在 readSeq 实际前进时向消息发送方下发 2009 MSG_READ_NOTIFY
     */
    @Override
    public ImMsgReadResultVO markRead(String userId, ImMsgReadDto readDto) {
        if (StringUtil.isEmpty(userId) || readDto == null) {
            return ImMsgReadResultVO.fail(401, "未鉴权");
        }

        ImConvResolveResultVO resolve = resolveConversationId(userId, readDto.getPeerUserId(), readDto.getConversationId());
        if (!resolve.isSuccess()) {
            return ImMsgReadResultVO.fail(resolve.getCode(), resolve.getMsg());
        }
        String convId = resolve.getConversationId();
        String peerUserId = resolve.getPeerUserId();

        Long readSeq = readDto.getReadSeq();
        if (readSeq == null || readSeq <= 0) {
            return ImMsgReadResultVO.fail(400, "readSeq 必须大于 0");
        }

        // clamp 到该会话中「接收方为当前用户」的已存在最大 seq；clamp 后仍必须 > 0
        Long peerMaxSeq = this.messageMapper.selectMaxSeqByConversationIdAndReceiver(convId, userId);
        long clampMax = peerMaxSeq != null ? peerMaxSeq : 0L;
        if (readSeq > clampMax) {
            readSeq = clampMax;
        }
        if (readSeq <= 0) {
            return ImMsgReadResultVO.fail(400, "该会话尚无可标记的对方消息 seq");
        }

        // 仅在 readSeq 实际前进时才更新并通知对端
        Long oldReadSeq = this.conversationMapper.selectReadSeq(userId, convId);
        long previousSeq = oldReadSeq != null ? oldReadSeq : 0L;
        this.conversationMapper.markRead(userId, convId, readSeq);

        if (readSeq > previousSeq && StringUtil.isNotEmpty(peerUserId)) {
            // 通知消息发送方 (2009)。通知内 peerUserId = 阅读者 readerId，作为接收客户端的本地对端键
            Map<String, Object> notifyData = new HashMap<>();
            notifyData.put("conversationId", convId);
            notifyData.put("peerUserId", userId);
            notifyData.put("readerId", userId);
            notifyData.put("readSeq", readSeq);
            IMPacket<Map<String, Object>> notifyPacket = IMPacket.success(IMCommand.MSG_READ_NOTIFY, "0", notifyData);
            boolean delivered = sessionManager.sendPacket(peerUserId, notifyPacket);
            if (!delivered) {
                log.info("对端 [{}] 当前离线，2009 已读通知未实时送达 (对端依赖下次会话列表/read_seq)", peerUserId);
            }
        }

        return ImMsgReadResultVO.success(convId, peerUserId, userId, readSeq);
    }

    /**
     * 清空历史 (服务端墓碑)
     */
    @Override
    public ImClearHistoryResultVO clearHistory(String userId, ImClearHistoryDto clearDto) {
        if (StringUtil.isEmpty(userId) || clearDto == null) {
            return ImClearHistoryResultVO.fail(401, "未鉴权");
        }
        ImConvResolveResultVO resolve = resolveConversationId(userId, clearDto.getPeerUserId(), clearDto.getConversationId());
        if (!resolve.isSuccess()) {
            return ImClearHistoryResultVO.fail(resolve.getCode(), resolve.getMsg());
        }
        String convId = resolve.getConversationId();
        String peerUserId = resolve.getPeerUserId();

        Long maxSeq = this.messageMapper.selectMaxSeqByConversationId(convId);
        long clearedSeq = maxSeq != null ? maxSeq : 0L;

        int updated = this.conversationMapper.clearHistory(userId, convId, clearedSeq);
        if (updated <= 0) {
            // 会话行不存在：视作无历史可清空，直接成功返回 0 墓碑；后续新消息会重新建行
            log.info("清空历史时会话行不存在 (可能是从未聊天的会话): userId={}, convId={}", userId, convId);
        }
        return ImClearHistoryResultVO.success(convId, peerUserId, clearedSeq);
    }

    /**
     * 撤回消息 (2分钟时间窗、只能撤回自己的消息、对端在线推/离线拉)
     */
    @Override
    public boolean revokeMessage(String userId, ImRevokeDto revokeDto) {
        if (StringUtil.isEmpty(userId) || revokeDto == null ||
                (StringUtil.isEmpty(revokeDto.getMsgId()) && StringUtil.isEmpty(revokeDto.getClientMsgId()))) {
            return false;
        }

        QueryWrapper<ImMessage> qw = new QueryWrapper<>();
        if (StringUtil.isNotEmpty(revokeDto.getMsgId())) {
            qw.eq("msg_id", revokeDto.getMsgId());
        } else {
            // client_msg_id 仅在发送方维度唯一 (uk_client_msg)，必须限定 sender，避免命中他人同名消息
            qw.eq("sender_id", userId).eq("client_msg_id", revokeDto.getClientMsgId());
        }
        qw.last("LIMIT 1");
        ImMessage msg = this.messageMapper.selectOne(qw);
        if (msg == null) {
            log.warn("撤回失败: 消息不存在. userId={}, revokeDto={}", userId, revokeDto);
            return false;
        }

        // 只能撤回自己发送的消息
        if (!userId.equals(msg.getSenderId())) {
            log.warn("撤回拦截: 用户 [{}] 尝试撤回用户 [{}] 的消息", userId, msg.getSenderId());
            return false;
        }

        // 已经撤回过的不能重复撤回
        if (Integer.valueOf(IMMessageType.REVOKE).equals(msg.getMsgType())) {
            log.warn("撤回拦截: 消息已处于撤回状态. msgId={}", msg.getMsgId());
            return false;
        }

        // 2 分钟时间窗限制
        long now = System.currentTimeMillis();
        long createdAt = msg.getCreatedAt() != null ? msg.getCreatedAt() : 0L;
        if (now - createdAt > 2 * 60 * 1000L) {
            log.warn("撤回拦截: 消息发送已超时 (超过2分钟). createdAt={}, now={}", createdAt, now);
            return false;
        }

        // 事务落库更新撤回状态与会话摘要 (已 commit)
        try {
            this.imPersistenceService.updateRevokeInTx(msg, msg.getConversationId(), msg.getMsgId(), "[消息已撤回]");
        } catch (Exception e) {
            log.error("撤回持久化异常: userId={}, msgId={}, err={}", userId, msg.getMsgId(), e.getMessage(), e);
            return false;
        }

        // PUSH 撤回通知给接收方 (离线靠 SYNC_PULL)
        ImMessageVO revokeMsgVO = toMessageVO(msg);
        IMPacket<ImMessageVO> pushPacket = IMPacket.success(IMCommand.MSG_PUSH, "0", revokeMsgVO);
        sessionManager.sendPacket(msg.getReceiverId(), pushPacket);

        return true;
    }

    @Override
    public ImMessageVO toMessageVO(ImMessage message) {
        if (message == null) return null;
        Map<String, Object> extMap = null;
        if (StringUtil.isNotEmpty(message.getExtJson())) {
            try {
                JSONObject extObj = JSONObject.parseObject(message.getExtJson());
                if (extObj != null) {
                    extMap = extObj;
                }
            } catch (Exception e) {
                log.warn("ext_json 反序列化失败，降级为空 ext. msgId={}, err={}", message.getMsgId(), e.getMessage());
            }
        }
        return ImMessageVO.builder()
                .msgId(message.getMsgId())
                .clientMsgId(message.getClientMsgId())
                .conversationId(message.getConversationId())
                .senderId(message.getSenderId())
                .receiverId(message.getReceiverId())
                .msgType(message.getMsgType())
                .content(message.getContent())
                .mediaUrl(message.getMediaUrl())
                .mediaDuration(message.getMediaDuration())
                .mediaWidth(message.getMediaWidth())
                .mediaHeight(message.getMediaHeight())
                .planId(message.getPlanId())
                .planTitle(message.getPlanTitle())
                .planType(message.getPlanType())
                .planStatusDesc(message.getPlanStatusDesc())
                .ext(extMap)
                .serverSeq(message.getServerSeq())
                .timestamp(message.getCreatedAt())
                .senderName(SYS_USER_ID.equals(message.getSenderId()) ? SYS_USER_NAME : null)
                .build();
    }

    private String buildPushBodySummary(int msgType, String content) {
        switch (msgType) {
            case IMMessageType.IMAGE:
                return "[图片]";
            case IMMessageType.AUDIO:
                return "[语音]";
            case IMMessageType.VIDEO:
                return "[视频]";
            case IMMessageType.PLAN_CARD:
                return "[锁计划卡片]";
            case IMMessageType.REVOKE:
                return "[消息已撤回]";
            case IMMessageType.SYSTEM:
            case IMMessageType.TEXT:
            default:
                return content != null ? content : "";
        }
    }
}
