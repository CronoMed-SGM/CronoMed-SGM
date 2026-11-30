package br.com.cronomed;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;

import br.com.cronomed.auth.FirebaseTokenService;
import br.com.cronomed.device.*;
import br.com.cronomed.dose.*;
import br.com.cronomed.medication.*;
import br.com.cronomed.user.PushTokenRepository;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MobileApiIntegrationTest {
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired DoseService doseService;
  @Autowired DeviceRepository devices;
  @Autowired MedicationRepository medications;
  @Autowired ScheduledDoseRepository doses;
  @Autowired PushTokenRepository pushTokens;
  @SpyBean FirebaseTokenService firebaseTokens;

  private String token, patient, owner, ownerEmail;
  private final String password = "TesteSeguro1!";

  JsonNode call(String method, String path, String bearer, Object body, int status) throws Exception {
    return callWithClient(method, path, "mobile", bearer, body, status);
  }

  JsonNode callWithClient(String method, String path, String clientType, String bearer, Object body, int status)
      throws Exception {
    var req = MockMvcRequestBuilders.request(org.springframework.http.HttpMethod.valueOf(method), "/api/v1" + path)
        .header("X-Client-Type", clientType).contentType(MediaType.APPLICATION_JSON);
    if (bearer != null) {
      req.header("Authorization", "Bearer " + bearer);
    }
    if (body != null) {
      req.content(body instanceof String ? (String) body : mapper.writeValueAsString(body));
    }
    MvcResult r = mvc.perform(req).andReturn();
    assertEquals(status, r.getResponse().getStatus(), r.getResponse().getContentAsString());
    String text = r.getResponse().getContentAsString();
    return text.isBlank() ? mapper.createObjectNode() : mapper.readTree(text);
  }

  JsonNode account(String email, boolean self) throws Exception {
    call("POST", "/auth/register", null, java.util.Map.of("name", "Usuario Teste", "email", email, "password", password,
        "profileType", "PACIENTE", "createSelfPatient", self, "acceptTerms", true), 201);
    return call("POST", "/auth/login", null, java.util.Map.of("email", email, "password", password), 200);
  }

  @BeforeEach
  void setup() throws Exception {
    jdbc.execute(
        "CREATE TABLE IF NOT EXISTS patient_invitations (code varchar(64) primary key, patient_id uuid not null, owner_id uuid not null, name varchar(120) not null, email varchar(180) not null, whatsapp varchar(30) not null, access_level varchar(10) not null, created_at timestamp with time zone not null, expires_at timestamp with time zone not null, accepted_at timestamp with time zone, cancelled boolean default false not null)");
    ownerEmail = UUID.randomUUID() + "@teste.local";
    JsonNode session = account(ownerEmail, true);
    token = session.get("accessToken").asText();
    owner = session.at("/user/id").asText();
    patient = call("GET", "/patients", token, null, 200).get(0).get("id").asText();
  }

  ObjectNode medRequest(UUID id) {
    ObjectNode m = mapper.createObjectNode();
    m.put("id", id.toString());
    m.put("patientId", patient);
    m.put("name", "Medicamento Teste");
    m.put("measure", "comprimido");
    m.put("dosage", "20 mg");
    m.put("doseQuantity", 1);
    m.put("stockAcquired", 20);
    m.put("minDaysAlert", 5);
    m.put("compartmentNumber", 1);
    m.put("repeatMinutes", 10);
    m.put("startsOn", java.time.LocalDate.now().toString());
    m.put("durationDays", 30);
    m.put("clientUpdatedAt", Instant.now().toString());
    m.putArray("schedules").addObject().put("time", "09:00").putArray("daysOfWeek");
    return m;
  }

  JsonNode createMed() throws Exception {
    return call("POST", "/patients/" + patient + "/medications", token, medRequest(UUID.randomUUID()), 201);
  }

  UUID doseId(String medId) {
    return doses.findAll().stream().filter(d -> d.getMedicationId().toString().equals(medId)).findFirst()
        .orElseThrow().getId();
  }

  @Test
  void mobileAndWebSeeSameMedicationAndReminderFields() throws Exception {
    JsonNode created = createMed();
    JsonNode pull = call("GET", "/sync/pull", token, null, 200);
    assertEquals(created.get("id"), pull.get("medications").get(0).get("id"));
    assertEquals(10, pull.get("medications").get(0).get("repeatMinutes").asInt());
    assertEquals(1, pull.get("medications").get(0).get("compartmentNumber").asInt());
    assertEquals("MOBILE", pull.get("medications").get(0).get("lastModifiedSource").asText());
    assertFalse(pull.get("doses").isEmpty());
  }

  @Test
  void offlineReplayDoesNotDeductStockTwice() throws Exception {
    JsonNode med = createMed();
    UUID dose = doseId(med.get("id").asText());
    UUID event = UUID.randomUUID();
    var payload = java.util.Map.of("events", java.util.List.of(
        java.util.Map.of("eventId", event, "scheduledDoseId", dose, "type", "CONFIRMED_YES", "elapsedMs", 1000)));
    assertEquals("APPLIED", call("POST", "/sync/push", token, payload, 200).at("/events/0/status").asText());
    assertEquals("DUPLICATE", call("POST", "/sync/push", token, payload, 200).at("/events/0/status").asText());
    assertEquals(19, call("GET", "/medications/" + med.get("id").asText(), token, null, 200).get("stockCurrent").asInt());
  }

  @Test
  void confirmationBeforeOpeningIsRetainedAndReconciledExactlyOnce() throws Exception {
    JsonNode device = call("POST", "/devices", token, java.util.Map.of("macAddress", "AA:BB:CC:DD:EE:01", "name", "Caixa"), 201);
    String cid = device.at("/device/compartments/0/id").asText();
    ObjectNode request = medRequest(UUID.randomUUID());
    request.put("compartmentId", cid);
    JsonNode med = call("POST", "/patients/" + patient + "/medications", token, request, 201);
    UUID dose = doseId(med.get("id").asText());
    call("POST", "/doses/" + dose + "/events", token, java.util.Map.of("eventId", UUID.randomUUID(), "type", "CONFIRMED_YES"), 200);
    assertEquals(20, medications.findById(UUID.fromString(med.get("id").asText())).orElseThrow().getStockCurrent());
    assertNotNull(doses.findById(dose).orElseThrow().getConfirmedAt());
    IotDevice box = devices.findById(UUID.fromString(device.at("/device/id").asText())).orElseThrow();
    UUID event = UUID.randomUUID();
    doseService.recordDeviceOpening(box, event, 1, dose, Instant.now(), 0L, 1L);
    doseService.recordDeviceOpening(box, event, 1, dose, Instant.now(), 0L, 1L);
    assertEquals(19, medications.findById(UUID.fromString(med.get("id").asText())).orElseThrow().getStockCurrent());
    assertEquals(DoseStatus.TAKEN, doses.findById(dose).orElseThrow().getStatus());
  }

  @Test
  void newerServerMedicationWinsAndReturnsCurrentState() throws Exception {
    JsonNode med = createMed();
    ObjectNode request = medRequest(UUID.fromString(med.get("id").asText()));
    request.put("name", "Alteracao antiga");
    var change = java.util.Map.of("id", request.get("id").asText(), "deleted", false,
        "clientUpdatedAt", Instant.now().minusSeconds(600).toString(), "data", request);
    JsonNode result = call("POST", "/sync/push", token, java.util.Map.of("medications", java.util.List.of(change)), 200);
    assertEquals("STALE", result.at("/medications/0/status").asText());
    assertEquals("Medicamento Teste", result.at("/medications/0/current/name").asText());
  }

  @Test
  void mobileWinsOnExactTimestampTieRf33() throws Exception {
    JsonNode med = createMed();
    String exactServerTs = med.get("clientUpdatedAt").asText();
    ObjectNode request = medRequest(UUID.fromString(med.get("id").asText()));
    request.put("name", "Alteracao Mobile Empate");
    var change = java.util.Map.of("id", request.get("id").asText(), "deleted", false,
        "clientUpdatedAt", exactServerTs, "data", request);
    JsonNode result = call("POST", "/sync/push", token, java.util.Map.of("medications", java.util.List.of(change)), 200);
    assertEquals("APPLIED", result.at("/medications/0/status").asText());
    assertEquals("Alteracao Mobile Empate", result.at("/medications/0/current/name").asText());
    assertEquals("MOBILE", result.at("/medications/0/current/lastModifiedSource").asText());
  }

  @Test
  void elapsedMsCalibratesSkewedClockOnMedicationPush() throws Exception {
    JsonNode med = createMed();
    ObjectNode request = medRequest(UUID.fromString(med.get("id").asText()));
    request.put("name", "Relogio Adiantado");
    // Aparelho alega timestamp no futuro (+10 min), mas elapsedMs real foi ha 10 min: servidor deve rejeitar como STALE.
    var change = java.util.Map.of("id", request.get("id").asText(), "deleted", false,
        "clientUpdatedAt", Instant.now().plusSeconds(600).toString(),
        "elapsedMs", 600_000L,
        "data", request);
    JsonNode result = call("POST", "/sync/push", token, java.util.Map.of("medications", java.util.List.of(change)), 200);
    assertEquals("STALE", result.at("/medications/0/status").asText());
    assertEquals("Medicamento Teste", result.at("/medications/0/current/name").asText());
  }

  @Test
  void webConcurrentUpdateWithStaleVersionReturns409StaleData() throws Exception {
    JsonNode med = createMed();
    long initialVersion = med.get("version").asLong();
    ObjectNode mobileUpdate = medRequest(UUID.fromString(med.get("id").asText()));
    mobileUpdate.put("name", "Atualizado no Mobile");
    call("POST", "/sync/push", token, java.util.Map.of("medications", java.util.List.of(
        java.util.Map.of("id", med.get("id").asText(), "deleted", false,
            "clientUpdatedAt", Instant.now().plusSeconds(5).toString(), "data", mobileUpdate))), 200);

    ObjectNode webUpdate = medRequest(UUID.fromString(med.get("id").asText()));
    webUpdate.put("name", "Edicao Desatualizada Web");
    webUpdate.put("version", initialVersion);
    JsonNode error = callWithClient("PUT", "/medications/" + med.get("id").asText(), "web", token, webUpdate, 409);
    assertEquals("STALE_DATA", error.get("code").asText());
  }

  @Test
  void firebaseCustomTokenReturnedOnlyForMobileSessions() throws Exception {
    doReturn("custom-firebase-jwt-sample").when(firebaseTokens).createCustomToken(any());
    JsonNode mobileLogin = callWithClient("POST", "/auth/login", "mobile", null,
        java.util.Map.of("email", ownerEmail, "password", password), 200);
    assertEquals("custom-firebase-jwt-sample", mobileLogin.get("firebaseCustomToken").asText());

    JsonNode webLogin = callWithClient("POST", "/auth/login", "web", null,
        java.util.Map.of("email", ownerEmail, "password", password), 200);
    assertTrue(webLogin.path("firebaseCustomToken").isMissingNode() || webLogin.get("firebaseCustomToken").isNull());
  }

  @Test
  void pushTokenCanBeRegisteredAndOnlyRemovedByOwner() throws Exception {
    String fcmToken = "fcm-token-" + UUID.randomUUID();
    call("PUT", "/users/me/push-token", token, java.util.Map.of("token", fcmToken, "platform", "ANDROID"), 204);
    assertTrue(pushTokens.findByToken(fcmToken).isPresent());

    JsonNode other = account(UUID.randomUUID() + "@teste.local", false);
    call("DELETE", "/users/me/push-token", other.get("accessToken").asText(),
        java.util.Map.of("token", fcmToken), 204);
    assertTrue(pushTokens.findByToken(fcmToken).isPresent());

    call("DELETE", "/users/me/push-token", token, java.util.Map.of("token", fcmToken), 204);
    assertTrue(pushTokens.findByToken(fcmToken).isEmpty());
  }

  @Test
  void detailsPersistAndCpfCannotBeChanged() throws Exception {
    call("PUT", "/users/me", token, "{\"name\":\"Novo Nome\",\"details\":{\"cpf\":\"12345678909\",\"phone\":\"13999999999\"}}", 200);
    assertEquals("13999999999", call("GET", "/users/me", token, null, 200).at("/details/phone").asText());
    call("PUT", "/users/me", token, "{\"name\":\"Novo Nome\",\"details\":{\"cpf\":\"98765432100\"}}", 400);
  }

  @Test
  void invitationAcceptPauseAndRevokeUseSharedPermissions() throws Exception {
    String email = UUID.randomUUID() + "@teste.local";
    JsonNode guest = account(email, false);
    String guestToken = guest.get("accessToken").asText();
    JsonNode invitation = call("POST", "/patients/" + patient + "/invitations", token,
        java.util.Map.of("name", "Convidado", "email", email, "level", "VIEW", "consentAccepted", true), 200);
    String code = invitation.get("code").asText();
    call("GET", "/public/invitations/" + code, null, null, 200);
    JsonNode grant = call("POST", "/invitations/" + code + "/accept", guestToken,
        java.util.Map.of("role", "MEDICO", "registration", "123456/SP", "specialty", "Geriatria", "consentAccepted", true), 200);
    assertEquals(1, call("GET", "/patients", guestToken, null, 200).size());
    call("GET", "/patients/" + patient + "/medications", guestToken, null, 200);
    call("POST", "/patients/" + patient + "/medications", guestToken, medRequest(UUID.randomUUID()), 403);
    String path = "/patients/" + patient + "/grants/" + grant.get("id").asText();
    call("PUT", path + "/pause", token, java.util.Map.of("paused", true), 204);
    assertEquals(0, call("GET", "/sync/pull", guestToken, null, 200).get("patients").size());
    call("PUT", path + "/pause", token, java.util.Map.of("paused", false), 204);
    call("DELETE", path, token, null, 204);
    call("GET", "/patients/" + patient + "/medications", guestToken, null, 404);
  }

  @Test
  void invitationCannotBeAcceptedByDifferentEmail() throws Exception {
    JsonNode guest = account(UUID.randomUUID() + "@teste.local", false);
    JsonNode invitation = call("POST", "/patients/" + patient + "/invitations", token,
        java.util.Map.of("name", "Pessoa", "email", "destinatario@teste.local", "level", "VIEW", "consentAccepted", true), 200);
    call("POST", "/invitations/" + invitation.get("code").asText() + "/accept", guest.get("accessToken").asText(),
        java.util.Map.of("role", "FAMILIAR", "consentAccepted", true), 403);
  }
}
