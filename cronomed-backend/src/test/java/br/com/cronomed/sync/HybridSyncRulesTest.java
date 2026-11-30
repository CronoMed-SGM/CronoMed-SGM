package br.com.cronomed.sync;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import br.com.cronomed.audit.AuditService;
import br.com.cronomed.common.Source;
import br.com.cronomed.config.AppProperties;
import br.com.cronomed.device.CompartmentRepository;
import br.com.cronomed.dose.DoseEventRepository;
import br.com.cronomed.dose.DoseEventType;
import br.com.cronomed.dose.DoseGenerator;
import br.com.cronomed.dose.DoseService;
import br.com.cronomed.dose.DoseStatus;
import br.com.cronomed.dose.ScheduledDose;
import br.com.cronomed.dose.ScheduledDoseRepository;
import br.com.cronomed.medication.MedicationRepository;
import br.com.cronomed.medication.MedicationService;
import br.com.cronomed.notification.PushService;
import br.com.cronomed.patient.AccessGrant;
import br.com.cronomed.patient.AccessGrantRepository;
import br.com.cronomed.patient.AccessService;
import br.com.cronomed.patient.PatientRepository;
import br.com.cronomed.patient.PatientService;
import br.com.cronomed.stock.StockService;
import br.com.cronomed.user.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class HybridSyncRulesTest {

  private static final Instant NOW = Instant.parse("2026-11-23T12:00:00Z");
  private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  @Test
  void medicationClockCalibrationPrioritizesElapsedMsAndClampsFutureSkew() {
    assertEquals(NOW.minusMillis(15_000),
        MedicationService.calibrateClientTime(NOW.plusSeconds(3600), 15_000L, NOW));
    assertEquals(NOW,
        MedicationService.calibrateClientTime(NOW.plusSeconds(120), null, NOW));
    assertEquals(NOW.minusSeconds(30),
        MedicationService.calibrateClientTime(NOW.minusSeconds(30), null, NOW));
  }

  @Test
  void boxOpenedDispatchesSilentSyncPushWithoutDeductingStock() {
    ScheduledDoseRepository doses = mock(ScheduledDoseRepository.class);
    DoseEventRepository events = mock(DoseEventRepository.class);
    MedicationRepository medications = mock(MedicationRepository.class);
    CompartmentRepository compartments = mock(CompartmentRepository.class);
    StockService stock = mock(StockService.class);
    AccessService access = mock(AccessService.class);
    PushService push = mock(PushService.class);

    UUID patientId = UUID.randomUUID();
    UUID medId = UUID.randomUUID();
    UUID doseId = UUID.randomUUID();
    UUID ownerId = UUID.randomUUID();

    ScheduledDose dose = new ScheduledDose();
    dose.setId(doseId);
    dose.setPatientId(patientId);
    dose.setMedicationId(medId);
    dose.setStatus(DoseStatus.PENDING);

    when(events.existsById(any())).thenReturn(false);
    when(doses.findByIdForUpdate(doseId)).thenReturn(Optional.of(dose));
    when(access.recipients(patientId)).thenReturn(Set.of(ownerId));

    DoseService service = new DoseService(doses, events, medications, compartments, stock, access,
        push, new AppProperties(), FIXED_CLOCK);

    service.record(new DoseService.Command(UUID.randomUUID(), doseId, patientId, medId,
        DoseEventType.BOX_OPENED, Source.DEVICE, null, UUID.randomUUID(), 1, NOW, 1L, null));

    verify(stock, never()).deduct(any(), anyInt(), any());
    verify(push).send(eq(Set.of(ownerId)), isNull(), isNull(), eq(Map.of(
        "type", "SYNC",
        "reason", "BOX_OPENED",
        "source", "DEVICE",
        "patientId", patientId.toString())));
  }

  @Test
  @SuppressWarnings("unchecked")
  void revokingGrantNotifiesRevokedGuestWithSilentSyncPush() {
    PatientRepository patients = mock(PatientRepository.class);
    AccessGrantRepository grants = mock(AccessGrantRepository.class);
    UserRepository users = mock(UserRepository.class);
    CompartmentRepository compartments = mock(CompartmentRepository.class);
    AccessService access = mock(AccessService.class);
    AuditService audit = mock(AuditService.class);
    PushService push = mock(PushService.class);
    ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    DoseGenerator generator = mock(DoseGenerator.class);

    UUID ownerId = UUID.randomUUID();
    UUID granteeId = UUID.randomUUID();
    UUID patientId = UUID.randomUUID();
    UUID grantId = UUID.randomUUID();

    AccessGrant grant = new AccessGrant();
    grant.setId(grantId);
    grant.setPatientId(patientId);
    grant.setGranteeUserId(granteeId);

    when(grants.findByIdAndPatientId(grantId, patientId)).thenReturn(Optional.of(grant));
    when(access.recipients(patientId)).thenReturn(Set.of(ownerId)); // convidado ja nao esta nos ativos

    PatientService service = new PatientService(patients, grants, users, compartments, access, audit,
        push, new AppProperties(), FIXED_CLOCK, publisher, generator);

    service.revoke(ownerId, patientId, grantId);

    ArgumentCaptor<Set<UUID>> targetsCaptor = ArgumentCaptor.forClass(Set.class);
    verify(push).send(targetsCaptor.capture(), isNull(), isNull(), eq(Map.of(
        "type", "SYNC",
        "reason", "GRANT_REVOKED",
        "patientId", patientId.toString())));
    assertTrue(targetsCaptor.getValue().contains(ownerId));
    assertTrue(targetsCaptor.getValue().contains(granteeId));
  }
}
