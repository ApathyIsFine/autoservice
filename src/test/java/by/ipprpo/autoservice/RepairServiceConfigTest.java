package by.ipprpo.autoservice;

import by.ipprpo.autoservice.config.ApplicationConfig;
import by.ipprpo.autoservice.model.Car;
import by.ipprpo.autoservice.model.Customer;
import by.ipprpo.autoservice.model.OrderStatus;
import by.ipprpo.autoservice.model.RepairOrder;
import by.ipprpo.autoservice.repository.InMemoryRepairRepository;
import by.ipprpo.autoservice.service.RepairService;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Проверка влияния внешней конфигурации (dev/test) и тестового секрета
 * на поведение бизнес-логики автосервиса (ЛР №7, вариант 4).
 */
class RepairServiceConfigTest {

    @Test
    void devConfigEnforcesTwoWorkstationsAndThirtyMinuteSlots() {
        ApplicationConfig devConfig = ApplicationConfig.loadFromFile(Paths.get("config", "dev.properties"), null);
        RepairService service = new RepairService(new InMemoryRepairRepository(), devConfig);

        RepairOrder first = createOrderForIndex(service, 1);
        RepairOrder second = createOrderForIndex(service, 2);

        assertEquals(30, first.getSlotDurationMinutes());
        assertEquals(30, second.getSlotDurationMinutes());
        assertEquals(2, service.getOccupiedWorkstations());
        assertEquals(60, service.calculateTotalScheduledMinutes());

        assertThrows(IllegalStateException.class, () -> createOrderForIndex(service, 3));

        // После отмены одного заказа рабочий пост освобождается
        service.cancelOrder(first.getId());
        assertEquals(1, service.getOccupiedWorkstations());
        RepairOrder third = createOrderForIndex(service, 3);
        assertEquals(30, third.getSlotDurationMinutes());
        assertEquals(2, service.getOccupiedWorkstations());
    }

    @Test
    void testConfigAllowsFourWorkstationsAndSixtyMinuteSlots() {
        ApplicationConfig testConfig = ApplicationConfig.loadFromFile(Paths.get("config", "test.properties"), null);
        RepairService service = new RepairService(new InMemoryRepairRepository(), testConfig);

        for (int i = 1; i <= 4; i++) {
            RepairOrder order = createOrderForIndex(service, i);
            assertEquals(60, order.getSlotDurationMinutes());
        }
        assertEquals(4, service.getOccupiedWorkstations());
        assertEquals(240, service.calculateTotalScheduledMinutes());

        assertThrows(IllegalStateException.class, () -> createOrderForIndex(service, 5));
    }

    @Test
    void statusChangeRequiresValidSecretKeyAndNeverLogsSecret() {
        String dummySecret = "dummy-status-access-key-999";
        ApplicationConfig config = ApplicationConfig.loadFromFile(Paths.get("config", "dev.properties"), dummySecret);
        RepairService service = new RepairService(new InMemoryRepairRepository(), config);

        Logger serviceLogger = (Logger) LoggerFactory.getLogger(RepairService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        serviceLogger.addAppender(appender);
        try {
            RepairOrder order = createOrderForIndex(service, 1);

            assertThrows(SecurityException.class,
                    () -> service.changeOrderStatusWithKey(order.getId(), OrderStatus.CANCELLED, "wrong-key"));
            assertEquals(OrderStatus.OPEN, service.getOrder(order.getId()).getOrderStatus());

            service.changeOrderStatusWithKey(order.getId(), OrderStatus.CANCELLED, dummySecret);
            assertEquals(OrderStatus.CANCELLED, service.getOrder(order.getId()).getOrderStatus());

            assertTrue(appender.list.stream()
                    .noneMatch(event -> event.getFormattedMessage().contains(dummySecret)));
        } finally {
            serviceLogger.detachAppender(appender);
        }
    }

    @Test
    void statusChangeFailsWhenSecretIsNotConfigured() {
        ApplicationConfig config = ApplicationConfig.loadFromFile(Paths.get("config", "dev.properties"), null);
        RepairService service = new RepairService(new InMemoryRepairRepository(), config);
        RepairOrder order = createOrderForIndex(service, 1);

        assertThrows(IllegalStateException.class,
                () -> service.changeOrderStatusWithKey(order.getId(), OrderStatus.CANCELLED, "any-key"));
    }

    @Test
    void smokeTestPassesForDevAndTestConfigurations() {
        String dummySecret = "dummy-smoke-secret-2026";
        ApplicationConfig devConfig = ApplicationConfig.loadFromFile(
                Paths.get("config", "dev.properties"), dummySecret);
        ApplicationConfig testConfig = ApplicationConfig.loadFromFile(
                Paths.get("config", "test.properties"), dummySecret);

        Main.runSmokeTest(devConfig, dummySecret);
        Main.runSmokeTest(testConfig, dummySecret);
    }

    private RepairOrder createOrderForIndex(RepairService service, int idx) {
        Customer customer = new Customer(idx, "Клиент " + idx, "+7-900-000-00-0" + idx);
        Car car = new Car(idx, "A00" + idx + "BV", "Toyota", "Camry", customer);
        return service.createOrder(customer, car, "ТО #" + idx);
    }
}
