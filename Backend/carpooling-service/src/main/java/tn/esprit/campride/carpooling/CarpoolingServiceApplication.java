package tn.esprit.campride.carpooling;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

@SpringBootApplication
@EnableFeignClients
public class CarpoolingServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(CarpoolingServiceApplication.class, args);
    }
}
