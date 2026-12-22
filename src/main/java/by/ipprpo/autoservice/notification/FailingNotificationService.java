package by.ipprpo.autoservice.notification;

/**
 * Тестовая реализация для моделирования отказа внешней службы уведомлений (ЛР №9, вариант 4).
 */
public class FailingNotificationService implements NotificationService {

    @Override
    public void sendNotification(String message) {
        throw new IllegalStateException("Notification service is unavailable");
    }
}
