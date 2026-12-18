package tn.esprit.campride.carpooling.mysql;

import tn.esprit.campride.carpooling.CarpoolingServiceApplication;
import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.UUID;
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
     * Test-only fault injection: while armed for a reservation id, the next BlocagePlacesRepository.saveAndFlush of
     * that reservation fails, i.e. after the trip's seats were already decremented and flushed.
     */
    static final class FaultInjection {
        private static volatile UUID reservationId;
        private static volatile RuntimeException failure;

        private FaultInjection() {
        }

        static void arm(UUID reservation, RuntimeException toThrow) {
            reservationId = reservation;
            failure = toThrow;
        }

        static void disarm() {
            reservationId = null;
            failure = null;
        }

        static BlocagePlacesRepository wrap(BlocagePlacesRepository delegate) {
            return (BlocagePlacesRepository) Proxy.newProxyInstance(BlocagePlacesRepository.class.getClassLoader(),
                    new Class<?>[] {BlocagePlacesRepository.class}, (proxy, method, args) -> {
                        UUID armed = reservationId;
                        if (armed != null && method.getName().equals("saveAndFlush") && args != null
                                && args[0] instanceof BlocagePlaces b && armed.equals(b.getReservationId())) {
                            throw failure;
                        }
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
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
                    return bean instanceof BlocagePlacesRepository repo ? FaultInjection.wrap(repo) : bean;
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
