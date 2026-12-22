package by.ipprpo.autoservice.notification;

/**
 * Дополнительная зависимость для отправки уведомлений клиенту автосервиса (ЛР №9, вариант 4).
 */
public interface NotificationService {

    void sendNotification(String message);
}
