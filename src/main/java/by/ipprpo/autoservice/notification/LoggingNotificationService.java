package by.ipprpo.autoservice.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Штатная реализация службы уведомлений: фиксирует отправку уведомления в журнале.
 */
public class LoggingNotificationService implements NotificationService {

    private static final Logger LOGGER = LoggerFactory.getLogger(LoggingNotificationService.class);

    @Override
    public void sendNotification(String message) {
        LOGGER.info("Customer notification sent: {}", message);
    }
}
