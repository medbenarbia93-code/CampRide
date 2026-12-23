package tn.esprit.campride.carpooling.mysql;

import tn.esprit.campride.carpooling.CarpoolingServiceApplication;
import tn.esprit.campride.carpooling.client.UserServiceClient;
import tn.esprit.campride.carpooling.dto.UserResponseDTO;
import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.EvenementTraite;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import tn.esprit.campride.carpooling.repository.EtapeRepository;
import tn.esprit.campride.carpooling.repository.EvenementTraiteRepository;
import tn.esprit.campride.carpooling.repository.OutboxEventRepository;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;

/**
 * Starts the real application (servlet web server on a random port, production wiring) against one throw-away MySQL
 * database. The configuration is the PRODUCTION src/main/resources/application.yml, loaded by file location because
 * the test application.yml shadows it on the classpath; only the datasource and the external services (config
 * server, Eureka, RabbitMQ listeners, schedulers) are overridden, as command-line arguments (highest precedence).
 * Flyway, ddl-auto and the migration strategy are never touched, so nothing here calls Flyway by hand.
 */
final class StartupSupport {

    /** Order in which Flyway finished migrating and JPA started building its EntityManagerFactory. */
    static final List<String> EVENTS = Collections.synchronizedList(new ArrayList<>());

    private StartupSupport() {
    }

    /**
     * Test-only fault injection: while armed, the first call of one repository method whose arguments match fails with
     * the given exception, i.e. after whatever the transaction had already flushed. Disarmed by default.
     */
    static final class FaultInjection {
        private record Fault(Class<?> type, String method, Predicate<Object[]> when, RuntimeException failure) {
        }

        private static volatile Fault fault;

        private FaultInjection() {
        }

        /** BlocagePlacesRepository.saveAndFlush of the hold of this reservation (seat blocking). */
        static void arm(UUID reservation, RuntimeException toThrow) {
            fault = new Fault(BlocagePlacesRepository.class, "saveAndFlush",
                    a -> a[0] instanceof BlocagePlaces b && reservation.equals(b.getReservationId()), toThrow);
        }

        /** EvenementTraiteRepository.saveAndFlush of this event id: the ledger write, last step of an event. */
        static void armLedger(UUID eventId, RuntimeException toThrow) {
            fault = new Fault(EvenementTraiteRepository.class, "saveAndFlush",
                    a -> a[0] instanceof EvenementTraite e && eventId.equals(e.getEventId()), toThrow);
        }

        /** BlocagePlacesRepository.saveAllAndFlush of holds of this trip: last step of an expiration. */
        static void armExpirationSave(UUID trajetId, RuntimeException toThrow) {
            fault = new Fault(BlocagePlacesRepository.class, "saveAllAndFlush", a -> {
                for (Object o : (Iterable<?>) a[0]) {
                    if (o instanceof BlocagePlaces b && trajetId.equals(b.getTrajet().getId())) {
                        return true;
                    }
                }
                return false;
            }, toThrow);
        }

        /** Generic one-shot fault on {@code type.method} when the arguments match. */
        static void arm(Class<?> type, String method, Predicate<Object[]> when, RuntimeException toThrow) {
            fault = new Fault(type, method, when, toThrow);
        }

        static void disarm() {
            fault = null;
        }

