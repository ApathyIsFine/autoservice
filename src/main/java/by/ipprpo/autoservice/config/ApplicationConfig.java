package by.ipprpo.autoservice.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Properties;
import java.util.Set;

/**
 * Конфигурация приложения «Автосервис» (ЛР №7, вариант 4).
 * Отвечает за выбор внешнего файла конфигурации, загрузку параметров,
 * преобразование типов, проверку обязательных настроек и безопасную работу с секретным ключом.
 */
public final class ApplicationConfig {

    public static final String PROP_CONFIG_PATH = "app.config";
    public static final String ENV_CONFIG_PATH = "APP_CONFIG";
    public static final String PROP_APP_ENV = "app.env";
    public static final String ENV_APP_ENV = "APP_ENV";
    public static final String PROP_STATUS_SECRET = "autoservice.status.key";
    public static final String ENV_STATUS_SECRET = "AUTOSERVICE_STATUS_KEY";

    public static final String KEY_ENVIRONMENT = "app.environment";
    public static final String KEY_APP_NAME = "app.name";
    public static final String KEY_AVAILABLE_WORKSTATIONS = "autoservice.workstations.available";
    public static final String KEY_SLOT_DURATION_MINUTES = "autoservice.slot.duration.minutes";
    public static final String KEY_LOGGING_LEVEL = "logging.level";

    public static final String DEFAULT_APP_NAME = "Autoservice";
    public static final String DEFAULT_LOGGING_LEVEL = "INFO";
    public static final int MIN_WORKSTATIONS = 1;
    public static final int MAX_WORKSTATIONS = 100;
    public static final int MIN_SLOT_DURATION_MINUTES = 15;
    public static final int MAX_SLOT_DURATION_MINUTES = 480;

    private static final Set<String> SUPPORTED_ENVIRONMENTS = Set.of("dev", "test", "prod");
    private static final Set<String> SUPPORTED_LOG_LEVELS = Set.of("DEBUG", "INFO", "WARN", "ERROR");
    private static final Logger LOGGER = LoggerFactory.getLogger(ApplicationConfig.class);

    private final String environment;
    private final String appName;
    private final int availableWorkstations;
    private final int slotDurationMinutes;
    private final String loggingLevel;
    private final String statusChangeSecret;

    public ApplicationConfig(
            String environment,
            String appName,
            int availableWorkstations,
            int slotDurationMinutes,
            String loggingLevel,
            String statusChangeSecret) {
        this.environment = validateEnvironment(environment);
        this.appName = isBlank(appName) ? DEFAULT_APP_NAME : appName.trim();
        this.availableWorkstations = validateRange(
                KEY_AVAILABLE_WORKSTATIONS, availableWorkstations, MIN_WORKSTATIONS, MAX_WORKSTATIONS);
        this.slotDurationMinutes = validateRange(
                KEY_SLOT_DURATION_MINUTES, slotDurationMinutes, MIN_SLOT_DURATION_MINUTES, MAX_SLOT_DURATION_MINUTES);
        this.loggingLevel = validateLoggingLevel(loggingLevel);
        this.statusChangeSecret = isBlank(statusChangeSecret) ? null : statusChangeSecret;
    }

    /**
     * Конфигурация по умолчанию для обратной совместимости модульных тестов предыдущих ЛР.
     */
    public static ApplicationConfig defaultConfig() {
        return new ApplicationConfig("dev", DEFAULT_APP_NAME, 10, 30, DEFAULT_LOGGING_LEVEL, null);
    }

    /**
     * Загружает конфигурацию из внешнего файла.
     * Приоритет выбора источника:
     * 1) системное свойство -Dapp.config
     * 2) переменная окружения APP_CONFIG
     * 3) системное свойство -Dapp.env (config/<env>.properties)
     * 4) переменная окружения APP_ENV (config/<env>.properties)
     */
    public static ApplicationConfig load() {
        Path configPath = resolveConfigPath(
                System.getProperty(PROP_CONFIG_PATH),
                System.getenv(ENV_CONFIG_PATH),
                System.getProperty(PROP_APP_ENV),
                System.getenv(ENV_APP_ENV));
        String secret = resolveSecret(
                System.getProperty(PROP_STATUS_SECRET),
                System.getenv(ENV_STATUS_SECRET));
        return loadFromFile(configPath, secret);
    }

