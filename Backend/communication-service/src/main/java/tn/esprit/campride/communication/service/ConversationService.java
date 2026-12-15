package tn.esprit.campride.communication.service;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tn.esprit.campride.communication.domain.Conversation;
import tn.esprit.campride.communication.domain.ConversationMember;
import tn.esprit.campride.communication.dto.Dtos.CreateConversationRequest;
import tn.esprit.campride.communication.repository.ConversationMemberRepository;
import tn.esprit.campride.communication.repository.ConversationRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ConversationService {

    private final ConversationRepository conversations;
    private final ConversationMemberRepository members;

    @Transactional
    public Conversation create(UUID creatorId, CreateConversationRequest req) {
        if (conversations.findBySortieId(req.sortieId()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Une conversation existe déjà pour cette sortie");
        }
        Conversation c = conversations.save(new Conversation(req.sortieId(), req.titre()));
        addMember(c.getId(), creatorId);
        return c;
    }

    @Transactional(readOnly = true)
    public List<Conversation> listFor(UUID userId) {
        return conversations.findForUser(userId);
    }

    /** 404 si la conversation n'existe pas, 403 si l'utilisateur n'en est pas membre. */
    @Transactional(readOnly = true)
    public Conversation requireMember(UUID conversationId, UUID userId) {
        Conversation c = conversations.findById(conversationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Conversation introuvable"));
        if (!members.existsByConversationIdAndUserId(conversationId, userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Vous ne participez pas à cette conversation");
        }
        return c;
    }

    /** Utilisé par les événements : récupère ou crée la conversation d'une sortie. */
    @Transactional
    public Conversation ensureForOuting(UUID sortieId, String titre) {
        return conversations.findBySortieId(sortieId)
                .orElseGet(() -> conversations.save(new Conversation(sortieId, titre)));
    }

    @Transactional(readOnly = true)
    public Optional<Conversation> findByOuting(UUID sortieId) {
        return conversations.findBySortieId(sortieId);
    }

    @Transactional
    public void addMember(UUID conversationId, UUID userId) {
        if (!members.existsByConversationIdAndUserId(conversationId, userId)) {
            members.save(new ConversationMember(conversationId, userId));
        }
    }

    @Transactional
    public void removeMember(UUID conversationId, UUID userId) {
        members.deleteByConversationIdAndUserId(conversationId, userId);
    }

    @Transactional(readOnly = true)
    public List<UUID> memberIds(UUID conversationId) {
        return members.findByConversationId(conversationId).stream().map(ConversationMember::getUserId).toList();
    }
}
