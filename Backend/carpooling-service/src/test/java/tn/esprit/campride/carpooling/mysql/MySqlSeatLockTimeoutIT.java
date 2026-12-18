package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.service.IBlocagePlacesService;
import tn.esprit.campride.carpooling.service.ITrajetService;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * Row-lock waits on real MySQL with the production configuration: Hikari's connection-init-sql sets the SESSION
 * innodb_lock_wait_timeout (CARPOOLING_LOCK_WAIT_SECONDS, default 5) on every physical connection, the global MySQL
 * setting is never touched, and a blocked request fails with the lock failure (HTTP 503 + Retry-After) after about
 * that long. All waits are bounded.
 */
class MySqlSeatLockTimeoutIT {

    private static final long SAFETY_SECONDS = 60;

    private static ConcurrencyEnv env;
    private static long globalTimeoutAtStart;

    @BeforeAll
    static void start() {
        env = new ConcurrencyEnv();
        globalTimeoutAtStart = globalTimeout(env);
    }

    @AfterAll
    static void stop() {
        try {
            assertThat(globalTimeout(env)).as("global innodb_lock_wait_timeout is never modified")
                    .isEqualTo(globalTimeoutAtStart);
            ConcurrencyEnv.writeReport("mysql-lock-timeout-report.txt");
        } finally {
            env.close();
        }
    }

    private static long globalTimeout(ConcurrencyEnv e) {
        return e.verify.queryForObject("select @@global.innodb_lock_wait_timeout", Long.class);
    }

    private record Timed(Object result, long millis) {
    }

    private static MockMvc mockMvc(ConcurrencyEnv e) {
        return MockMvcBuilders.webAppContextSetup((WebApplicationContext) e.ctx).apply(springSecurity()).build();
    }

