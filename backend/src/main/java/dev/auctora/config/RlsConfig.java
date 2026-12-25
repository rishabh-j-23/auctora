package dev.auctora.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.flyway.FlywayDataSource;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;

/**
 * Database wiring for PostgreSQL row-level security.
 *
 * <ul>
 *   <li>{@code bootstrapDataSource} (also {@link FlywayDataSource}) keeps the configured superuser
 *       credentials for migrations and narrow non-tenant bootstrap paths (signup, login, token exchange).</li>
 *   <li>The primary {@code dataSource} drops to the NOLOGIN {@code auctora_app} role and sets
 *       {@code app.tenant_id} per connection, so all ordinary JdbcClient queries are subject to RLS.</li>
 * </ul>
 */
@Configuration
@EnableTransactionManagement
public class RlsConfig {
    @Bean("bootstrapDataSource")
    @FlywayDataSource
    @ConfigurationProperties("spring.datasource.hikari")
    public HikariDataSource bootstrapDataSource(DataSourceProperties properties) {
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }

    @Bean("dataSource")
    @Primary
    public DataSource dataSource(@Qualifier("bootstrapDataSource") HikariDataSource bootstrap,
                                 AppProperties properties) {
        return properties.isRlsEnabled() ? new TenantAwareDataSource(bootstrap) : bootstrap;
    }

    @Bean
    @Primary
    public JdbcClient jdbcClient(@Qualifier("dataSource") DataSource dataSource) {
        return JdbcClient.create(dataSource);
    }

    /** Only for flows that must query before a workspace identity is known. */
    @Bean("bootstrapJdbcClient")
    public JdbcClient bootstrapJdbcClient(@Qualifier("bootstrapDataSource") DataSource bootstrap) {
        return JdbcClient.create(bootstrap);
    }

    /** Transaction manager for bootstrap operations that must not open an RLS connection. */
    @Bean("bootstrapTransactionManager")
    public PlatformTransactionManager bootstrapTransactionManager(
            @Qualifier("bootstrapDataSource") DataSource bootstrap) {
        return new DataSourceTransactionManager(bootstrap);
    }
}
