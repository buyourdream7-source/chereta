package com.chereta.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Database connection from the environment. Accepts either
 *   DATABASE_URL=postgres://user:pass@host:5432/dbname   (Railway, Render, Heroku style)
 *   DATABASE_URL=jdbc:postgresql://host:5432/dbname      (plus DB_USER / DB_PASSWORD)
 * or, with neither set, a local default (jdbc:postgresql://localhost:5432/chereta, chereta/chereta).
 */
@Configuration
public class DataSourceConfig {
    @Bean
    public DataSource dataSource(Environment env) throws Exception {
        HikariConfig c = new HikariConfig();
        String url = env.getProperty("DATABASE_URL", "");
        String user = env.getProperty("DB_USER", "chereta");
        String pass = env.getProperty("DB_PASSWORD", "chereta");
        if (url.isBlank()) {
            url = "jdbc:postgresql://localhost:5432/chereta";
        } else if (!url.startsWith("jdbc:")) {
            URI u = new URI(url);
            if (u.getUserInfo() != null) {
                String[] ui = u.getUserInfo().split(":", 2);
                user = URLDecoder.decode(ui[0], StandardCharsets.UTF_8);
                if (ui.length > 1) pass = URLDecoder.decode(ui[1], StandardCharsets.UTF_8);
            }
            int port = u.getPort() < 0 ? 5432 : u.getPort();
            url = "jdbc:postgresql://" + u.getHost() + ":" + port + u.getPath() + (u.getQuery() != null ? "?" + u.getQuery() : "");
        }
        c.setJdbcUrl(url);
        c.setUsername(user);
        c.setPassword(pass);
        c.setMaximumPoolSize(Integer.parseInt(env.getProperty("DB_POOL", "10")));
        c.setPoolName("chereta");
        return new HikariDataSource(c);
    }
}
