package co.istad.restfulemployeeapi;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

@SpringBootApplication
public class RestfulEmployeeApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(RestfulEmployeeApiApplication.class, args);
    }

}
