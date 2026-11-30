package br.com.cronomed.user;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;

/** Dados do prototipo compartilhados entre o portal e o Android. CPF imutavel apos preenchido. */
@Embeddable @Getter @Setter @NoArgsConstructor
public class ProfileDetails {
    @Size(max=14) @Column(length=14) private String cpf;
    @Size(max=30) @Column(length=30) private String phone;
    @Size(max=30) @Column(name="phone_secondary", length=30) private String phoneSecondary;
    @Size(max=30) @Column(length=30) private String whatsapp;
    @Email @Size(max=180) @Column(name="email_secondary", length=180) private String emailSecondary;
    @Size(max=10) @Column(length=10) private String birth;
}
