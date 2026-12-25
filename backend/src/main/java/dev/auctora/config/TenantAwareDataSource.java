package dev.auctora.config;

import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Wraps the bootstrap DataSource for runtime queries: drops privileges to the NOLOGIN
 * {@code auctora_app} role and sets {@code app.tenant_id} for the borrowed connection.
 * On {@code close()} both are reset so pooled connections never leak a tenant or a role.
 *
 * <p>Postgres enforces {@code FORCE ROW LEVEL SECURITY} on every workspace-scoped table for
 * {@code auctora_app}; the bootstrap datasource (superuser) is used only by Flyway and explicit
 * non-tenant bootstrap paths.</p>
 */
public class TenantAwareDataSource extends DelegatingDataSource {
    public static final String APP_ROLE = "auctora_app";

    public TenantAwareDataSource(DataSource targetDataSource) {
        super(targetDataSource);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrap(super.getConnection(username, password));
    }

    private Connection wrap(Connection raw) throws SQLException {
        try {
            execute(raw, "SET ROLE " + APP_ROLE);
            try (PreparedStatement ps = raw.prepareStatement("SELECT set_config('app.tenant_id', ?, false)")) {
                ps.setString(1, TenantContext.current() == null ? "" : TenantContext.current());
                ps.execute();
            }
        } catch (SQLException ex) {
            try {
                raw.close();
            } catch (SQLException ignored) {
                // preserve the original failure
            }
            throw ex;
        }
        AtomicBoolean closed = new AtomicBoolean(false);
        InvocationHandler handler = (proxy, method, args) -> {
            if ("close".equals(method.getName()) && (args == null || args.length == 0)) {
                if (closed.compareAndSet(false, true)) {
                    try {
                        execute(raw, "SELECT set_config('app.tenant_id', '', false)");
                        execute(raw, "RESET ROLE");
                    } finally {
                        raw.close();
                    }
                }
                return null;
            }
            try {
                return method.invoke(raw, args);
            } catch (java.lang.reflect.InvocationTargetException ex) {
                throw ex.getCause();
            }
        };
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, handler);
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.execute();
        }
    }
}
