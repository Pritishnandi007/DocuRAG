package com.project.ragchat.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that the production Spring profile disables password-reset OTP logging.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:prodprofiletestdb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "jwt.secret=dGVzdC1zZWNyZXQtZm9yLXVuaXQtdGVzdHMtb25seS1ub3QtcmVhbC0yNTZiaXQ=",
        "jwt.expiration-ms=3600000",
        "gemini.api-key=test-api-key-not-used-in-unit-tests",
        "cors.allowed-origin=http://localhost:3000",
        "app.embedding-store-path=target/prod-profile-test-embeddings.json"
})
@ActiveProfiles("prod")
@ExtendWith(OutputCaptureExtension.class)
class PasswordResetProdProfileTest {

    @Value("${password-reset.log-code-to-console}")
    private boolean logCodeToConsole;

    @Autowired
    private PasswordResetService passwordResetService;

    @Test
    @DisplayName("prod profile resolves password-reset.log-code-to-console to false and suppresses OTP output")
    void prodProfile_disablesOtpLogging(CapturedOutput output) {
        assertThat(logCodeToConsole).isFalse();

        String email = "prodcheck@example.com";
        passwordResetService.issueCode(email);

        assertThat(output.getOut()).doesNotContain("[DEV AUTH]");
        assertThat(output.getOut()).doesNotContain(email);
        assertThat(output.getOut()).contains("pr***@example.com");
    }
}
