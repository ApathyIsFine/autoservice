package by.ipprpo.autoservice;

import by.ipprpo.autoservice.config.ApplicationConfig;
import by.ipprpo.autoservice.config.ConfigurationException;
import by.ipprpo.autoservice.model.Car;
import by.ipprpo.autoservice.model.Customer;
import by.ipprpo.autoservice.model.OrderStatus;
import by.ipprpo.autoservice.model.RepairOrder;
import by.ipprpo.autoservice.notification.FailingNotificationService;
import by.ipprpo.autoservice.repository.InMemoryRepairRepository;
import by.ipprpo.autoservice.service.RepairService;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Тесты надёжности, негативные сценарии, анализ граничных значений,
 * моделирование сбоев и восстановление после ошибок (ЛР №9, вариант 4 — Автосервис).
 */
class ReliabilityTest {

    private SimpleMeterRegistry registry;
    private ApplicationConfig devConfig;
    private RepairService service;
    private Customer customer;
    private Car car;
    private Logger serviceLogger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        devConfig = new ApplicationConfig("dev", "Autoservice-Reliability", 2, 30, "INFO", "dummy-key");
        service = new RepairService(new InMemoryRepairRepository(), registry, devConfig);
        customer = new Customer(1, "Иван Петров", "+7-900-111-22-33");
        car = new Car(1, "A123BV", "Toyota", "Camry", customer);

