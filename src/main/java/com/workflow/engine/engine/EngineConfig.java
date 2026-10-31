package com.workflow.engine.engine;


import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration
public class EngineConfig {
    @Bean
    public DagScheduler dagScheduler(List<NodeExecutor>  executors) {
        return new DagScheduler(executors);
    }
}
