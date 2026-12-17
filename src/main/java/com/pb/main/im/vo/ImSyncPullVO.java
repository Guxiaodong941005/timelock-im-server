package com.pb.main.im.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * IM 离线/增量消息同步拉取响应 VO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ImSyncPullVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 消息列表
     */
    private List<ImMessageVO> messages;

    /**
     * 是否还有更多未读/增量消息
     */
    private Boolean hasMore;

    /**
     * 当前拉取批次返回消息的最大 sequence
     */
    private Long maxSeq;

    /**
     * 兼容部分客户端读取 "list" 字段
     */
    public List<ImMessageVO> getList() {
        return messages;
    }
}
