package com.dellivery.ndr.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Lets the Vite dev server call the console and simulator APIs. */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    private static final String DEV_ORIGIN = "http://localhost:5173";

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/ops/**").allowedOrigins(DEV_ORIGIN).allowedMethods("GET", "POST");
        registry.addMapping("/api/chat/**").allowedOrigins(DEV_ORIGIN).allowedMethods("POST");
    }
}