    static Path resolveConfigPath(String propPath, String envPath, String propEnv, String envName) {
        if (!isBlank(propPath)) {
            LOGGER.info("Configuration file selected via system property -D{}={}", PROP_CONFIG_PATH, propPath.trim());
            return Paths.get(propPath.trim());
        }
        if (!isBlank(envPath)) {
            LOGGER.info("Configuration file selected via environment variable {}={}", ENV_CONFIG_PATH, envPath.trim());
            return Paths.get(envPath.trim());
        }
        String selectedEnv = !isBlank(propEnv) ? propEnv.trim() : (!isBlank(envName) ? envName.trim() : null);
        if (selectedEnv != null) {
            validateEnvironment(selectedEnv);
            Path path = Paths.get("config", selectedEnv + ".properties");
            LOGGER.info("Configuration file resolved from environment '{}': {}", selectedEnv, path);
            return path;
        }
        String message = "Configuration file is not specified. Provide -D" + PROP_CONFIG_PATH
                + "=<path>, " + ENV_CONFIG_PATH + "=<path>, -D" + PROP_APP_ENV + "=<env>, or " + ENV_APP_ENV + "=<env>";
        LOGGER.error("Configuration rejected: {}", message);
        throw new ConfigurationException(message);
    }

    static String resolveSecret(String propSecret, String envSecret) {
        if (!isBlank(propSecret)) {
            return propSecret;
        }
        if (!isBlank(envSecret)) {
            return envSecret;
        }
        return null;
    }

    public static ApplicationConfig loadFromFile(Path configPath) {
        String secret = resolveSecret(
                System.getProperty(PROP_STATUS_SECRET),
                System.getenv(ENV_STATUS_SECRET));
        return loadFromFile(configPath, secret);
    }

