package tiameds.com.tiameds;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.TimeZone;

@SpringBootApplication
@EnableScheduling
public class TiamedsApplication {

    public static void main(String[] args) {
        // Always store/read LocalDateTime as UTC so local (IST) and container (UTC) JVMs behave identically.
        // Must run before Spring/Hibernate start. Matches hibernate.jdbc.time_zone=UTC in application.yml.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(TiamedsApplication.class, args);
    }
}
