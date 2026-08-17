package com.example.incident.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.server.WebFilter;

@Configuration
public class WebFluxConfig {

    @Bean
    public WebFilter sseBufferingFilter() {
        return (exchange, chain) -> {
            exchange.getResponse()
                    .getHeaders()
                    .set("X-Accel-Buffering", "no");

            return chain.filter(exchange);
        };
    }
}