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

    @Test
    void getAllPaiements_returnsOkOnPaymentLink() throws Exception {
        when(paiementService.getAllPaiements()).thenReturn(List.of(sampleResponse()));

        mockMvc.perform(get("/api/paiements"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("pay-1"));
    }

    @Test
    void getPaiementById_returnsOkWhenFound() throws Exception {
        when(paiementService.getPaiementById("pay-1")).thenReturn(Optional.of(sampleResponse()));

        mockMvc.perform(get("/api/paiements/pay-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("pay-1"));
    }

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

    @Test
    void deletePaiement_returnsNoContent() throws Exception {
        doNothing().when(paiementService).deletePaiement("pay-1");

        mockMvc.perform(delete("/api/paiements/pay-1"))
                .andExpect(status().isNoContent());
    }

    @Test
    void deletePaiement_returns404WhenMissing() throws Exception {
        doThrow(new ResourceNotFoundException("Not found")).when(paiementService).deletePaiement("missing");

        mockMvc.perform(delete("/api/paiements/missing"))
                .andExpect(status().isNotFound());
    }

    @Test
    void getRemboursements_returnsList() throws Exception {
        RemboursementResponse remb = new RemboursementResponse(
                "remb-1", "pay-1", new BigDecimal("50.00"), "Test", StatutRemboursement.TERMINE);
        when(paiementService.getRemboursementsByPaiement("pay-1")).thenReturn(List.of(remb));

        mockMvc.perform(get("/api/paiements/pay-1/remboursements"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("remb-1"));
    }

    @Test
    void rootGeneralPage_isNotExposed() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().isUnauthorized());
    }
}

