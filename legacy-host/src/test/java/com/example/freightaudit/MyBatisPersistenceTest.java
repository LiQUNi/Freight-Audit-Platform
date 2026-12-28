package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * MB-00..MB-06: the MyBatis factory is built on the tenant-scoped DataSource, shares the
 * Spring transaction and its RLS context, keeps no second-level cache and cannot read another
 * tenant even with an explicit id.
 */
class MyBatisPersistenceTest {
    private static final String ROLE = "s01_runtime";

    @Test
    void mapperSharesTenantTransactionConnectionAndIdentity() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("s01_mybatis")) {
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()).load().migrate();
            try (var owner = pool(pg, pg.getUsername(), pg.getPassword())) {
                var admin = new JdbcTemplate(owner);
                String password = UUID.randomUUID().toString();
                admin.execute("create role " + ROLE + " login password '" + password + "' nosuperuser nobypassrls nocreatedb nocreaterole");
                admin.execute("grant usage on schema public to " + ROLE);
                admin.execute("grant select,insert,update,delete on all tables in schema public to " + ROLE);
                admin.execute("grant usage,select on all sequences in schema public to " + ROLE);
                admin.execute("grant execute on all functions in schema public to " + ROLE);
                admin.update("insert into app_user(username,password_hash,role,space) values('alice','unused','OWNER','user:alice'),('bob','unused','OWNER','user:bob')");
                UUID alice = dataset(admin, "user:alice", "alice-data");
                UUID bob = dataset(admin, "user:bob", "bob-data");
                try (var runtime = pool(pg, ROLE, password); var scoped = new TenantDataSource(runtime)) {
                    var jdbc = new JdbcTemplate(scoped);
                    var plain = new JdbcTemplate(runtime);
                    var access = new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var transactions = new TenantTransactions(new DataSourceTransactionManager(scoped), TestMappers.tenants(scoped), access);
                    SqlSessionFactory factory = MyBatisPersistenceConfiguration.sessionFactory(scoped);
                    var mapper = new SqlSessionTemplate(factory).getMapper(ProbeMapper.class);

                    /* MB-00 controlled configuration and single wrapped DataSource */
                    assertSame(scoped, factory.getConfiguration().getEnvironment().getDataSource());
                    assertFalse(factory.getConfiguration().isCacheEnabled());
                    assertTrue(factory.getConfiguration().getCacheNames().isEmpty(), "no <cache> namespaces");
                    assertEquals(LocalCacheScope.STATEMENT, factory.getConfiguration().getLocalCacheScope());

                    /* MB-01 same backend pid, tenant and actor inside the tenant transaction */
                    login("alice");
                    var aliceContext = access.current();
                    transactions.read(aliceContext, () -> {
                        assertEquals("user:alice", mapper.tenant());
                        assertEquals("alice", mapper.actor());
                        assertEquals(ROLE, mapper.currentUser());
                        assertEquals(jdbc.queryForObject("select pg_backend_pid()", Integer.class), mapper.backendPid());
                        assertEquals(1, mapper.datasetCount());
                        return null;
                    });

                    /* MB-02 JDBC insert visible to the mapper in one transaction; rollback leaves no row */
                    UUID rolled = UUID.randomUUID();
                    assertThrows(IllegalStateException.class, () -> transactions.write(aliceContext, () -> {
                        jdbc.update("insert into dataset(id,name,kind,sha256,body,created_by,space,scheduled)"
                                + " values(?,'rolled','PARCEL',repeat('a',64),'{}','test','user:alice',false)", rolled);
                        assertEquals("rolled", mapper.datasetName(rolled.toString()));
                        throw new IllegalStateException("forced failure");
                    }));
                    assertEquals(1, mapper.datasetCount(), "rolled back insert must not exist");
                    UUID committed = UUID.randomUUID();
                    transactions.write(aliceContext, () -> {
                        jdbc.update("insert into dataset(id,name,kind,sha256,body,created_by,space,scheduled)"
                                + " values(?,'committed','PARCEL',repeat('a',64),'{}','test','user:alice',false)", committed);
                        return null;
                    });
                    assertEquals(2, mapper.datasetCount(), "committed insert is visible to a new read");

                    /* MB-03 a JDBC update inside the same transaction is not shadowed by the mapper cache */
                    transactions.write(aliceContext, () -> {
                        assertEquals("alice-data", mapper.datasetName(alice.toString()));
                        jdbc.update("update dataset set name='alice-renamed' where id=?", alice);
                        assertEquals("alice-renamed", mapper.datasetName(alice.toString()));
                        return null;
                    });
                    assertEquals("alice-renamed", mapper.datasetName(alice.toString()));

                    /* MB-04 pool size 1: tenant switches, missing context and rollback do not leak */
                    assertEquals(Set.of(alice.toString(), committed.toString()), Set.copyOf(ids(mapper)));
                    login("bob");
                    assertEquals(List.of(bob.toString()), ids(mapper));
                    SecurityContextHolder.clearContext();
                    com.example.freightaudit.security.IdentityContext.clear();
                    assertEquals(0, mapper.datasetCount(), "no identity means no rows");
                    login("alice");
                    assertEquals(2, mapper.datasetCount());
                    assertThrows(IllegalStateException.class, () -> transactions.write(aliceContext, () -> {
                        jdbc.update("update dataset set name='tx-only' where id=?", alice);
                        throw new IllegalStateException("rollback keeps the pooled connection clean");
                    }));
                    assertEquals("alice-renamed", mapper.datasetName(alice.toString()));

                    /* MB-05 runtime role is neither owner nor bypassrls; an explicit foreign id is invisible */
                    login("alice");
                    assertNull(mapper.datasetName(bob.toString()));
                    assertEquals(0, plain.queryForObject("select count(*) from dataset", Integer.class));
                    assertFalse(plain.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user", Boolean.class));
                    assertEquals(0, plain.queryForObject("select count(*) from pg_class where relowner=(select oid from pg_roles where rolname=current_user)", Integer.class));

                    /* MB-06 worker threads get the recorded tenant only, and are cleaned afterwards */
                    // V3-03-C：已认证会话不接受与之不一致的 worker 提示，直接拒绝（连接期不再回退身份表）。
                    var rejected=assertThrows(org.mybatis.spring.MyBatisSystemException.class,
                            () -> TenantDataSource.inWorker("user:bob", mapper::datasetCount),
                            "an authenticated session keeps its own tenant; a worker hint cannot switch it");
                    assertInstanceOf(org.springframework.security.access.AccessDeniedException.class,rejected.getMostSpecificCause());
                    SecurityContextHolder.clearContext();
                    com.example.freightaudit.security.IdentityContext.clear();
                    assertEquals(1, TenantDataSource.inWorker("user:bob", mapper::datasetCount));
                    assertEquals(0, mapper.datasetCount());
                    try (var threads = Executors.newFixedThreadPool(2)) {
                        for (int i = 0; i < 8; i++) {
                            String tenant = i % 2 == 0 ? "user:alice" : "user:bob";
                            int expected = i % 2 == 0 ? 2 : 1;
                            assertEquals(expected, threads.submit(() -> TenantDataSource.inWorker(tenant, mapper::datasetCount)).get());
                            assertEquals(0, threads.submit(mapper::datasetCount).get());
                        }
                    }
                    SecurityContextHolder.clearContext();
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }
        }
    }

    private static List<String> ids(ProbeMapper mapper) {
        return mapper.datasets().stream().map(row -> String.valueOf(row.get("id"))).toList();
    }

    private static UUID dataset(JdbcTemplate admin, String space, String name) {
        UUID id = UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space,scheduled)"
                + " values(?,'" + name + "','PARCEL',repeat(md5('" + name + "'),2),'{}','fixture',?,false)", id, space);
        return id;
    }

    private static void login(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(username, null, List.of()));
        // V3-03-C：连接期不再查身份表，测试直读时显式绑定已解析租户。
        com.example.freightaudit.security.IdentityContext.clear();
        com.example.freightaudit.security.IdentityContext.open("user:"+username, username, null);
    }

    private static HikariDataSource pool(PostgreSQLContainer<?> pg, String username, String password) {
        var config = new HikariConfig();
        config.setJdbcUrl(pg.getJdbcUrl());
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(0);
        return new HikariDataSource(config);
    }

    @org.junit.jupiter.api.AfterEach void clearIdentityBinding(){com.example.freightaudit.security.IdentityContext.clear();SecurityContextHolder.clearContext();}
}
