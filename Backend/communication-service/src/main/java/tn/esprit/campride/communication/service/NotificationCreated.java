package tn.esprit.campride.communication.service;

import tn.esprit.campride.communication.dto.Dtos.NotificationDto;

import java.util.UUID;

/** Événement interne Spring : une notification vient d'être enregistrée (poussée en SSE après le commit). */
public record NotificationCreated(UUID userId, NotificationDto notification) {
}
