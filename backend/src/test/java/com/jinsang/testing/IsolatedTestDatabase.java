package com.jinsang.testing;

import java.util.List;
import org.springframework.test.context.DynamicPropertyRegistry;

/** Test-only DB settings that take priority over inherited datasource and Flyway variables. */
public final class IsolatedTestDatabase {

    private IsolatedTestDatabase() {}

    public static void pin(
            DynamicPropertyRegistry registry,
            String url,
            String user,
            String password,
            String schema,
            String locations,
            String ddl) {
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> user);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.datasource.hikari.jdbc-url", () -> url);
        registry.add("spring.datasource.hikari.username", () -> user);
        registry.add("spring.datasource.hikari.password", () -> password);
        registry.add("spring.flyway.url", () -> url);
        registry.add("spring.flyway.user", () -> user);
        registry.add("spring.flyway.password", () -> password);
        registry.add("spring.flyway.default-schema", () -> schema);
        registry.add("spring.flyway.schemas", () -> List.of(schema));
        registry.add("spring.flyway.create-schemas", () -> false);
        registry.add("spring.flyway.locations", () -> locations);
        registry.add("spring.flyway.clean-disabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> ddl);
        registry.add("spring.jpa.open-in-view", () -> false);
        registry.add("spring.jpa.properties.hibernate.type.java_time_use_direct_jdbc", () -> true);
    }
}
