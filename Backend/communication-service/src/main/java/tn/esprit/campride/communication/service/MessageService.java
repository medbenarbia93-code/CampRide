package tn.esprit.campride.communication.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.communication.domain.Message;
import tn.esprit.campride.communication.dto.Dtos.MessageDto;
import tn.esprit.campride.communication.dto.Dtos.PageDto;
import tn.esprit.campride.communication.repository.MessageRepository;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class MessageService {

    private final MessageRepository messages;
    private final ConversationService conversations;

    /** Messages du plus récent au plus ancien, paginés. */
    @Transactional(readOnly = true)
    public PageDto<MessageDto> list(UUID conversationId, UUID userId, int page, int size) {
        conversations.requireMember(conversationId, userId);
        Page<Message> p = messages.findByConversationId(conversationId,
                PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
                        Sort.by(Sort.Direction.DESC, "createdAt")));
        return PageDto.of(p.map(MessageDto::from));
    }

    @Transactional
    public MessageDto post(UUID conversationId, UUID senderId, String contenu) {
        conversations.requireMember(conversationId, senderId);
        return MessageDto.from(messages.save(new Message(conversationId, senderId, contenu.trim())));
    }
}