        serviceLogger = (Logger) LoggerFactory.getLogger(RepairService.class);
        appender = new ListAppender<>();
        appender.start();
        serviceLogger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        serviceLogger.detachAppender(appender);
        registry.close();
    }

    /** Негативный тест 1: отрицательная продолжительность обслуживания отклоняется. */
    @Test
    void negativeDurationIsRejectedAndStateUnchanged() {
        int ordersBefore = service.getAllOrders().size();
        long occupiedBefore = service.getOccupiedWorkstations();

        assertThrows(IllegalArgumentException.class,
                () -> service.createOrder(customer, car, "Диагностика", -10));

        assertEquals(ordersBefore, service.getAllOrders().size());
        assertEquals(occupiedBefore, service.getOccupiedWorkstations());
        assertEquals(1.0, registry.get("autoservice.operations.error").counter().count());
        assertEquals(1.0, registry.get("autoservice.orders").tag("result", "error").counter().count());
        assertTrue(hasLog(Level.ERROR, "invalid service duration"));
    }

    /** Негативный тест 2: нулевая продолжительность обслуживания отклоняется. */
    @Test
    void zeroDurationIsRejectedAndStateUnchanged() {
        assertThrows(IllegalArgumentException.class,
                () -> service.createOrder(customer, car, "Замена масла", 0));

        assertEquals(0, service.getAllOrders().size());
        assertEquals(0, service.getOccupiedWorkstations());
        assertEquals(99.0, registry.get("autoservice.orders").tag("result", "error").counter().count());
    }

    /** Негативный тест 3: превышение доступного количества записей (отсутствие свободных постов). */
    @Test
    void bookingWhenNoFreeWorkstationsFailsAndPreservesState() {
        service.createOrder(customer, car, "ТО #1", 30);
        service.createOrder(customer, car, "ТО #2", 30);

        int ordersBefore = service.getAllOrders().size();
        long occupiedBefore = service.getOccupiedWorkstations();

        assertThrows(IllegalStateException.class,
                () -> service.createOrder(customer, car, "ТО #3 сверх лимита", 30));

        assertEquals(ordersBefore, service.getAllOrders().size());
        assertEquals(occupiedBefore, service.getOccupiedWorkstations());
        assertEquals(2.0, registry.get("autoservice.orders").tag("result", "success").counter().count());
        assertEquals(1.0, registry.get("autoservice.orders").tag("result", "error").counter().count());
        assertTrue(hasLog(Level.ERROR, "no free workstations available"));
    }

    /** Негативный тест 4: пустое описание или отсутствующие клиент/автомобиль отклоняются. */
    @Test
    void nullOrBlankInputsAreRejectedWithoutStateCorruption() {
        assertThrows(IllegalArgumentException.class, () -> service.createOrder(null, car, "Ремонт", 30));
        assertThrows(IllegalArgumentException.class, () -> service.createOrder(customer, null, "Ремонт", 30));
        assertThrows(IllegalArgumentException.class, () -> service.createOrder(customer, car, "   ", 30));
        assertThrows(IllegalArgumentException.class, () -> service.createOrder(customer, car, null, 30));

        assertEquals(0, service.getAllOrders().size());
        assertEquals(4.0, registry.get("autoservice.operations.error").counter().count());
    }

    /** Негативный тест 5: некорректные параметры поиска заказа и чужой автомобиль. */
    @Test
    void unknownOrderAndForeignCarAreRejected() {
        Customer stranger = new Customer(2, "Анна Сидорова", "+7-900-444-55-66");

        assertThrows(IllegalArgumentException.class,
                () -> service.createOrder(stranger, car, "Чужая машина", 30));
        assertThrows(IllegalArgumentException.class, () -> service.getOrder(999));

        assertEquals(0, service.getAllOrders().size());
        assertEquals(1.0, registry.get("autoservice.orders").tag("result", "error").counter().count());
    }

    /** Анализ граничных значений (Boundary Value Analysis) для продолжительности обслуживания [15..480]. */
    @Test
    void boundaryValuesForServiceDurationAreHandledCorrectly() {
        // Ниже нижней границы: -1, 0, 14 -> отказ
        assertThrows(IllegalArgumentException.class, () -> service.createOrder(customer, car, "BVA -1", -1));
        assertThrows(IllegalArgumentException.class, () -> service.createOrder(customer, car, "BVA 0", 0));
        assertThrows(IllegalArgumentException.class, () -> service.createOrder(customer, car, "BVA 14", 14));

        // Допустимые границы: 15 (минимум) и 480 (максимум) -> успех
        RepairOrder minOrder = service.createOrder(customer, car, "BVA 15", 15);
        assertEquals(15, minOrder.getSlotDurationMinutes());
        RepairOrder maxOrder = service.createOrder(customer, car, "BVA 480", 480);
        assertEquals(480, maxOrder.getSlotDurationMinutes());

        // Освободим один пост, чтобы проверить верхнюю недопустимую границу 481 именно по длительности
        service.cancelOrder(minOrder.getId());
        assertThrows(IllegalArgumentException.class, () -> service.createOrder(customer, car, "BVA 481", 481));

        assertEquals(1, service.getOccupiedWorkstations());
    }

    /** Моделирование сбоя 1 (индивидуальное задание): отказ службы уведомлений не портит основную запись. */
    @Test
    void notificationFailureIsLoggedAndMeteredWithoutCorruptingOrder() {
        RepairService failingNotifyService = new RepairService(
                new InMemoryRepairRepository(),
                registry,
                devConfig,
                new FailingNotificationService());

        RepairOrder order = failingNotifyService.createOrder(customer, car, "Замена фильтров", 45);

        assertEquals(OrderStatus.OPEN, order.getOrderStatus());
        assertEquals(45, order.getSlotDurationMinutes());
        assertEquals(1, failingNotifyService.getAllOrders().size());
        assertEquals(1, failingNotifyService.getOccupiedWorkstations());
        assertEquals(1.0, registry.get("autoservice.orders").tag("result", "success").counter().count());
        assertEquals(0.0, registry.get("autoservice.orders").tag("result", "error").counter().count());
        assertEquals(1.0, registry.get("autoservice.notifications.error").counter().count());
        assertTrue(hasLog(Level.ERROR, "Notification failed for order #1"));
    }

    /** Моделирование сбоя 2: ошибка конфигурации фиксируется и не маскируется. */
    @Test
    void invalidConfigurationFailureIsDetected() {
        Properties broken = new Properties();
        broken.setProperty(ApplicationConfig.KEY_ENVIRONMENT, "dev");
        broken.setProperty(ApplicationConfig.KEY_AVAILABLE_WORKSTATIONS, "0");
        broken.setProperty(ApplicationConfig.KEY_SLOT_DURATION_MINUTES, "30");

        assertThrows(ConfigurationException.class, () -> ApplicationConfig.loadFromProperties(broken, null));
    }

    /** Восстановление после ошибки: после сбоев сервис продолжает корректно обрабатывать новые заказы. */
    @Test
    void serviceRecoversAndContinuesWorkingAfterErrors() {
        RepairService failingNotifyService = new RepairService(
                new InMemoryRepairRepository(),
                registry,
                devConfig,
                new FailingNotificationService());

        // 1. Успешная операция (даже при отказе уведомлений)
        RepairOrder first = failingNotifyService.createOrder(customer, car, "Первичная диагностика", 30);
        assertEquals(OrderStatus.OPEN, first.getOrderStatus());

        // 2. Моделируем ошибку входных данных
        assertThrows(IllegalArgumentException.class,
                () -> failingNotifyService.createOrder(customer, car, "Ошибочный слот", -5));

        // 3. Повторная корректная операция завершается успешно
        RepairOrder second = failingNotifyService.createOrder(customer, car, "Регулировка фар", 60);
        assertEquals(OrderStatus.OPEN, second.getOrderStatus());
        assertEquals(60, second.getSlotDurationMinutes());
        assertEquals(2, failingNotifyService.getOccupiedWorkstations());
        assertEquals(2.0, registry.get("autoservice.orders").tag("result", "success").counter().count());
        assertEquals(1.0, registry.get("autoservice.orders").tag("result", "error").counter().count());
        assertEquals(2.0, registry.get("autoservice.notifications.error").counter().count());
    }

    private boolean hasLog(Level level, String fragment) {
        return appender.list.stream()
                .anyMatch(event -> event.getLevel() == level && event.getFormattedMessage().contains(fragment));
    }
}
