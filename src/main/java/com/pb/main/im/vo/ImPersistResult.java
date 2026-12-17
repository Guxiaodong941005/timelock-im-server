package com.pb.main.im.vo;

import com.pb.main.im.entity.ImMessage;
import lombok.Data;

/**
 * IM 消息持久化结果：区分「本次新建」与「幂等命中已有记录」。
 * 只有 created=true 时方可继续更新双方会话摘要并执行 PUSH/APNs。
 */
@Data
public class ImPersistResult {

    /** 落库(或已存在)的消息记录 */
    private ImMessage message;

    /** 本次是否真正创建了新行 */
    private boolean created;

    public static ImPersistResult created(ImMessage message) {
        ImPersistResult r = new ImPersistResult();
        r.setMessage(message);
        r.setCreated(true);
        return r;
    }

    public static ImPersistResult duplicate(ImMessage message) {
        ImPersistResult r = new ImPersistResult();
        r.setMessage(message);
        r.setCreated(false);
        return r;
    }
}
