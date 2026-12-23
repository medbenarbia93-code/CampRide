package tn.esprit.campride.communication.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.communication.camping.ProprieteDeSortie;
import tn.esprit.campride.communication.domain.Conversation;
import tn.esprit.campride.communication.dto.Dtos.ConversationDto;
import tn.esprit.campride.communication.dto.Dtos.CreateConversationRequest;
import tn.esprit.campride.communication.dto.Dtos.MessageDto;
import tn.esprit.campride.communication.dto.Dtos.MessageRequest;
import tn.esprit.campride.communication.dto.Dtos.PageDto;
import tn.esprit.campride.communication.service.ConversationService;
import tn.esprit.campride.communication.service.MessageService;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/conversations")
@RequiredArgsConstructor
@Tag(name = "Conversations", description = "Conversations de groupe par sortie et messages")
public class ConversationController {

    private final ConversationService conversationService;
    private final MessageService messageService;
    private final ProprieteDeSortie propriete;

    @PostMapping
    @PreAuthorize("hasAnyRole('ORGANISATEUR','ADMINISTRATEUR')")
    @Operation(summary = "Créer la conversation d'une sortie (son organisateur uniquement)")
    public ResponseEntity<ConversationDto> create(@Valid @RequestBody CreateConversationRequest request,
                                                  @AuthenticationPrincipal Jwt jwt) {
        propriete.exigerOrganisateur(request.sortieId(), CurrentUser.id(jwt)); // hors transaction : appel réseau
        Conversation c = conversationService.create(CurrentUser.id(jwt), request);
        return ResponseEntity.created(URI.create("/api/conversations/" + c.getId())).body(ConversationDto.from(c));
    }

    @GetMapping
    @Operation(summary = "Mes conversations")
    public List<ConversationDto> list(@AuthenticationPrincipal Jwt jwt) {
        return conversationService.listFor(CurrentUser.id(jwt)).stream().map(ConversationDto::from).toList();
    }

    @GetMapping("/{id}/messages")
    @Operation(summary = "Messages d'une conversation (plus récents d'abord, paginés)")
    public PageDto<MessageDto> messages(@PathVariable UUID id,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "30") int size,
                                        @AuthenticationPrincipal Jwt jwt) {
        return messageService.list(id, CurrentUser.id(jwt), page, size);
    }

    @PostMapping("/{id}/messages")
    @Operation(summary = "Envoyer un message dans une conversation dont je suis membre")
    public ResponseEntity<MessageDto> post(@PathVariable UUID id,
                                           @Valid @RequestBody MessageRequest request,
                                           @AuthenticationPrincipal Jwt jwt) {
        MessageDto dto = messageService.post(id, CurrentUser.id(jwt), request.contenu());
        return ResponseEntity.created(URI.create("/api/conversations/" + id + "/messages/" + dto.id())).body(dto);
    }
}
