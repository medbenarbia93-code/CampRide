package tn.esprit.campride.equipment.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.util.List;

/** Durable queue equipment.events with its dead-letter queue (contracts/CONTRACTS.md). */
@Configuration
public class EcouteurCamping {

    static final String QUEUE = "equipment.events";
    private static final String DLX = "campride.dlx";
    private static final String DLQ = QUEUE + ".dlq";
    private static final String DEAD_KEY = QUEUE + ".dead";
    static final List<String> CLES = List.of("outing.created", "outing.changed", "participant.left");

    private final TraitementEvenements traitement;
    private final ObjectMapper json;

    public EcouteurCamping(TraitementEvenements traitement, ObjectMapper json) {
        this.traitement = traitement;
        this.json = json;
    }

    @Bean
    static Declarables topologieEquipment() {
        TopicExchange evenements = new TopicExchange(PublicateurEvenements.EXCHANGE, true, false);
        DirectExchange rejets = new DirectExchange(DLX, true, false);
        Queue file = QueueBuilder.durable(QUEUE).deadLetterExchange(DLX).deadLetterRoutingKey(DEAD_KEY).build();
        Queue dlq = QueueBuilder.durable(DLQ).build();
        Declarables declarations = new Declarables(rejets, file, dlq,
                BindingBuilder.bind(dlq).to(rejets).with(DEAD_KEY));
        for (String cle : CLES) {
            Binding liaison = BindingBuilder.bind(file).to(evenements).with(cle);
            declarations.getDeclarables().add(liaison);
        }
        return declarations;
    }

    @RabbitListener(queues = QUEUE)
    public void recevoir(Message message) {
        EvenementCamping evenement;
        try {
            evenement = json.readValue(message.getBody(), EvenementCamping.class);
        } catch (IOException e) {
            throw new AmqpRejectAndDontRequeueException("Unreadable event");
        }
        traitement.traiter(message.getMessageProperties().getReceivedRoutingKey(), evenement);
    }
}
