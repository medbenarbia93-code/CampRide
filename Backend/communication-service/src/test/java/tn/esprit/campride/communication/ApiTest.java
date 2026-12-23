package tn.esprit.campride.communication;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tn.esprit.campride.communication.camping.CampingClient;
import tn.esprit.campride.communication.camping.OrganisateurSortie;
import tn.esprit.campride.communication.domain.Conversation;
import tn.esprit.campride.communication.domain.Notification;
import tn.esprit.campride.communication.repository.NotificationRepository;
import tn.esprit.campride.communication.service.ConversationService;

import java.util.Arrays;
import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class ApiTest extends AbstractSpringTest {

    @Autowired MockMvc mvc;
    @Autowired ConversationService conversationService;
    @Autowired NotificationRepository notifications;
    @MockBean CampingClient camping; // le vrai appel : ProprieteDeSortieTest

    private static RequestPostProcessor user(UUID id, String... roles) {
        var p = jwt().jwt(j -> j.subject(id.toString()));
        if (roles.length > 0) {
            GrantedAuthority[] authorities = Arrays.stream(roles)
                    .map(r -> new SimpleGrantedAuthority("ROLE_" + r))
                    .toArray(GrantedAuthority[]::new);
            p = p.authorities(authorities);
        }
        return p;
    }

    private Conversation conversationWith(UUID member) {
        Conversation c = conversationService.ensureForOuting(UUID.randomUUID(), "Sortie test");
        conversationService.addMember(c.getId(), member);
        return c;
    }

    @Test
    void withoutToken_returns401() throws Exception {
        mvc.perform(get("/api/conversations")).andExpect(status().isUnauthorized());
    }

    @Test
    void member_canPostAndReadMessages() throws Exception {
        UUID me = UUID.randomUUID();
        Conversation c = conversationWith(me);

        mvc.perform(post("/api/conversations/{id}/messages", c.getId()).with(user(me))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"contenu\":\"Salut tout le monde\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.expediteurId").value(me.toString()));

        mvc.perform(get("/api/conversations/{id}/messages", c.getId()).with(user(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.elements[0].contenu").value("Salut tout le monde"));
    }

    @Test
    void nonMember_getsForbidden() throws Exception {
        Conversation c = conversationWith(UUID.randomUUID());
        UUID stranger = UUID.randomUUID();

        mvc.perform(post("/api/conversations/{id}/messages", c.getId()).with(user(stranger))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"contenu\":\"hello\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/conversations/{id}/messages", c.getId()).with(user(stranger)))
                .andExpect(status().isForbidden());
    }

    @Test
    void unknownConversation_returns404() throws Exception {
        mvc.perform(get("/api/conversations/{id}/messages", UUID.randomUUID()).with(user(UUID.randomUUID())))
                .andExpect(status().isNotFound());
    }

    @Test
    void blankMessage_returns400() throws Exception {
        UUID me = UUID.randomUUID();
        Conversation c = conversationWith(me);

        mvc.perform(post("/api/conversations/{id}/messages", c.getId()).with(user(me))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"contenu\":\"   \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createConversation_requiresOrganizerRole() throws Exception {
        UUID sortie = UUID.randomUUID(), organizer = UUID.randomUUID();
        when(camping.organisateur(sortie)).thenReturn(new OrganisateurSortie(sortie, organizer, true));
        String body = "{\"sortieId\":\"" + sortie + "\",\"titre\":\"Camping Aïn Draham\"}";

        mvc.perform(post("/api/conversations").with(user(UUID.randomUUID(), "MEMBRE"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        // un organisateur d'une autre sortie, et même un administrateur, ne peuvent pas la créer
        mvc.perform(post("/api/conversations").with(user(UUID.randomUUID(), "ORGANISATEUR"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("Seul l'organisateur peut créer cette conversation"));
        mvc.perform(post("/api/conversations").with(user(UUID.randomUUID(), "ADMINISTRATEUR"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/conversations").with(user(organizer, "ORGANISATEUR"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.titre").value("Camping Aïn Draham"));
    }

    @Test
    void notification_canBeMarkedReadOnlyByItsOwner() throws Exception {
        UUID owner = UUID.randomUUID();
        Notification n = new Notification();
        n.setUserId(owner);
        n.setType("PaymentSucceeded");
        n.setTitre("Paiement accepté");
        n.setContenu("ok");
        notifications.save(n);

        mvc.perform(patch("/api/notifications/{id}", n.getId()).with(user(UUID.randomUUID()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"lue\":true}"))
                .andExpect(status().isForbidden());

        mvc.perform(patch("/api/notifications/{id}", n.getId()).with(user(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"lue\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lue").value(true));

        mvc.perform(get("/api/notifications").param("nonLues", "true").with(user(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }
}
