package br.com.cronomed.auth;

import br.com.cronomed.user.User;
import java.util.UUID;

/** Emite Custom Tokens para o Firebase Auth com uid = UUID do PostgreSQL e revoga sessoes no Firebase. */
public interface FirebaseTokenService {

  String createCustomToken(User user);

  void revokeRefreshTokens(UUID userId);
}
