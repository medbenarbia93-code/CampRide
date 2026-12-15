package tn.esprit.campride.communication.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tn.esprit.campride.communication.dto.Dtos.NotificationDto;
import tn.esprit.campride.communication.dto.Dtos.NotificationUpdateRequest;
import tn.esprit.campride.communication.dto.Dtos.PageDto;
import tn.esprit.campride.communication.service.NotificationService;

import java.util.UUID;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
@Tag(name = "Notifications", description = "Notifications générées par les événements des autres services")
public class NotificationController {

    private final NotificationService notificationService;

    @GetMapping
    @Operation(summary = "Mes notifications (plus récentes d'abord, paginées)")
    public PageDto<NotificationDto> list(@RequestParam(defaultValue = "false") boolean nonLues,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "20") int size,
                                         @AuthenticationPrincipal Jwt jwt) {
        return notificationService.list(CurrentUser.id(jwt), nonLues, page, size);
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Marquer une notification comme lue / non lue")
    public NotificationDto update(@PathVariable UUID id,
                                  @Valid @RequestBody NotificationUpdateRequest request,
                                  @AuthenticationPrincipal Jwt jwt) {
        return notificationService.markRead(CurrentUser.id(jwt), id, request.lue());
    }
}
