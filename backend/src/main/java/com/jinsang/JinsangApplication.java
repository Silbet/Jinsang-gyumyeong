package com.jinsang;

import com.jinsang.bootstrap.LocalDatabaseSafety;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class JinsangApplication {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(JinsangApplication.class);
        if (args.length == 1 && "--spring.profiles.active=prod".equals(args[0])) {
            application.addInitializers(new com.jinsang.bootstrap.ProductionSafety());
        } else if (args.length == 1 && "--spring.profiles.active=railway-demo".equals(args[0])) {
            application.addInitializers(new com.jinsang.bootstrap.RailwayDemoSafety());
        } else {
            application.addInitializers(new LocalDatabaseSafety());
        }
        application.run(args);
    }
}
