package tn.esprit.campride.payment.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tn.esprit.campride.payment.config.SecurityConfig;
import tn.esprit.campride.payment.dto.*;
import tn.esprit.campride.payment.entity.MethodePaiement;
import tn.esprit.campride.payment.entity.StatutPaiement;
import tn.esprit.campride.payment.entity.StatutRemboursement;
import tn.esprit.campride.payment.exception.ResourceNotFoundException;
import tn.esprit.campride.payment.service.PaiementService;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(PaiementController.class)
@Import(SecurityConfig.class)
class PaiementControllerTest {
    @MockBean org.springframework.security.oauth2.jwt.JwtDecoder decoder;

    @Test void anonymousAndMemberCannotMutate() throws Exception {
        mockMvc.perform(delete("/api/paiements/pay-1")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/paiements/pay-1").with(
            org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("other")
                .roles("MEMBRE"))).andExpect(status().isForbidden());
    }

    @Test void reservationLookupChecksOwner() throws Exception {
        when(paiementService.getPaiementsByReservation("res-1")).thenReturn(List.of(sampleResponse()));
        for (String name : List.of("user-1","other")) {
            mockMvc.perform(get("/api/reservations/res-1/paiement").with(
                org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(name)
                .roles("MEMBRE"))).andExpect(status().is(name.equals("user-1") ? 200 : 404));
        }
    }


    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private PaiementService paiementService;

    private PaiementResponse sampleResponse() {
        PaiementResponse r = new PaiementResponse();
        r.setId("pay-1");
        r.setReservationId("res-1");
        r.setUtilisateurId("user-1");
        r.setMontant(new BigDecimal("100.00"));
        r.setDevise("TND");
        r.setMethode(MethodePaiement.CARTE_SIMULEE);
        r.setStatut(StatutPaiement.REUSSI);
        r.setIdempotencyKey("idem-1");
        return r;
    }

    @org.springframework.security.test.context.support.WithMockUser(roles="ADMINISTRATEUR")
    @Test
    void postPaiement_createsOnPaymentLink() throws Exception {
        PaiementRequest req = new PaiementRequest(
                "res-1", "user-1", new BigDecimal("100.00"), "TND", MethodePaiement.CARTE_SIMULEE, "idem-1");
        when(paiementService.traiterPaiement(any())).thenReturn(sampleResponse());

        mockMvc.perform(post("/api/paiements")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value("pay-1"))
                .andExpect(jsonPath("$.statut").value("REUSSI"));
    }

    @org.springframework.security.test.context.support.WithMockUser(roles="ADMINISTRATEUR")
    @Test
    void getAllPaiements_returnsOkOnPaymentLink() throws Exception {
        when(paiementService.getAllPaiements()).thenReturn(List.of(sampleResponse()));

        mockMvc.perform(get("/api/paiements"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("pay-1"));
    }

    @org.springframework.security.test.context.support.WithMockUser(roles="ADMINISTRATEUR")
    @Test
    void getPaiementById_returnsOkWhenFound() throws Exception {
        when(paiementService.getPaiementById("pay-1")).thenReturn(Optional.of(sampleResponse()));

        mockMvc.perform(get("/api/paiements/pay-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("pay-1"));
    }

    @org.springframework.security.test.context.support.WithMockUser(roles="ADMINISTRATEUR")
    @Test
    void putPaiement_updatesAndReturnsOk() throws Exception {
        PaiementUpdateRequest update = new PaiementUpdateRequest();
        update.setMontant(new BigDecimal("120.00"));
        PaiementResponse updated = sampleResponse();
        updated.setMontant(new BigDecimal("120.00"));

        when(paiementService.updatePaiement(eq("pay-1"), any())).thenReturn(updated);

        mockMvc.perform(put("/api/paiements/pay-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.montant").value(120.00));
    }

    @org.springframework.security.test.context.support.WithMockUser(roles="ADMINISTRATEUR")
    @Test
    void patchStatut_updatesStatus() throws Exception {
        PaiementResponse updated = sampleResponse();
        updated.setStatut(StatutPaiement.REMBOURSE);
        when(paiementService.updateStatut("pay-1", StatutPaiement.REMBOURSE)).thenReturn(updated);

        mockMvc.perform(patch("/api/paiements/pay-1/statut")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new StatutUpdateRequest(StatutPaiement.REMBOURSE))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statut").value("REMBOURSE"));
    }

    @org.springframework.security.test.context.support.WithMockUser(roles="ADMINISTRATEUR")
    @Test
    void deletePaiement_returnsNoContent() throws Exception {
        doNothing().when(paiementService).deletePaiement("pay-1");

        mockMvc.perform(delete("/api/paiements/pay-1"))
                .andExpect(status().isNoContent());
    }

    @org.springframework.security.test.context.support.WithMockUser(roles="ADMINISTRATEUR")
    @Test
    void deletePaiement_returns404WhenMissing() throws Exception {
        doThrow(new ResourceNotFoundException("Not found")).when(paiementService).deletePaiement("missing");

        mockMvc.perform(delete("/api/paiements/missing"))
                .andExpect(status().isNotFound());
    }

    @org.springframework.security.test.context.support.WithMockUser(roles="ADMINISTRATEUR")
    @Test
    void getRemboursements_returnsList() throws Exception {
        RemboursementResponse remb = new RemboursementResponse(
                "remb-1", "pay-1", new BigDecimal("50.00"), "Test", StatutRemboursement.TERMINE);
        when(paiementService.getRemboursementsByPaiement("pay-1")).thenReturn(List.of(remb));

        when(paiementService.getPaiementById("pay-1")).thenReturn(java.util.Optional.of(sampleResponse()));
        mockMvc.perform(get("/api/paiements/pay-1/remboursements"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("remb-1"));
    }

    @org.springframework.security.test.context.support.WithMockUser(roles="ADMINISTRATEUR")
    @Test
    void rootGeneralPage_isNotExposed() throws Exception {
        mockMvc.perform(get("/").with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous()))
                .andExpect(status().isUnauthorized());
    }
}

