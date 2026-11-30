package com.server;

import com.server.service.SetupChecks;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.relational.SchemaManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What every start does to the database (security review, 30 Oct 2026):
 * <ul>
 *   <li>S-H9: the server never runs while a quantity column is still a whole number;</li>
 *   <li>S-M23: schema.sql and data.sql, on a database they have already brought up to date, take no
 *       lock that an ordinary write holds up, so a start never makes every firm's billing wait. A new
 *       ALTER TABLE or CREATE INDEX added to either without its check (a DO block, see the top of
 *       data.sql) fails this test;</li>
 *   <li>31 Oct 2026: schema.sql makes every table and column the entities need, as Hibernate would
 *       (Hibernate only checks them now).</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class StartupSchemaTest {

    @Autowired private DataSource dataSource;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Value("${spring.datasource.url}") private String datasourceUrl;
    @Value("${spring.datasource.username}") private String datasourceUser;
    @Value("${spring.datasource.password}") private String datasourcePassword;

    @Test
    void aWholeNumberQuantityColumn_stopsTheStart() throws Exception {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (Statement s = c.createStatement()) {
                // As before 27 Oct 2026 (in this transaction only; rolled back below).
                s.execute("ALTER TABLE purchase_plans ALTER COLUMN quantity TYPE integer");
                SetupChecks checks = new SetupChecks(new JdbcTemplate(new SingleConnectionDataSource(c, true)));
                assertThatThrownBy(checks::requireDecimalQuantities)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("purchase_plans.quantity")
                        .hasMessageContaining("won't start");
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
        // As the database is (every column decimal): nothing to stop.
        new SetupChecks(new JdbcTemplate(dataSource)).requireDecimalQuantities();
    }

    /**
     * schema.sql makes what Hibernate would make for the entities (31 Oct 2026: Hibernate only checks the
     * schema now, ddl-auto=validate): Hibernate makes its tables in one empty schema, schema.sql in another,
     * and every table, column (type, NOT NULL, identity), key, unique rule, foreign key and enum rule must
     * be the same, and Hibernate's own check must pass on schema.sql's. An entity field without its column
     * in schema.sql fails here.
     */
    @Test
    void schemaSql_makesWhatTheEntitiesNeed() throws Exception {
        SchemaManager schemas = entityManagerFactory.unwrap(SessionFactoryImplementor.class).getSchemaManager();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP SCHEMA IF EXISTS check_hibernate CASCADE; DROP SCHEMA IF EXISTS check_schema_sql CASCADE");
        try {
            schemas.forSchema("check_hibernate").exportMappedObjects(true);
            try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
                s.execute("CREATE SCHEMA check_schema_sql; SET search_path = check_schema_sql");
                try {
                    ScriptUtils.executeSqlScript(c, new ClassPathResource("schema.sql"));
                    // Run twice: the second run finds everything there and changes nothing.
                    ScriptUtils.executeSqlScript(c, new ClassPathResource("schema.sql"));
                } finally {
                    s.execute("RESET search_path");
                }
            }
            List<String> hibernate = describe(jdbc, "check_hibernate");
            List<String> schemaSql = describe(jdbc, "check_schema_sql");
            assertThat(hibernate).as("Hibernate made no tables").isNotEmpty();
            assertThat(schemaSql.stream().filter(d -> !hibernate.contains(d)).toList())
                    .as("schema.sql makes these, the entities don't need them").isEmpty();
            assertThat(hibernate.stream().filter(d -> !schemaSql.contains(d)).toList())
                    .as("the entities need these, schema.sql doesn't make them (add them to its lists)").isEmpty();
            schemas.forSchema("check_schema_sql").validateMappedObjects();
        } finally {
            jdbc.execute("DROP SCHEMA IF EXISTS check_hibernate CASCADE; DROP SCHEMA IF EXISTS check_schema_sql CASCADE");
        }
    }

    /**
     * A brand-new database (30 Nov 2026: the start failed there, its checks still reading the removed
     * subscription_payments table, which an older database still had): schema.sql and data.sql make an
     * empty database, and the startup checks run on it without an error and find nothing to report.
     */
    @Test
    void startupChecks_onAFreshDatabase_run() throws Exception {
        JdbcTemplate admin = new JdbcTemplate(dataSource);
        String fresh = "munim_fresh_check";
        admin.execute("DROP DATABASE IF EXISTS " + fresh + " WITH (FORCE)");
        admin.execute("CREATE DATABASE " + fresh);
        try (Connection c = DriverManager.getConnection(
                datasourceUrl.replaceFirst("/[^/?]+(\\?|$)", "/" + fresh + "$1"), datasourceUser, datasourcePassword)) {
            ScriptUtils.executeSqlScript(c, new ClassPathResource("schema.sql"));
            ScriptUtils.executeSqlScript(c, new ClassPathResource("data.sql"));
            SetupChecks checks = new SetupChecks(new JdbcTemplate(new SingleConnectionDataSource(c, true)));
            assertThat(checks.warnings()).isEmpty();
            checks.requireDecimalQuantities();
        } finally {
            admin.execute("DROP DATABASE IF EXISTS " + fresh + " WITH (FORCE)");
        }
    }

    /** Every column, key, unique rule, foreign key and check in a schema, one line each, names of unique rules aside. */
    private static List<String> describe(JdbcTemplate jdbc, String schema) {
        return jdbc.queryForList("""
                SELECT 'column ' || c.relname || '.' || a.attname || ' ' || format_type(a.atttypid, a.atttypmod)
                       || CASE WHEN a.attnotnull THEN ' not null' ELSE '' END
                       || CASE WHEN a.attidentity <> '' THEN ' identity' ELSE '' END
                  FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid
                 WHERE c.relnamespace = to_regnamespace(?) AND c.relkind = 'r' AND c.relname <> 'app_migrations'
                   AND a.attnum > 0 AND NOT a.attisdropped
                UNION ALL
                SELECT CASE k.contype WHEN 'p' THEN 'key ' WHEN 'u' THEN 'unique ' WHEN 'f' THEN 'foreign key ' || k.conname || ' '
                                      ELSE 'check ' || k.conname || ' ' END
                       || t.relname || ' (' || (SELECT string_agg(a.attname, ', ' ORDER BY o.n)
                                                  FROM unnest(k.conkey) WITH ORDINALITY o (attnum, n)
                                                  JOIN pg_attribute a ON a.attrelid = k.conrelid AND a.attnum = o.attnum) || ')'
                       || CASE k.contype WHEN 'f' THEN ' -> ' || (SELECT r.relname FROM pg_class r WHERE r.oid = k.confrelid)
                                         WHEN 'c' THEN ' ' || pg_get_constraintdef(k.oid) ELSE '' END
                  FROM pg_constraint k JOIN pg_class t ON t.oid = k.conrelid
                 WHERE k.connamespace = to_regnamespace(?) AND t.relname <> 'app_migrations'
                ORDER BY 1
                """, String.class, schema, schema);
    }

    @Test
    void schemaAndDataSql_onAnUpToDateDatabase_waitForNoWriter() throws Exception {
        try (Connection writer = dataSource.getConnection(); Connection start = dataSource.getConnection()) {
            writer.setAutoCommit(false);
            try (Statement w = writer.createStatement(); Statement s = start.createStatement()) {
                String tables;
                try (ResultSet rs = w.executeQuery(
                        "SELECT string_agg(quote_ident(tablename), ', ') FROM pg_tables WHERE schemaname = current_schema()")) {
                    rs.next();
                    tables = rs.getString(1);
                }
                // What any open write transaction holds on a table it writes to.
                w.execute("LOCK TABLE " + tables + " IN ROW EXCLUSIVE MODE");
                // A statement that waited for that lock fails here ("canceling statement due to lock timeout").
                s.execute("SET lock_timeout = '2s'");
                ScriptUtils.executeSqlScript(start, new ClassPathResource("schema.sql"));
                ScriptUtils.executeSqlScript(start, new ClassPathResource("data.sql"));
            } finally {
                writer.rollback();
                writer.setAutoCommit(true);
                try (Statement s = start.createStatement()) {
                    s.execute("RESET lock_timeout");
                }
            }
        }
    }
}
