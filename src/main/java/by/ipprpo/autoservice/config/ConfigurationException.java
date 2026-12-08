package by.ipprpo.autoservice.config;

/**
 * Исключение, сигнализирующее об ошибке загрузки или проверки конфигурации приложения.
 */
public class ConfigurationException extends RuntimeException {

    public ConfigurationException(String message) {
        super(message);
    }

    public ConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
