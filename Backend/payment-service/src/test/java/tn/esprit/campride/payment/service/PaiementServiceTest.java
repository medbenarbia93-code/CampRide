package tn.esprit.campride.payment.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tn.esprit.campride.payment.dto.*;
import tn.esprit.campride.payment.entity.*;
import tn.esprit.campride.payment.exception.ResourceNotFoundException;
import tn.esprit.campride.payment.repository.PaiementRepository;
import tn.esprit.campride.payment.repository.RemboursementRepository;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaiementServiceTest {

    @Mock
    private PaiementRepository paiementRepository;

    @Mock
    private RemboursementRepository remboursementRepository;

    @Mock
    private DataSource dataSource;

    @InjectMocks
    private PaiementService paiementService;

    private Paiement samplePaiement;

    @BeforeEach
    void setUp() {
        samplePaiement = new Paiement();
        samplePaiement.setId("pay-1");
        samplePaiement.setReservationId("res-1");
        samplePaiement.setUtilisateurId("user-1");
        samplePaiement.setMontant(new BigDecimal("100.00"));
        samplePaiement.setDevise("TND");
        samplePaiement.setMethode(MethodePaiement.CARTE_SIMULEE);
        samplePaiement.setIdempotencyKey("idem-1");
        samplePaiement.setReferenceTransaction("TXN-12345678");
        samplePaiement.setStatut(StatutPaiement.REUSSI);
        samplePaiement.setCreatedAt(LocalDateTime.now());
        samplePaiement.setRemboursements(new ArrayList<>());
    }

    @Test
    void traiterPaiement_createsNewPaiement() {
        PaiementRequest request = new PaiementRequest(
                "res-1", "user-1", new BigDecimal("100.00"), "TND", MethodePaiement.CARTE_SIMULEE, "idem-1");

        when(paiementRepository.findByIdempotencyKey("idem-1")).thenReturn(Optional.empty());
        when(paiementRepository.save(any(Paiement.class))).thenReturn(samplePaiement);

        PaiementResponse response = paiementService.traiterPaiement(request);

        assertThat(response.getId()).isEqualTo("pay-1");
        assertThat(response.getStatut()).isEqualTo(StatutPaiement.REUSSI);
        verify(paiementRepository).save(any(Paiement.class));
    }

    @Test
    void traiterPaiement_returnsExistingWhenIdempotent() {
        PaiementRequest request = new PaiementRequest(
                "res-1", "user-1", new BigDecimal("100.00"), "TND", MethodePaiement.CARTE_SIMULEE, "idem-1");

        when(paiementRepository.findByIdempotencyKey("idem-1")).thenReturn(Optional.of(samplePaiement));

        PaiementResponse response = paiementService.traiterPaiement(request);

        assertThat(response.getId()).isEqualTo("pay-1");
        verify(paiementRepository, never()).save(any());
    }

    @Test
    void getAllPaiements_returnsList() {
        when(paiementRepository.findAll()).thenReturn(List.of(samplePaiement));

        List<PaiementResponse> result = paiementService.getAllPaiements();

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getReservationId()).isEqualTo("res-1");
    }

    @Test
    void updatePaiement_updatesFieldsAndSaves() {
        PaiementUpdateRequest update = new PaiementUpdateRequest();
        update.setMontant(new BigDecimal("150.00"));
        update.setDevise("EUR");
        update.setMethode(MethodePaiement.SIMULE);

        when(paiementRepository.findById("pay-1")).thenReturn(Optional.of(samplePaiement));
        when(paiementRepository.save(any(Paiement.class))).thenAnswer(inv -> inv.getArgument(0));

        PaiementResponse response = paiementService.updatePaiement("pay-1", update);

        assertThat(response.getMontant()).isEqualByComparingTo("150.00");
        assertThat(response.getDevise()).isEqualTo("EUR");
        assertThat(response.getMethode()).isEqualTo(MethodePaiement.SIMULE);
    }

    @Test
    void updatePaiement_throwsWhenNotFound() {
        when(paiementRepository.findById("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> paiementService.updatePaiement("missing", new PaiementUpdateRequest()))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateStatut_updatesStatus() {
        when(paiementRepository.findById("pay-1")).thenReturn(Optional.of(samplePaiement));
        when(paiementRepository.save(any(Paiement.class))).thenAnswer(inv -> inv.getArgument(0));

        PaiementResponse response = paiementService.updateStatut("pay-1", StatutPaiement.ECHOUE);

        assertThat(response.getStatut()).isEqualTo(StatutPaiement.ECHOUE);
    }

    @Test
    void deletePaiement_deletesWhenExists() {
        when(paiementRepository.existsById("pay-1")).thenReturn(true);

        paiementService.deletePaiement("pay-1");

        verify(paiementRepository).deleteById("pay-1");
    }

    @Test
    void deletePaiement_throwsWhenNotFound() {
        when(paiementRepository.existsById("missing")).thenReturn(false);

        assertThatThrownBy(() -> paiementService.deletePaiement("missing"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void creerRemboursement_partialRefundUpdatesStatus() {
        RemboursementRequest request = new RemboursementRequest(new BigDecimal("40.00"), "Annulation partielle");
        when(paiementRepository.lockById("pay-1")).thenReturn(Optional.of(samplePaiement));
        when(remboursementRepository.save(any(Remboursement.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paiementRepository.save(any(Paiement.class))).thenAnswer(inv -> inv.getArgument(0));

        RemboursementResponse response = paiementService.creerRemboursement("pay-1", request);

        assertThat(response.getMontant()).isEqualByComparingTo("40.00");
        assertThat(samplePaiement.getStatut()).isEqualTo(StatutPaiement.PARTIELLEMENT_REMBOURSE);
    }

    @Test
    void creerRemboursement_exceedingAmountThrows() {
        RemboursementRequest request = new RemboursementRequest(new BigDecimal("200.00"), "Trop élevé");
        when(paiementRepository.lockById("pay-1")).thenReturn(Optional.of(samplePaiement));

        assertThatThrownBy(() -> paiementService.creerRemboursement("pay-1", request))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void getRemboursementsByPaiement_returnsList() {
        Remboursement r = new Remboursement(samplePaiement, new BigDecimal("25.00"), "Motif");
        r.setId("remb-1");
        when(paiementRepository.existsById("pay-1")).thenReturn(true);
        when(remboursementRepository.findByPaiementId("pay-1")).thenReturn(List.of(r));

        List<RemboursementResponse> list = paiementService.getRemboursementsByPaiement("pay-1");

        assertThat(list).hasSize(1);
        assertThat(list.get(0).getId()).isEqualTo("remb-1");
    }
}

