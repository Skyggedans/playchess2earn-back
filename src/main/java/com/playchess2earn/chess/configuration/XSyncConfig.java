package com.playchess2earn.chess.configuration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.antkorwin.xsync.XSync;

@Configuration
public class XSyncConfig {

    @Bean
    public XSync<Integer> intXSync() {
        return new XSync<Integer>();
    }

    @Bean
    public XSync<Long> longXSync() {
        return new XSync<Long>();
    }

    @Bean
    public XSync<String> xSync() {
        return new XSync<String>();
    }
}