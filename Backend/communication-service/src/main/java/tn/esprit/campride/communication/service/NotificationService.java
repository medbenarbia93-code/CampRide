package tn.esprit.campride.communication.service;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tn.esprit.campride.communication.domain.Notification;
import tn.esprit.campride.communication.dto.Dtos.NotificationDto;
import tn.esprit.campride.communication.dto.Dtos.PageDto;
import tn.esprit.campride.communication.repository.NotificationRepository;

import java.util.Collection;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationRepository notifications;
    private final ApplicationEventPublisher publisher;

    /** Crée une notification par destinataire ; la diffusion SSE a lieu après le commit. */
    @Transactional
    public void notifyUsers(Collection<UUID> userIds, String type, String titre, String contenu,
                            UUID sortieId, UUID eventId) {
        for (UUID userId : userIds) {
            Notification n = new Notification();
            n.setUserId(userId);
            n.setType(type);
            n.setTitre(titre);
            n.setContenu(contenu.length() > 500 ? contenu.substring(0, 500) : contenu);
            n.setSortieId(sortieId);
            n.setEventId(eventId);
            notifications.save(n);
            publisher.publishEvent(new NotificationCreated(userId, NotificationDto.from(n)));
        }
    }

    @Transactional(readOnly = true)
    public PageDto<NotificationDto> list(UUID userId, boolean unreadOnly, int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
                Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<Notification> p = unreadOnly
                ? notifications.findByUserIdAndLueFalse(userId, pageable)
                : notifications.findByUserId(userId, pageable);
        return PageDto.of(p.map(NotificationDto::from));
    }

    @Transactional
    public NotificationDto markRead(UUID userId, UUID notificationId, boolean lue) {
        Notification n = notifications.findById(notificationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Notification introuvable"));
        if (!n.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cette notification ne vous appartient pas");
        }
        n.setLue(lue);
        return NotificationDto.from(notifications.save(n));
    }
}
