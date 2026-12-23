package tn.esprit.campride.camping.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PublicateurEvenementsTest {

    @Test
    void unRefusNeMarqueRienEtRetientLaSuiteDeLaMemeSortie() {
        UUID sortie = UUID.randomUUID();
        EvenementSortant refuse = evenement(sortie, "refuse");
        EvenementSortant suivant = evenement(sortie, "suivant");
        EvenementSortant ailleurs = evenement(UUID.randomUUID(), "ailleurs");
        EvenementSortantRepository outbox = mock(EvenementSortantRepository.class);
        when(outbox.findTop100ByPublishedAtIsNullOrderById()).thenReturn(List.of(refuse, suivant, ailleurs));

        List<String> envoyes = new ArrayList<>();
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        doAnswer(appel -> {
            String corps = new String(appel.<Message>getArgument(2).getBody(), StandardCharsets.UTF_8);
            envoyes.add(corps);
            appel.<CorrelationData>getArgument(3).getFuture()
                    .complete(new CorrelationData.Confirm(!corps.equals("refuse"), null));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));

        new PublicateurEvenements(outbox, rabbit, Clock.systemUTC(), true).publier();

        assertThat(envoyes).containsExactly("refuse", "ailleurs");
        assertThat(refuse.getPublishedAt()).isNull();
        assertThat(suivant.getPublishedAt()).isNull();
        assertThat(ailleurs.getPublishedAt()).isNotNull();
    }

    private static EvenementSortant evenement(UUID sortie, String corps) {
        return new EvenementSortant(UUID.randomUUID(), sortie, "outing.changed", corps, LocalDateTime.now());
    }
}
