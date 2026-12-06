package com.mycompiler.compiler_backend;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final RoomSocketHandler roomHandler;
    private final RunSocketHandler runHandler;

    public WebSocketConfig(RoomSocketHandler roomHandler, RunSocketHandler runHandler) {
        this.roomHandler = roomHandler;
        this.runHandler = runHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(roomHandler, "/ws").setAllowedOrigins("*");       // tighten later
        registry.addHandler(runHandler, "/run-ws").setAllowedOrigins("*");    // tighten later
    }

    // Allow messages up to 512 KB (the default is only 8 KB)
    @Bean
    public ServletServerContainerFactoryBean createWebSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(512 * 1024);
        container.setMaxBinaryMessageBufferSize(512 * 1024);
        return container;
    }
}