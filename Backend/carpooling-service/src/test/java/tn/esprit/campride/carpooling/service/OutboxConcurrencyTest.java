package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;

import tn.esprit.campride.carpooling.config.ClockConfig;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.context.annotation.Import;
import tn.esprit.campride.carpooling.entity.OutboxEvent;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.enums.StatutOutbox;
import tn.esprit.campride.carpooling.repository.OutboxEventRepository;
import tn.esprit.campride.carpooling.service.OutboxService.MessageSortant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Committed rows, real threads, latch start gate: concurrent publishers must never share an event. */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({OutboxService.class, ClockConfig.class, JacksonAutoConfiguration.class})
class OutboxConcurrencyTest {

    @Autowired OutboxEventRepository repository;
    @Autowired OutboxService service; // proxied: claims run in real, independent transactions

    @AfterEach
    void cleanUp() {
        repository.deleteAll();
    }

    @Test
    void concurrentWorkers_claimEachEventExactlyOnce() throws Exception {
        int events = 12;
        for (int i = 0; i < events; i++) {
            OutboxEvent o = new OutboxEvent();
            o.setEventId(UUID.randomUUID());
            o.setAggregateId(UUID.randomUUID());
            o.setEventType("RidePublished");
            o.setRoutingKey("ride.published");
            o.setPayload("{}");
            o.setStatut(StatutOutbox.EN_ATTENTE);
            o.setCreatedAt(java.time.LocalDateTime.now().minusMinutes(1));
            o.setNextAttemptAt(java.time.LocalDateTime.now().minusMinutes(1));
            repository.save(o);
        }

        int workers = 4;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<List<MessageSortant>>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                String worker = "worker-" + w;
                Callable<List<MessageSortant>> task = () -> {
                    ready.countDown();
                    go.await();
                    List<MessageSortant> mine = new ArrayList<>();
                    for (int i = 0; i < 6; i++) { // claim in small bounded batches until exhausted
                        mine.addAll(service.reclamer(worker, 3));
                    }
                    return mine;
                };
                futures.add(pool.submit(task));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<Long> claimedIds = new ArrayList<>();
            for (Future<List<MessageSortant>> f : futures) {
                f.get(30, TimeUnit.SECONDS).forEach(m -> claimedIds.add(m.id()));
            }

            assertThat(claimedIds).hasSize(events).doesNotHaveDuplicates();
            assertThat(repository.findAll()).allSatisfy(o -> assertThat(o.getAttempts()).isEqualTo(1));
        } finally {
            pool.shutdownNow();
        }
    }
}
