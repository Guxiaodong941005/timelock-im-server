package com.pb.main.im.ws;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.*;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollEventLoopGroup;
import io.netty.channel.epoll.EpollServerSocketChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.codec.http.websocketx.extensions.compression.WebSocketServerCompressionHandler;
import io.netty.handler.stream.ChunkedWriteHandler;
import io.netty.handler.timeout.IdleStateHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.util.concurrent.TimeUnit;

/**
 * Netty WebSocket 服务端
 * 默认监听独立端口 (可通过 im.ws.port 配置，默认 8092)
 * WebSocket 路径: /server/im-ws
 */
@Slf4j
@Component
public class NettyWebSocketServer {

    @Value("${im.ws.port:8092}")
    private int port;

    @Value("${im.ws.path:/server/im-ws}")
    private String websocketPath;

    @Value("${im.ws.enable:true}")
    private boolean enable;

    @Autowired
    private IMWebSocketFrameHandler imWebSocketFrameHandler;

    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private Channel serverChannel;

    @PostConstruct
    public void start() {
        if (!enable) {
            log.info(">>> Netty WebSocket IM 服务已禁用 (im.ws.enable=false)");
            return;
        }

        // 异步启动，避免阻塞 Spring 容器启动主线程
        new Thread(() -> {
            try {
                boolean useEpoll = Epoll.isAvailable();
                bossGroup = useEpoll ? new EpollEventLoopGroup(1) : new NioEventLoopGroup(1);
                workerGroup = useEpoll ? new EpollEventLoopGroup() : new NioEventLoopGroup();

                ServerBootstrap bootstrap = new ServerBootstrap();
                bootstrap.group(bossGroup, workerGroup)
                        .channel(useEpoll ? EpollServerSocketChannel.class : NioServerSocketChannel.class)
                        .option(ChannelOption.SO_BACKLOG, 1024)
                        .option(ChannelOption.SO_REUSEADDR, true)
                        .childOption(ChannelOption.TCP_NODELAY, true)
                        .childOption(ChannelOption.SO_KEEPALIVE, true)
                        .childHandler(new ChannelInitializer<SocketChannel>() {
                            @Override
                            protected void initChannel(SocketChannel ch) {
                                ChannelPipeline pipeline = ch.pipeline();
                                // 60秒无读空闲超时
                                pipeline.addLast(new IdleStateHandler(60, 0, 0, TimeUnit.SECONDS));
                                pipeline.addLast(new HttpServerCodec());
                                pipeline.addLast(new ChunkedWriteHandler());
                                pipeline.addLast(new HttpObjectAggregator(65536));
                                pipeline.addLast(new WebSocketServerCompressionHandler());
                                pipeline.addLast(new WebSocketServerProtocolHandler(websocketPath, null, true, 65536));
                                pipeline.addLast(imWebSocketFrameHandler);
                            }
                        });

                ChannelFuture future = bootstrap.bind(port).sync();
                serverChannel = future.channel();
                log.info(">>> IM Netty WebSocket Server 启动成功! 监听端口: {}, 协议路径: {}, 使用 Epoll: {}",
                        port, websocketPath, useEpoll);
                serverChannel.closeFuture().sync();
            } catch (InterruptedException e) {
                log.info("Netty WebSocket 服务线程被中断");
            } catch (Exception e) {
                log.error("Netty WebSocket Server 启动失败: {}", e.getMessage(), e);
            }
        }, "netty-im-ws-server").start();
    }

    @PreDestroy
    public void destroy() {
        try {
            if (serverChannel != null) {
                serverChannel.close();
            }
            if (bossGroup != null) {
                bossGroup.shutdownGracefully();
            }
            if (workerGroup != null) {
                workerGroup.shutdownGracefully();
            }
            log.info(">>> IM Netty WebSocket Server 已安全关闭");
        } catch (Exception e) {
            log.warn("关闭 Netty WebSocket Server 异常: {}", e.getMessage());
        }
    }
}
