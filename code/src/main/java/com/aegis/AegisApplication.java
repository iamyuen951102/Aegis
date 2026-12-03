package com.aegis;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Aegis Platform 主应用
 * 
 * @author 刘中源
 */
@SpringBootApplication
@EnableScheduling
public class AegisApplication {

    public static void main(String[] args) {
        SpringApplication.run(AegisApplication.class, args);
        System.out.println("""
            
            ========================================
            Aegis Platform Started Successfully
            ========================================
            Swagger UI: http://localhost:8080/swagger-ui.html
            Actuator:   http://localhost:8080/actuator/health
            Prometheus: http://localhost:8080/actuator/prometheus
            ========================================
            """);
    }
}
