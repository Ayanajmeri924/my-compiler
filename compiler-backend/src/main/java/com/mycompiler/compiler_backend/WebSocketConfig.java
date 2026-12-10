package com.mycompiler.compiler_backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

import java.util.Arrays;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final RoomSocketHandler roomHandler;
    private final RunSocketHandler runHandler;
    private final String[] allowedOrigins;

    public WebSocketConfig(RoomSocketHandler roomHandler,
                           RunSocketHandler runHandler,
                           @Value("${app.allowed-origins:}") String allowedOrigins) {
        this.roomHandler = roomHandler;
        this.runHandler = runHandler;
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        WebSocketHandlerRegistration room = registry.addHandler(roomHandler, "/ws");
        WebSocketHandlerRegistration run = registry.addHandler(runHandler, "/run-ws");

        // Without a setting, only pages from the server's own address may open a connection.
        if (allowedOrigins.length > 0) {
            room.setAllowedOriginPatterns(allowedOrigins);
            run.setAllowedOriginPatterns(allowedOrigins);
        }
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