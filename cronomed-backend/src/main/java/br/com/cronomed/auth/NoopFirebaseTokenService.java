package br.com.cronomed.auth;

import br.com.cronomed.user.User;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Implementacao usada em dev/testes quando cronomed.firebase.auth-enabled=false. */
@Service
@ConditionalOnProperty(prefix = "cronomed.firebase", name = "auth-enabled", havingValue = "false", matchIfMissing = true)
public class NoopFirebaseTokenService implements FirebaseTokenService {

  private static final Logger log = LoggerFactory.getLogger(NoopFirebaseTokenService.class);

  @Override
  public String createCustomToken(User user) {
    return null;
  }

  @Override
  public void revokeRefreshTokens(UUID userId) {
    log.debug("[Firebase Auth desabilitado] revogacao ignorada para usuario {}", userId);
  }
}
