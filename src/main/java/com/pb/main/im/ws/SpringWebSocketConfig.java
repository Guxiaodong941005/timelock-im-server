package com.pb.main.im.ws;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

import javax.servlet.ServletContext;

/**
 * 在现有 Tomcat 端口 (8091) 上注册 /server/im-ws WebSocket 端点
 */
@Slf4j
@Configuration
@EnableWebSocket
public class SpringWebSocketConfig implements WebSocketConfigurer {

    /** 入站帧缓冲上限，与 Netty 通道的 HttpObjectAggregator(65536) 对齐；Tomcat 默认只有 8KB，长文本会被 1009 断连 */
    public static final int MAX_MESSAGE_BUFFER_SIZE = 65536;

    private static final String SERVER_CONTAINER_ATTR = "javax.websocket.server.ServerContainer";

    @Autowired
    private SpringWebSocketHandler springWebSocketHandler;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(springWebSocketHandler, "/server/im-ws")
                .setAllowedOrigins("*");
    }

    @Bean
    public ServletServerContainerFactoryBean imWebSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean() {
            private ServletContext servletContext;

            @Override
            public void setServletContext(ServletContext servletContext) {
                this.servletContext = servletContext;
                super.setServletContext(servletContext);
            }

            @Override
            public void afterPropertiesSet() {
                // MockServletContext (@SpringBootTest 默认环境) 没有真实 WebSocket 容器，跳过而不是让上下文启动失败
                if (this.servletContext == null || this.servletContext.getAttribute(SERVER_CONTAINER_ATTR) == null) {
                    log.info("未检测到 WebSocket ServerContainer，跳过入站帧缓冲配置");
                    return;
                }
                super.afterPropertiesSet();
            }
        };
        container.setMaxTextMessageBufferSize(MAX_MESSAGE_BUFFER_SIZE);
        container.setMaxBinaryMessageBufferSize(MAX_MESSAGE_BUFFER_SIZE);
        return container;
    }
}
