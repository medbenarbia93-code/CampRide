package tn.esprit.campride.communication.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import tn.esprit.campride.communication.domain.Conversation;
import tn.esprit.campride.communication.domain.Message;
import tn.esprit.campride.communication.domain.Notification;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Tous les DTO de l'API (records). */
public final class Dtos {

    private Dtos() {
    }

    public record CreateConversationRequest(
            @NotNull UUID sortieId,
            @NotBlank @Size(max = 150) String titre) {
    }

    public record ConversationDto(UUID id, UUID sortieId, String titre, Instant createdAt) {
        public static ConversationDto from(Conversation c) {
            return new ConversationDto(c.getId(), c.getSortieId(), c.getTitre(), c.getCreatedAt());
        }
    }

    public record MessageRequest(@NotBlank @Size(max = 2000) String contenu) {
    }

    public record MessageDto(UUID id, UUID conversationId, UUID expediteurId, String contenu, Instant createdAt) {
        public static MessageDto from(Message m) {
            return new MessageDto(m.getId(), m.getConversationId(), m.getSenderId(), m.getContenu(), m.getCreatedAt());
        }
    }

    public record NotificationDto(UUID id, String type, String titre, String contenu, boolean lue,
                                  UUID sortieId, Instant createdAt) {
        public static NotificationDto from(Notification n) {
            return new NotificationDto(n.getId(), n.getType(), n.getTitre(), n.getContenu(), n.isLue(),
                    n.getSortieId(), n.getCreatedAt());
        }
    }

    public record NotificationUpdateRequest(@NotNull Boolean lue) {
    }

    public record PageDto<T>(List<T> elements, int page, int size, long total) {
        public static <T> PageDto<T> of(Page<T> p) {
            return new PageDto<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements());
        }
    }
}