    private static MvcResult postBlocage(MockMvc mvc, UUID trajetId, UUID reservation) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.post("/api/trajets/{id}/blocages", trajetId)
                .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_carpooling.blocages.write")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reservationId\":\"" + reservation + "\",\"nombrePlaces\":1}")).andReturn();
    }

    /** Holds the trip row lock (the locking read the service uses) in an uncommitted transaction until released. */
    private static final class Holder implements AutoCloseable {
        final CountDownLatch locked = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        final Future<?> done;

        Holder(ConcurrencyEnv e, UUID trajetId) throws Exception {
            TransactionTemplate tx = new TransactionTemplate(e.bean(PlatformTransactionManager.class));
            TrajetRepository repo = e.bean(TrajetRepository.class);
            done = pool.submit(() -> tx.execute(status -> {
                repo.findByIdForUpdate(trajetId).orElseThrow();
                locked.countDown();
                try {
                    release.await(SAFETY_SECONDS + 30, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }));
            assertThat(locked.await(30, TimeUnit.SECONDS)).as("holder owns the row lock").isTrue();
        }

        @Override
        public void close() throws Exception {
            release.countDown();
            try {
                done.get(30, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(30, TimeUnit.SECONDS);
            }
        }
    }

    private static Callable<Object> timed(Callable<Object> call) {
        return () -> {
            long start = System.nanoTime();
            Object result;
            try {
                result = call.call();
            } catch (Throwable t) {
                result = t;
            }
            return new Timed(result, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        };
    }

    /** Observer task: polls (bounded) until n transactions are in LOCK WAIT at once; returns the highest count seen. */
    private static Callable<Object> awaitWaiters(ConcurrencyEnv e, int n) {
        return () -> {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            int max = 0;
            while (max < n && System.nanoTime() < deadline) {
                max = Math.max(max, e.lockWaiters());
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
            }
            return max;
        };
    }

    @Test
    void sessionLockWaitIsFiveSecondsOnEveryPhysicalConnection_andTheGlobalSettingIsUntouched() throws Exception {
        DataSource ds = env.bean(DataSource.class);
        List<Connection> held = new ArrayList<>();
        Set<Long> physical = new HashSet<>();
        try {
            for (int i = 0; i < 12; i++) { // all held at once, so the pool must open 12 distinct physical connections
                Connection c = ds.getConnection();
                held.add(c);
                try (var st = c.createStatement(); var rs = st.executeQuery(
                        "select connection_id(), @@session.innodb_lock_wait_timeout, @@global.innodb_lock_wait_timeout")) {
                    rs.next();
                    physical.add(rs.getLong(1));
                    assertThat(rs.getLong(2)).as("session timeout of connection " + rs.getLong(1)).isEqualTo(5);
                    assertThat(rs.getLong(3)).as("global timeout").isEqualTo(globalTimeoutAtStart);
                }
            }
        } finally {
            for (Connection c : held) {
                c.close();
            }
        }
        assertThat(physical).hasSize(12);
        assertThat(globalTimeoutAtStart).isEqualTo(50);
        ConcurrencyEnv.record("8a. innodb_lock_wait_timeout on 12 physical connections", "1x",
                "session=5 on all 12 (distinct connection ids); global=" + globalTimeoutAtStart + " (unchanged)");
    }

    @Test
    void blockedRequestsFailAfterAboutFiveSeconds_acrossIndependentConnections_with503OverHttp() throws Exception {
        Trajet t = env.trajet(2);
        UUID trajetId = t.getId();
        IBlocagePlacesService service = env.bean(IBlocagePlacesService.class);
        ITrajetService trajets = env.bean(ITrajetService.class);
        MockMvc mvc = mockMvc(env);
        // warm every code path on another trip first, so the measured waits are not skewed by first-use class loading
        Trajet warm = env.trajet(2);
        service.bloquerPlaces(warm.getId(), ConcurrencyEnv.req(UUID.randomUUID(), 1));
        assertThat(postBlocage(mvc, warm.getId(), UUID.randomUUID()).getResponse().getStatus()).isEqualTo(201);
        trajets.annulerTrajet(warm.getId(), warm.getConducteurId());
        long timeoutsBefore = env.lockTimeouts();

        List<Object> outcomes;
        try (Holder holder = new Holder(env, trajetId)) {
            outcomes = ConcurrencyEnv.race(List.of(
                    timed(() -> service.bloquerPlaces(trajetId, ConcurrencyEnv.req(UUID.randomUUID(), 1))),
                    timed(() -> service.bloquerPlaces(trajetId, ConcurrencyEnv.req(UUID.randomUUID(), 1))),
                    timed(() -> trajets.annulerTrajet(trajetId, t.getConducteurId())),
                    timed(() -> postBlocage(mvc, trajetId, UUID.randomUUID())),
                    awaitWaiters(env, 4)));
        }

        long min = Long.MAX_VALUE;
        long max = 0;
        for (int i = 0; i < 4; i++) {
            Timed timed = (Timed) outcomes.get(i);
            min = Math.min(min, timed.millis());
            max = Math.max(max, timed.millis());
            assertThat(timed.millis()).as("worker " + i + " wait").isBetween(4_500L, 10_000L);
            if (i < 3) {
                assertThat(timed.result()).isInstanceOf(org.springframework.dao.PessimisticLockingFailureException.class);
            }
        }
        MvcResult http = (MvcResult) ((Timed) outcomes.get(3)).result();
        assertThat(http.getResponse().getStatus()).isEqualTo(503);
        assertThat(http.getResponse().getHeader("Retry-After")).isEqualTo("1");
        assertThat(http.getResponse().getContentType()).startsWith("application/json");
        assertThat(http.getResponse().getContentAsString()).contains("\"status\":503")
                .contains("Ressource temporairement verrouillee").doesNotContain("select ").doesNotContain("jdbc:")
                .doesNotContain("Lock wait");
        assertThat(env.lockTimeouts() - timeoutsBefore).isEqualTo(4);
        assertThat((Integer) outcomes.get(4)).as("four independent connections waiting on the row lock at once")
                .isEqualTo(4);

        // nothing partially written, no seat lost, nothing cancelled
        assertThat(env.seats(trajetId)).isEqualTo(2);
        assertThat(env.statut(trajetId)).isEqualTo("PUBLIE");
        assertThat(env.holds(trajetId)).isZero();
        assertThat(env.verify.queryForObject("select count(*) from outbox_event where aggregate_id = ?",
                Integer.class, trajetId.toString())).isZero();
        // retry after the lock release succeeds, through the service and over HTTP
        assertThat(service.bloquerPlaces(trajetId, ConcurrencyEnv.req(UUID.randomUUID(), 1)).cree()).isTrue();
        assertThat(postBlocage(mvc, trajetId, UUID.randomUUID()).getResponse().getStatus()).isEqualTo(201);
        assertThat(env.seats(trajetId)).isZero();
        assertThat(env.holds(trajetId)).isEqualTo(2);
        assertThat(globalTimeout(env)).isEqualTo(globalTimeoutAtStart);

        ConcurrencyEnv.record("8b. blocked requests, default 5 s (3 service calls + 1 HTTP)", "1x",
                "all failed after " + min + "-" + max + " ms; 4 transactions in LOCK WAIT at once; InnoDB timeouts +4");
        ConcurrencyEnv.record("8b. HTTP response of the blocked request", "1x",
                "503, Retry-After: 1, JSON error DTO, no SQL/JDBC detail");
        ConcurrencyEnv.record("8b. state after the timeouts", "1x",
                "seats 2, status PUBLIE, 0 holds, 0 outbox events; retries succeed (service + HTTP 201)");
    }

    @Test
    void theTimeoutIsConfigurableThroughCarpoolingLockWaitSeconds() throws Exception {
        try (ConcurrencyEnv custom = new ConcurrencyEnv("--CARPOOLING_LOCK_WAIT_SECONDS=2")) {
            JdbcTemplate app = new JdbcTemplate(custom.bean(DataSource.class));
            assertThat(app.queryForObject("select @@session.innodb_lock_wait_timeout", Long.class)).isEqualTo(2);
            assertThat(globalTimeout(custom)).isEqualTo(globalTimeoutAtStart);

            Trajet t = custom.trajet(2);
            IBlocagePlacesService service = custom.bean(IBlocagePlacesService.class);
            Timed timed;
            try (Holder holder = new Holder(custom, t.getId())) {
                timed = (Timed) timed(() -> service.bloquerPlaces(t.getId(), ConcurrencyEnv.req(UUID.randomUUID(), 1)))
                        .call();
            }
            assertThat(timed.result()).isInstanceOf(org.springframework.dao.PessimisticLockingFailureException.class);
            assertThat(timed.millis()).isBetween(1_500L, 6_000L);
            assertThat(custom.seats(t.getId())).isEqualTo(2);
            assertThat(custom.holds(t.getId())).isZero();
            assertThat(service.bloquerPlaces(t.getId(), ConcurrencyEnv.req(UUID.randomUUID(), 1)).cree()).isTrue();
            ConcurrencyEnv.record("8c. override CARPOOLING_LOCK_WAIT_SECONDS=2", "1x",
                    "session=2, blocked request failed after " + timed.millis() + " ms; global unchanged; retry ok");
        }
    }
}