    public static ApplicationConfig loadFromFile(Path configPath, String statusChangeSecret) {
        if (configPath == null) {
            LOGGER.error("Configuration rejected: configuration path is null");
            throw new ConfigurationException("Путь к файлу конфигурации не задан");
        }
        if (!Files.exists(configPath) || !Files.isRegularFile(configPath)) {
            LOGGER.error("Configuration rejected: file not found at {}", configPath.toAbsolutePath());
            throw new ConfigurationException("Файл конфигурации не найден: " + configPath);
        }
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(configPath)) {
            properties.load(in);
        } catch (IOException e) {
            LOGGER.error("Configuration rejected: failed to read file {}", configPath.toAbsolutePath(), e);
            throw new ConfigurationException("Не удалось прочитать файл конфигурации: " + configPath, e);
        }
        return loadFromProperties(properties, statusChangeSecret);
    }

    public static ApplicationConfig loadFromProperties(Properties properties, String statusChangeSecret) {
        if (properties == null) {
            LOGGER.error("Configuration rejected: properties object is null");
            throw new ConfigurationException("Объект настроек не задан");
        }
        if (properties.containsKey(PROP_STATUS_SECRET)) {
            LOGGER.warn("Property '{}' found in configuration file; secrets must be supplied via Jenkins Credentials "
                    + "or environment variables, ignoring file value", PROP_STATUS_SECRET);
        }

        String environment = requireNonBlank(properties, KEY_ENVIRONMENT);
        String appName = properties.getProperty(KEY_APP_NAME, DEFAULT_APP_NAME);
        int availableWorkstations = requireInt(properties, KEY_AVAILABLE_WORKSTATIONS);
        int slotDurationMinutes = requireInt(properties, KEY_SLOT_DURATION_MINUTES);
        String loggingLevel = properties.getProperty(KEY_LOGGING_LEVEL, DEFAULT_LOGGING_LEVEL);

        ApplicationConfig config = new ApplicationConfig(
                environment,
                appName,
                availableWorkstations,
                slotDurationMinutes,
                loggingLevel,
                statusChangeSecret);

        LOGGER.info("Configuration loaded successfully: environment={}, appName={}, availableWorkstations={}, "
                        + "slotDurationMinutes={}, loggingLevel={}, statusAccessKeyConfigured={}",
                config.environment,
                config.appName,
                config.availableWorkstations,
                config.slotDurationMinutes,
                config.loggingLevel,
                config.hasStatusChangeSecret());
        return config;
    }

    private static String requireNonBlank(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (isBlank(value)) {
            LOGGER.error("Configuration rejected: required parameter '{}' is missing or empty", key);
            throw new ConfigurationException("Отсутствует обязательный параметр конфигурации: " + key);
        }
        return value.trim();
    }

    private static int requireInt(Properties properties, String key) {
        String raw = requireNonBlank(properties, key);
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            LOGGER.error("Configuration rejected: parameter '{}' must be an integer, got '{}'", key, raw);
            throw new ConfigurationException(
                    "Параметр '" + key + "' должен быть целым числом, получено: '" + raw + "'", e);
        }
    }

    private static String validateEnvironment(String environment) {
        if (isBlank(environment)) {
            LOGGER.error("Configuration rejected: required parameter '{}' is missing or empty", KEY_ENVIRONMENT);
            throw new ConfigurationException("Отсутствует обязательный параметр конфигурации: " + KEY_ENVIRONMENT);
        }
        String normalized = environment.trim().toLowerCase();
        if (!SUPPORTED_ENVIRONMENTS.contains(normalized)) {
            LOGGER.error("Configuration rejected: unsupported environment '{}' (supported: {})",
                    environment, SUPPORTED_ENVIRONMENTS);
            throw new ConfigurationException("Неподдерживаемое окружение: '" + environment
                    + "'. Допустимые значения: " + SUPPORTED_ENVIRONMENTS);
        }
        return normalized;
    }

    private static int validateRange(String key, int value, int min, int max) {
        if (value < min || value > max) {
            LOGGER.error("Configuration rejected: parameter '{}'={} is out of allowed range [{}..{}]",
                    key, value, min, max);
            throw new ConfigurationException(
                    "Недопустимое значение параметра '" + key + "': " + value
                            + " (допустимый диапазон: " + min + ".." + max + ")");
        }
        return value;
    }

    private static String validateLoggingLevel(String level) {
        if (isBlank(level)) {
            return DEFAULT_LOGGING_LEVEL;
        }
        String normalized = level.trim().toUpperCase();
        if (!SUPPORTED_LOG_LEVELS.contains(normalized)) {
            LOGGER.error("Configuration rejected: unsupported logging level '{}' (supported: {})",
                    level, SUPPORTED_LOG_LEVELS);
            throw new ConfigurationException("Недопустимый уровень журналирования: '" + level
                    + "'. Допустимые значения: " + SUPPORTED_LOG_LEVELS);
        }
        return normalized;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public String getEnvironment() {
        return environment;
    }

    public String getAppName() {
        return appName;
    }

    public int getAvailableWorkstations() {
        return availableWorkstations;
    }

    public int getSlotDurationMinutes() {
        return slotDurationMinutes;
    }

    public String getLoggingLevel() {
        return loggingLevel;
    }

    public boolean hasStatusChangeSecret() {
        return statusChangeSecret != null;
    }

    /**
     * Безопасная проверка ключа доступа без раскрытия хранимого секрета.
     */
    public boolean matchesStatusChangeSecret(String candidateKey) {
        if (statusChangeSecret == null || isBlank(candidateKey)) {
            return false;
        }
        return MessageDigest.isEqual(
                statusChangeSecret.getBytes(StandardCharsets.UTF_8),
                candidateKey.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public String toString() {
        return "ApplicationConfig{environment='" + environment + '\''
                + ", appName='" + appName + '\''
                + ", availableWorkstations=" + availableWorkstations
                + ", slotDurationMinutes=" + slotDurationMinutes
                + ", loggingLevel='" + loggingLevel + '\''
                + ", statusAccessKeyConfigured=" + hasStatusChangeSecret() + '}';
    }
}
