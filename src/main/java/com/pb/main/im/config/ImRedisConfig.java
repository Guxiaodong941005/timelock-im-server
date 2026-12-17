package com.pb.main.im.config;

import com.pb.main.im.session.SessionManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.adapter.MessageListenerAdapter;

/**
 * IM Redis Pub/Sub 跨节点消息路由配置
 */
@Configuration
public class ImRedisConfig {

    public static final String IM_ROUTE_TOPIC = "im:route";

    @Bean
    public RedisMessageListenerContainer imRedisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            MessageListenerAdapter imRouteListenerAdapter) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(imRouteListenerAdapter, new ChannelTopic(IM_ROUTE_TOPIC));
        return container;
    }

    @Bean
    public MessageListenerAdapter imRouteListenerAdapter(SessionManager sessionManager) {
        return new MessageListenerAdapter(sessionManager, "onRouteMessage");
    }
}
