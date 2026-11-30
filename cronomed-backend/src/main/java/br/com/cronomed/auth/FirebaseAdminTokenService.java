package br.com.cronomed.auth;

import br.com.cronomed.config.FirebaseAppManager;
import br.com.cronomed.user.User;
import com.google.firebase.auth.AuthErrorCode;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthException;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(prefix = "cronomed.firebase", name = "auth-enabled", havingValue = "true")
public class FirebaseAdminTokenService implements FirebaseTokenService {

  private static final Logger log = LoggerFactory.getLogger(FirebaseAdminTokenService.class);

  private final FirebaseAppManager firebaseAppManager;

  public FirebaseAdminTokenService(FirebaseAppManager firebaseAppManager) {
    this.firebaseAppManager = firebaseAppManager;
  }

  @PostConstruct
  void init() throws IOException {
    firebaseAppManager.ensureInitialized();
  }

  @Override
  public String createCustomToken(User user) {
    try {
      Map<String, Object> claims = Map.of(
          "profileType", user.getProfileType().name(),
          "tokenVersion", user.getTokenVersion());
      return FirebaseAuth.getInstance().createCustomToken(user.getId().toString(), claims);
    } catch (FirebaseAuthException ex) {
      log.error("Falha ao emitir Custom Token Firebase para usuario {}", user.getId(), ex);
      throw new IllegalStateException("Nao foi possivel emitir credencial Firebase", ex);
    }
  }

  @Override
  public void revokeRefreshTokens(UUID userId) {
    try {
      FirebaseAuth.getInstance().revokeRefreshTokens(userId.toString());
    } catch (FirebaseAuthException ex) {
      if (ex.getAuthErrorCode() == AuthErrorCode.USER_NOT_FOUND) {
        log.debug("Usuario {} ainda nao possui sessao no Firebase Auth", userId);
        return;
      }
      log.warn("Falha ao revogar refresh tokens Firebase do usuario {}: {}", userId, ex.getAuthErrorCode());
    }
  }
}
