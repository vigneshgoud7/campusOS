package org.campusos.environment;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class EnvironmentController {
    private final JdbcClient database;

    EnvironmentController(JdbcClient database) {
        this.database = database;
    }

    record EnvironmentStatus(String application, String database) {}

    @GetMapping("/api/v1/environment")
    EnvironmentStatus environment() {
        try {
            database.sql("SELECT 1").query(Integer.class).single();
            return new EnvironmentStatus("CampusOS", "connected");
        } catch (DataAccessException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Database unavailable", unavailable);
        }
    }
}
