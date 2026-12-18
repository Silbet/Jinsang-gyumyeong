package com.jinsang;

import com.jinsang.bootstrap.LocalDatabaseSafety;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class JinsangApplication {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(JinsangApplication.class);
        application.addInitializers(new LocalDatabaseSafety());
        application.run(args);
    }
}
