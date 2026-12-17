package com.pb.main.im.service;

/**
 * 会话 seq 冲突 (撞 uk_conv_seq)：INSERT IGNORE 未落库且不是 clientMsgId 幂等命中。
 * 抛出后事务回滚，上层必须按失败处理并让客户端重试，绝不能回成功 ACK。
 */
public class ImSeqConflictException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ImSeqConflictException(String message) {
        super(message);
    }
}
