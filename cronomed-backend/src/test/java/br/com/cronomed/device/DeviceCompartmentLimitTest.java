package br.com.cronomed.device;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import br.com.cronomed.audit.AuditService;
import br.com.cronomed.common.ApiException;
import br.com.cronomed.config.AppProperties;
import br.com.cronomed.device.mqtt.DeviceMessagePublisher;
import br.com.cronomed.medication.MedicationRepository;
import br.com.cronomed.patient.AccessService;
import br.com.cronomed.patient.Patient;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;

class DeviceCompartmentLimitTest {

    private DeviceService newService(CompartmentRepository compartments) {
        return new DeviceService(
                mock(DeviceRepository.class),
                compartments,
                mock(MedicationRepository.class),
                mock(AccessService.class),
                mock(PasswordEncoder.class),
                mock(AuditService.class),
                new AppProperties(),
                Clock.fixed(Instant.parse("2026-11-25T05:00:00Z"), ZoneOffset.UTC),
                mock(ApplicationEventPublisher.class),
                mock(DeviceMessagePublisher.class)
        );
    }

    private IotDevice activeDevice(UUID ownerId) {
        IotDevice d = new IotDevice();
        d.setId(UUID.randomUUID());
        d.setOwnerId(ownerId);
        d.setStatus(DeviceStatus.ACTIVE);
        return d;
    }

    private Patient patientOf(UUID ownerId) {
        Patient p = new Patient();
        p.setId(UUID.randomUUID());
        p.setOwnerId(ownerId);
        return p;
    }

    private Compartment compartment(UUID deviceId, int index, UUID patientId) {
        Compartment c = new Compartment();
        c.setId(UUID.randomUUID());
        c.setDeviceId(deviceId);
        c.setIndexNumber(index);
        c.setPatientId(patientId);
        return c;
    }

    @Test
    void allowsAssigningUpToSixCompartmentsForSinglePatient() {
        CompartmentRepository compartments = mock(CompartmentRepository.class);
        DeviceService service = newService(compartments);

        UUID ownerId = UUID.randomUUID();
        IotDevice device = activeDevice(ownerId);
        Patient patient = patientOf(ownerId);

        List<Compartment> all = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            all.add(compartment(device.getId(), i, patient.getId()));
        }
        Compartment sixth = compartment(device.getId(), 6, null);
        all.add(sixth);

        when(compartments.findByDeviceIdOrderByIndexNumber(device.getId())).thenReturn(all);

        service.assignPatient(sixth, patient, device);

        assertEquals(patient.getId(), sixth.getPatientId());
    }

    @Test
    void blocksAssigningSecondPatientToSameDevice() {
        CompartmentRepository compartments = mock(CompartmentRepository.class);
        DeviceService service = newService(compartments);

        UUID ownerId = UUID.randomUUID();
        IotDevice device = activeDevice(ownerId);
        Patient patient1 = patientOf(ownerId);
        Patient patient2 = patientOf(ownerId);

        Compartment c1 = compartment(device.getId(), 1, patient1.getId());
        Compartment c2 = compartment(device.getId(), 2, null);

        when(compartments.findByDeviceIdOrderByIndexNumber(device.getId())).thenReturn(List.of(c1, c2));

        ApiException ex = assertThrows(ApiException.class, () -> service.assignPatient(c2, patient2, device));
        assertEquals("DEVICE_PATIENT_LIMIT", ex.getCode());
    }

    @Test
    void blocksAssigningPatientFromDifferentOwner() {
        CompartmentRepository compartments = mock(CompartmentRepository.class);
        DeviceService service = newService(compartments);

        IotDevice device = activeDevice(UUID.randomUUID());
        Patient otherOwnerPatient = patientOf(UUID.randomUUID());
        Compartment c1 = compartment(device.getId(), 1, null);

        assertThrows(ApiException.class, () -> service.assignPatient(c1, otherOwnerPatient, device));
    }
}