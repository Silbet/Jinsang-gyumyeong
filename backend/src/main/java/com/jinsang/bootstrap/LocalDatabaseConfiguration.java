package com.jinsang.bootstrap;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("local")
class LocalDatabaseConfiguration {

    @Bean(destroyMethod = "close")
    HikariDataSource dataSource(LocalDatabaseSafety.Settings settings) {
        // The default constructor is lazy; no JDBC connection is made while building this configuration.
        HikariDataSource pool = new HikariDataSource();
        pool.setJdbcUrl(settings.jdbcUrl());
        pool.setUsername(LocalDatabaseSafety.USERNAME);
        pool.setPassword(settings.password());
        pool.setMaximumPoolSize(5);
        pool.setConnectionTimeout(3000);
        pool.setValidationTimeout(1500);
        return pool;
    }

    @Bean
    Flyway flyway(HikariDataSource dataSource) {
        return Flyway.configure()
                .dataSource(dataSource)
                .defaultSchema(LocalDatabaseSafety.DATABASE)
                .schemas(LocalDatabaseSafety.DATABASE)
                .locations(LocalDatabaseSafety.LOCATIONS.toArray(String[]::new))
                .createSchemas(false)
                .cleanDisabled(true)
                .validateMigrationNaming(true)
                .load();
    }

    @Bean
    FlywayMigrationInitializer flywayInitializer(Flyway flyway) {
        return new FlywayMigrationInitializer(flyway);
    }
}
