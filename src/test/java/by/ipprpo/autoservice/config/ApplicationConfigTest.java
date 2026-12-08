package by.ipprpo.autoservice.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Проверка загрузки конфигурации, валидации, значений по умолчанию,
 * журналирования ошибок и защиты секрета (ЛР №7, вариант 4).
 */
class ApplicationConfigTest {

    private Logger configLogger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        configLogger = (Logger) LoggerFactory.getLogger(ApplicationConfig.class);
        appender = new ListAppender<>();
        appender.start();
        configLogger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        configLogger.detachAppender(appender);
    }

    @Test
    void loadsDevAndTestExternalFilesWithDifferentParameters() {
        ApplicationConfig dev = ApplicationConfig.loadFromFile(Paths.get("config", "dev.properties"), null);
        ApplicationConfig test = ApplicationConfig.loadFromFile(Paths.get("config", "test.properties"), null);

        assertEquals("dev", dev.getEnvironment());
        assertEquals(2, dev.getAvailableWorkstations());
        assertEquals(30, dev.getSlotDurationMinutes());
        assertEquals("DEBUG", dev.getLoggingLevel());

        assertEquals("test", test.getEnvironment());
        assertEquals(4, test.getAvailableWorkstations());
        assertEquals(60, test.getSlotDurationMinutes());
        assertEquals("INFO", test.getLoggingLevel());
    }

    @Test
    void optionalParametersUseDocumentedDefaults() {
        Properties props = validProperties();
        props.remove(ApplicationConfig.KEY_APP_NAME);
        props.remove(ApplicationConfig.KEY_LOGGING_LEVEL);

        ApplicationConfig config = ApplicationConfig.loadFromProperties(props, null);

        assertEquals(ApplicationConfig.DEFAULT_APP_NAME, config.getAppName());
        assertEquals(ApplicationConfig.DEFAULT_LOGGING_LEVEL, config.getLoggingLevel());
    }

    @Test
    void systemPropertyHasPriorityOverEnvironmentVariable() {
        Path resolved = ApplicationConfig.resolveConfigPath(
                "config/dev.properties",
                "config/test.properties",
                "test",
                "test");
        assertEquals(Paths.get("config/dev.properties"), resolved);

        Path fromEnvVar = ApplicationConfig.resolveConfigPath(null, "config/test.properties", "dev", "dev");
        assertEquals(Paths.get("config/test.properties"), fromEnvVar);

        Path fromEnvName = ApplicationConfig.resolveConfigPath(null, null, null, "test");
        assertEquals(Paths.get("config", "test.properties"), fromEnvName);
    }

    @Test
    void missingConfigSourceThrowsConfigurationException() {
        assertThrows(ConfigurationException.class,
                () -> ApplicationConfig.resolveConfigPath(null, null, null, null));
        assertTrue(hasLog(Level.ERROR, "Configuration rejected"));
    }

    @Test
    void nonExistentConfigFileThrowsConfigurationException(@TempDir Path tempDir) {
        Path missing = tempDir.resolve("missing.properties");
        assertThrows(ConfigurationException.class, () -> ApplicationConfig.loadFromFile(missing, null));
        assertTrue(hasLog(Level.ERROR, "file not found"));
    }

    @Test
    void missingRequiredParametersAreRejected() {
        Properties withoutEnv = validProperties();
        withoutEnv.remove(ApplicationConfig.KEY_ENVIRONMENT);
        assertThrows(ConfigurationException.class, () -> ApplicationConfig.loadFromProperties(withoutEnv, null));

        Properties withoutWorkstations = validProperties();
        withoutWorkstations.remove(ApplicationConfig.KEY_AVAILABLE_WORKSTATIONS);
        assertThrows(ConfigurationException.class,
                () -> ApplicationConfig.loadFromProperties(withoutWorkstations, null));

        Properties withoutSlot = validProperties();
        withoutSlot.remove(ApplicationConfig.KEY_SLOT_DURATION_MINUTES);
        assertThrows(ConfigurationException.class, () -> ApplicationConfig.loadFromProperties(withoutSlot, null));
    }

    @Test
    void nonNumericParameterIsRejected() {
        Properties props = validProperties();
        props.setProperty(ApplicationConfig.KEY_AVAILABLE_WORKSTATIONS, "abc");

        ConfigurationException ex = assertThrows(
                ConfigurationException.class,
                () -> ApplicationConfig.loadFromProperties(props, null));

        assertTrue(ex.getMessage().contains(ApplicationConfig.KEY_AVAILABLE_WORKSTATIONS));
        assertTrue(hasLog(Level.ERROR, "must be an integer"));
    }

    @Test
    void zeroOrNegativeWorkstationsAreRejected() {
        Properties zero = validProperties();
        zero.setProperty(ApplicationConfig.KEY_AVAILABLE_WORKSTATIONS, "0");
        assertThrows(ConfigurationException.class, () -> ApplicationConfig.loadFromProperties(zero, null));

        Properties negative = validProperties();
        negative.setProperty(ApplicationConfig.KEY_AVAILABLE_WORKSTATIONS, "-3");
        assertThrows(ConfigurationException.class, () -> ApplicationConfig.loadFromProperties(negative, null));
    }

    @Test
    void invalidSlotDurationIsRejected() {
        Properties tooShort = validProperties();
        tooShort.setProperty(ApplicationConfig.KEY_SLOT_DURATION_MINUTES, "0");
        assertThrows(ConfigurationException.class, () -> ApplicationConfig.loadFromProperties(tooShort, null));

        Properties negative = validProperties();
        negative.setProperty(ApplicationConfig.KEY_SLOT_DURATION_MINUTES, "-15");
        assertThrows(ConfigurationException.class, () -> ApplicationConfig.loadFromProperties(negative, null));

        Properties tooLong = validProperties();
        tooLong.setProperty(ApplicationConfig.KEY_SLOT_DURATION_MINUTES, "1000");
        assertThrows(ConfigurationException.class, () -> ApplicationConfig.loadFromProperties(tooLong, null));
    }

    @Test
    void unsupportedEnvironmentIsRejected() {
        Properties props = validProperties();
        props.setProperty(ApplicationConfig.KEY_ENVIRONMENT, "staging");

        assertThrows(ConfigurationException.class, () -> ApplicationConfig.loadFromProperties(props, null));
        assertTrue(hasLog(Level.ERROR, "unsupported environment"));
    }

    @Test
    void secretIsValidatedWithoutLeakingToLogsOrToString(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("custom.properties");
        String content = "app.environment=dev\n"
                + "autoservice.workstations.available=2\n"
                + "autoservice.slot.duration.minutes=30\n";
        Files.writeString(file, content, StandardCharsets.UTF_8);

        String dummySecret = "dummy-test-secret-token-777";
        ApplicationConfig config = ApplicationConfig.loadFromFile(file, dummySecret);

        assertTrue(config.hasStatusChangeSecret());
        assertTrue(config.matchesStatusChangeSecret(dummySecret));
        assertFalse(config.matchesStatusChangeSecret("wrong-token"));
        assertFalse(config.toString().contains(dummySecret));
        assertTrue(appender.list.stream()
                .noneMatch(event -> event.getFormattedMessage().contains(dummySecret)));
    }

    private Properties validProperties() {
        Properties props = new Properties();
        props.setProperty(ApplicationConfig.KEY_ENVIRONMENT, "dev");
        props.setProperty(ApplicationConfig.KEY_APP_NAME, "Autoservice-Unit");
        props.setProperty(ApplicationConfig.KEY_AVAILABLE_WORKSTATIONS, "2");
        props.setProperty(ApplicationConfig.KEY_SLOT_DURATION_MINUTES, "30");
        props.setProperty(ApplicationConfig.KEY_LOGGING_LEVEL, "INFO");
        return props;
    }

    private boolean hasLog(Level level, String fragment) {
        return appender.list.stream()
                .anyMatch(event -> event.getLevel() == level && event.getFormattedMessage().contains(fragment));
    }
}
