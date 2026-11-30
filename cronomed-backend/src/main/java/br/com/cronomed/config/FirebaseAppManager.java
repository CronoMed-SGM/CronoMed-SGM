package br.com.cronomed.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.stereotype.Component;

/** Inicializa o FirebaseApp uma unica vez para uso compartilhado entre Firebase Auth e FCM. */
@Component
public class FirebaseAppManager {

  private final AppProperties props;

  public FirebaseAppManager(AppProperties props) {
    this.props = props;
  }

  public synchronized void ensureInitialized() throws IOException {
    if (!FirebaseApp.getApps().isEmpty()) {
      return;
    }
    String path = resolveCredentialsPath();
    if (path == null || path.isBlank()) {
      throw new IllegalStateException(
          "FIREBASE_CREDENTIALS_PATH ou FCM_CREDENTIALS_PATH e obrigatorio com Firebase habilitado");
    }
    try (InputStream in = new FileInputStream(path)) {
      FirebaseOptions options = FirebaseOptions.builder()
          .setCredentials(GoogleCredentials.fromStream(in))
          .build();
      FirebaseApp.initializeApp(options);
    }
  }

  private String resolveCredentialsPath() {
    String firebasePath = props.getFirebase().getCredentialsPath();
    if (firebasePath != null && !firebasePath.isBlank()) {
      return firebasePath;
    }
    return props.getFcm().getCredentialsPath();
  }
}
