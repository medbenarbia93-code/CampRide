package tn.esprit.campride.camping;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

@SpringBootApplication
@EnableFeignClients
public class CampingServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(CampingServiceApplication.class, args);
    }
}
