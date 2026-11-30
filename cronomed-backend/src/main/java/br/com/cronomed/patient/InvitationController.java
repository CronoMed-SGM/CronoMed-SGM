package br.com.cronomed.patient;

import br.com.cronomed.auth.AuthService;
import br.com.cronomed.auth.CurrentUser;
import br.com.cronomed.common.ApiException;
import br.com.cronomed.user.User;
import br.com.cronomed.user.UserRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Convites sao autorizacoes pendentes no mesmo PostgreSQL usado pelo portal e pelo app. */
@RestController
@RequestMapping("/api/v1")
public class InvitationController {
    private final JdbcTemplate db;
    private final AccessService access;
    private final UserRepository users;
    private final PatientService patients;
    private final AccessGrantRepository grants;
    private final Clock clock;

    public InvitationController(JdbcTemplate db, AccessService access, UserRepository users,
            PatientService patients, AccessGrantRepository grants, Clock clock) {
        this.db=db; this.access=access; this.users=users; this.patients=patients; this.grants=grants; this.clock=clock;
    }
    public record Create(@Pattern(regexp="[a-fA-F0-9]{32}") String code,
        @NotBlank @Size(max=120) String name, @Email @Size(max=180) String email,
        @Size(max=30) String whatsapp, @NotNull GrantLevel level, @AssertTrue boolean consentAccepted) {}
    public record Accept(@NotBlank @Pattern(regexp="FAMILIAR|CUIDADOR|ENFERMEIRO|MEDICO") String role,
        @Size(max=60) String registration, @Size(max=120) String specialty, @AssertTrue boolean consentAccepted) {}
    public record View(String code, UUID patientId, String ownerName, String name, String email, String whatsapp,
        GrantLevel level, Instant createdAt, Instant expiresAt, String status) {}

    private View map(ResultSet rs, int row) throws SQLException {
        return new View(rs.getString("code"), rs.getObject("patient_id", UUID.class), rs.getString("owner_name"),
            rs.getString("name"),rs.getString("email"),rs.getString("whatsapp"),GrantLevel.valueOf(rs.getString("access_level")),
            rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("expires_at").toInstant(),
            rs.getBoolean("cancelled") ? "CANCELADO" : rs.getTimestamp("accepted_at") == null ? "PENDENTE" : "ACEITO");
    }
    private static final String SELECT = "select i.*, u.name as owner_name from patient_invitations i join users u on u.id=i.owner_id ";
    private View find(String code, boolean lock) {
        if (!code.matches("[a-fA-F0-9]{32}")) throw ApiException.notFound("Convite");
        return db.query(SELECT+"where code=?"+(lock ? " for update" : ""), this::map, code)
            .stream().findFirst().orElseThrow(() -> ApiException.notFound("Convite"));
    }
    @PostMapping("/patients/{id}/invitations") @Transactional
    public View create(@PathVariable UUID id, @Valid @RequestBody Create req) {
        UUID owner = CurrentUser.userId();
        access.requireOwner(owner,id);
        String email = req.email()==null ? "" : AuthService.normalizeEmail(req.email());
        String whatsapp = req.whatsapp()==null ? "" : req.whatsapp().trim();
        if (email.isBlank() && whatsapp.isBlank()) throw ApiException.badRequest("CONTACT_REQUIRED", "Informe email ou WhatsApp");
        String code = req.code()==null ? UUID.randomUUID().toString().replace("-","") : req.code();
        if (!db.queryForList("select code from patient_invitations where code=?",code).isEmpty())
            throw ApiException.conflict("INVITATION_EXISTS", "Este codigo ja existe");
        Instant now = clock.instant();
        db.update("insert into patient_invitations(code,patient_id,owner_id,name,email,whatsapp,access_level,created_at,expires_at) values(?,?,?,?,?,?,?,?,?)",
            code,id,owner,req.name().trim(),email,whatsapp,req.level().name(),java.sql.Timestamp.from(now),java.sql.Timestamp.from(now.plus(Duration.ofDays(7))));
        return find(code,false);
    }
    @GetMapping("/patients/{id}/invitations")
    public List<View> list(@PathVariable UUID id) {
        access.requireOwner(CurrentUser.userId(),id);
        return db.query(SELECT+"where patient_id=? and accepted_at is null and cancelled=false and expires_at>? order by created_at desc",
            this::map,id,java.sql.Timestamp.from(clock.instant()));
    }
    @GetMapping("/public/invitations/{code}")
    public View preview(@PathVariable String code) {
        View v=find(code,false);
        if (!v.status().equals("PENDENTE") || !v.expiresAt().isAfter(clock.instant()))
            throw ApiException.badRequest("INVITATION_EXPIRED", "Convite expirado, utilizado ou cancelado");
        return v;
    }
    @DeleteMapping("/invitations/{code}") @Transactional
    public void cancel(@PathVariable String code) {
        View v=find(code,true); access.requireOwner(CurrentUser.userId(),v.patientId());
        db.update("update patient_invitations set cancelled=true where code=?",code);
    }
    @PostMapping("/invitations/{code}/accept") @Transactional
    public PatientDtos.GrantResponse accept(@PathVariable String code, @Valid @RequestBody Accept req) {
        View v=find(code,true);
        if (!v.status().equals("PENDENTE") || !v.expiresAt().isAfter(clock.instant()))
            throw ApiException.badRequest("INVITATION_EXPIRED", "Convite expirado, utilizado ou cancelado");
        User user=users.findById(CurrentUser.userId()).orElseThrow(() -> ApiException.notFound("Usuario"));
        if (!v.email().isBlank() && !v.email().equalsIgnoreCase(user.getEmail()))
            throw ApiException.forbidden("Entre com a conta do email informado no convite");
        boolean professional = req.role().equals("MEDICO") || req.role().equals("ENFERMEIRO");
        if (professional && (req.registration()==null || req.registration().isBlank()))
            throw ApiException.badRequest("REGISTRATION_REQUIRED", "Informe CRM ou COREN");
        if (req.role().equals("MEDICO") && (req.specialty()==null || req.specialty().isBlank()))
            throw ApiException.badRequest("SPECIALTY_REQUIRED", "Informe a especialidade medica");
        // A pessoa ainda nao tem acesso ao paciente. A autorizacao vem exclusivamente do convite.
        return finishAccept(v, user, req);
    }
    private PatientDtos.GrantResponse finishAccept(View v, User user, Accept req) {
        UUID owner=db.queryForObject("select owner_id from patient_invitations where code=?",UUID.class,v.code());
        Relationship relationship = professional(req.role()) ? Relationship.PROFISSIONAL_SAUDE : Relationship.valueOf(req.role());
        PatientDtos.GrantResponse result=patients.grant(owner,v.patientId(),new PatientDtos.GrantRequest(user.getEmail(),v.level(),relationship,true));
        AccessGrant g=grants.findById(result.id()).orElseThrow();
        g.setRole(req.role());g.setRegistration(req.registration());g.setSpecialty(req.specialty());grants.save(g);
        db.update("update patient_invitations set accepted_at=? where code=?",java.sql.Timestamp.from(clock.instant()),v.code());
        return new PatientDtos.GrantResponse(result.id(), result.patientId(),result.granteeUserId(),result.granteeName(),result.granteeEmail(),
            result.level(),result.relationship(),result.consentAt(),result.createdAt(),false,g.getRole(),g.getRegistration(),g.getSpecialty());
    }
    private static boolean professional(String role) { return role.equals("MEDICO") || role.equals("ENFERMEIRO"); }
}
