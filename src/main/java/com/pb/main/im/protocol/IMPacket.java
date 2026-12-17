package com.pb.main.im.protocol;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * IM WebSocket 传输数据包结构
 * 顶层包含: cmd, seq, code, msg, data
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IMPacket<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 命令字 (如 1001, 1002, 2001, 2002, 2003...)
     */
    private Integer cmd;

    /**
     * 客户端请求唯一序列号 (String)
     */
    private String seq;

    /**
     * 状态码 (0 成功, 非0 失败)
     */
    private Integer code;

    /**
     * 提示信息
     */
    private String msg;

    /**
     * 载荷数据
     */
    private T data;

    public static <T> IMPacket<T> success(Integer cmd, String seq, T data) {
        return IMPacket.<T>builder()
                .cmd(cmd)
                .seq(seq)
                .code(0)
                .msg("success")
                .data(data)
                .build();
    }

    public static <T> IMPacket<T> fail(Integer cmd, String seq, Integer code, String msg) {
        return IMPacket.<T>builder()
                .cmd(cmd)
                .seq(seq)
                .code(code)
                .msg(msg)
                .data(null)
                .build();
    }
}