        static <T> T wrap(Class<T> type, T delegate) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                    (proxy, method, args) -> {
                        Fault armed = fault;
                        if (armed != null && armed.type() == type && armed.method().equals(method.getName())
                                && args != null && armed.when().test(args)) {
                            fault = null; // one shot
                            throw armed.failure();
                        }
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }));
        }
    }

    /** Run while a driver verification is "in flight"; lets a test act during the remote call. */
    static volatile Runnable duringVerification = () -> { };

    private static UserServiceClient activeDriverUserService() {
        return id -> {
            duringVerification.run();
            UserResponseDTO user = new UserResponseDTO();
            user.setKeycloakSubject(id.toString());
            user.setStatut("ACTIF");
            user.setRoles(List.of("CONDUCTEUR"));
            return user;
        };
    }

    /** The application's Clock, switchable to a fixed instant by the test; the system clock when not set. */
    static final class TestClock extends Clock {
        private static volatile Instant fixed;
        private final Clock base;

        TestClock(Clock base) {
            this.base = base;
        }

        static void set(Instant instant) {
            fixed = instant;
        }

        static void reset() {
            fixed = null;
        }

        @Override
        public ZoneId getZone() {
            return base.getZone();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new TestClock(base.withZone(zone));
        }

        @Override
        public Instant instant() {
            Instant f = fixed;
            return f != null ? f : base.instant();
        }
    }

    /** Plain (not @Configuration) on purpose: it must never be picked up by component scanning of other tests. */
    static class Probe {
        @Bean
        static BeanPostProcessor jpaStartProbe() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessBeforeInitialization(Object bean, String beanName) {
                    if (bean instanceof LocalContainerEntityManagerFactoryBean) {
                        EVENTS.add("jpa-initializing");
                    }
                    return bean;
                }

                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof BlocagePlacesRepository repo) {
                        return FaultInjection.wrap(BlocagePlacesRepository.class, repo);
                    }
                    if (bean instanceof EvenementTraiteRepository repo) {
                        return FaultInjection.wrap(EvenementTraiteRepository.class, repo);
                    }
                    if (bean instanceof EtapeRepository repo) {
                        return FaultInjection.wrap(EtapeRepository.class, repo);
                    }
                    if (bean instanceof OutboxEventRepository repo) {
                        return FaultInjection.wrap(OutboxEventRepository.class, repo);
                    }
                    if (bean instanceof UserServiceClient) {
                        return activeDriverUserService(); // User Service is an external boundary: never called
                    }
                    return bean instanceof Clock clock && !(bean instanceof TestClock) ? new TestClock(clock) : bean;
                }
            };
        }

        @Bean
        Callback flywayFinishedProbe() {
            return new Callback() {
                @Override
                public boolean supports(Event event, Context context) {
                    return event == Event.AFTER_MIGRATE_OPERATION_FINISH;
                }

                @Override
                public boolean canHandleInTransaction(Event event, Context context) {
                    return true;
                }

                @Override
                public void handle(Event event, Context context) {
                    EVENTS.add("flyway-finished");
                }

                @Override
                public String getCallbackName() {
                    return "test-flyway-finished-probe";
                }
            };
        }
    }

    static String productionConfigLocation() {
        try {
            Enumeration<URL> all = StartupSupport.class.getClassLoader().getResources("application.yml");
            while (all.hasMoreElements()) {
                URL url = all.nextElement();
                if (url.getPath().contains("/classes/") && !url.getPath().contains("/test-classes/")) {
                    return url.toExternalForm();
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException("production application.yml not found on the classpath");
    }

    /** @param extra additional --key=value arguments, e.g. --carpooling.migration.legacy-baseline=true */
    static ConfigurableApplicationContext start(String database, String... extra) {
        EVENTS.clear();
        List<String> args = new ArrayList<>(List.of(
                "--spring.config.location=" + productionConfigLocation(),
                "--spring.datasource.url=" + MigrationSupport.url(database),
                "--spring.datasource.username=" + AbstractMySqlIT.MYSQL.getUsername(),
                "--spring.datasource.password=" + AbstractMySqlIT.MYSQL.getPassword(),
                "--server.port=0",
                "--spring.main.banner-mode=off",
                // external services stay out of the test
                "--spring.cloud.config.enabled=false",
                "--spring.cloud.config.import-check.enabled=false",
                "--eureka.client.enabled=false",
                "--spring.rabbitmq.listener.simple.auto-startup=false",
                "--carpooling.blocages.expiration.enabled=false",
                "--carpooling.outbox.publisher.enabled=false"));
        args.addAll(List.of(extra));
        if (args.stream().noneMatch(a -> a.startsWith("--spring.datasource.hikari.maximum-pool-size="))) {
            args.add("--spring.datasource.hikari.maximum-pool-size=3");
        }
        return new SpringApplicationBuilder(CarpoolingServiceApplication.class, Probe.class)
                .run(args.toArray(new String[0]));
    }
}
