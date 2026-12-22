package by.ipprpo.autoservice.service;

import by.ipprpo.autoservice.config.ApplicationConfig;
import by.ipprpo.autoservice.model.Car;
import by.ipprpo.autoservice.model.Customer;
import by.ipprpo.autoservice.model.OrderStatus;
import by.ipprpo.autoservice.model.RepairOrder;
import by.ipprpo.autoservice.model.RepairStatus;
import by.ipprpo.autoservice.notification.LoggingNotificationService;
import by.ipprpo.autoservice.notification.NotificationService;
import by.ipprpo.autoservice.repository.RepairRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.function.Supplier;

/**
 * Бизнес-логика автосервиса.
 * Зависимость от хранилища передаётся снаружи через конструктор (Constructor Injection).
 */
public class RepairService {

    private static final Logger LOGGER = LoggerFactory.getLogger(RepairService.class);

    private final RepairRepository repository;
    private final ApplicationConfig config;
    private final NotificationService notificationService;
    private final Counter operations;
    private final Counter successfulOperations;
    private final Counter failedOperations;
    private final Counter createdOrders;
    private final Counter rejectedOrders;
    private final Counter notificationFailures;

    public RepairService(RepairRepository repository) {
        this(repository, new SimpleMeterRegistry(), ApplicationConfig.defaultConfig(),
                new LoggingNotificationService());
    }

    public RepairService(RepairRepository repository, ApplicationConfig config) {
        this(repository, new SimpleMeterRegistry(), config, new LoggingNotificationService());
    }

    public RepairService(RepairRepository repository, MeterRegistry registry) {
        this(repository, registry, ApplicationConfig.defaultConfig(), new LoggingNotificationService());
    }

    public RepairService(RepairRepository repository, MeterRegistry registry, ApplicationConfig config) {
        this(repository, registry, config, new LoggingNotificationService());
    }

    public RepairService(
            RepairRepository repository,
            MeterRegistry registry,
            ApplicationConfig config,
            NotificationService notificationService) {
        if (repository == null) {
            throw new IllegalArgumentException("Хранилище не задано");
        }
        if (config == null) {
            throw new IllegalArgumentException("Конфигурация не задана");
        }
        if (notificationService == null) {
            throw new IllegalArgumentException("Служба уведомлений не задана");
        }
        this.repository = repository;
        this.config = config;
        this.notificationService = notificationService;
        operations = registry.counter("autoservice.operations");
        successfulOperations = registry.counter("autoservice.operations.success");
        failedOperations = registry.counter("autoservice.operations.error");
        createdOrders = registry.counter("autoservice.orders", "result", "success");
        rejectedOrders = registry.counter("autoservice.orders", "result", "error");
        notificationFailures = registry.counter("autoservice.notifications.error");
    }

    /**
     * Основная операция: принять автомобиль и оформить новый заказ-наряд
     * со стандартной продолжительностью слота из конфигурации.
     */
    public RepairOrder createOrder(Customer customer, Car car, String description) {
        return createOrder(customer, car, description, config.getSlotDurationMinutes());
    }

    /**
     * Расширенная операция (ЛР №9, вариант 4): оформление заказа с явной проверкой
     * продолжительности обслуживания, наличия свободных постов и безопасным уведомлением клиента.
     */
    public RepairOrder createOrder(Customer customer, Car car, String description, int durationMinutes) {
        return recordOperation(
                () -> saveNewOrder(customer, car, description, durationMinutes),
                createdOrders,
                rejectedOrders);
    }

    private RepairOrder saveNewOrder(Customer customer, Car car, String description, int durationMinutes) {
        LOGGER.info("Order creation requested: customerId={}, carId={}",
                customer == null ? null : customer.getId(), car == null ? null : car.getId());
        if (customer == null || car == null) {
            LOGGER.error("Order creation failed: customer and car are required");
            throw new IllegalArgumentException("Клиент и автомобиль обязательны");
        }
        if (description == null || description.trim().isEmpty()) {
            LOGGER.error("Order creation failed: service description is empty");
            throw new IllegalArgumentException("Описание работ обязательно");
        }
        if (durationMinutes < ApplicationConfig.MIN_SLOT_DURATION_MINUTES
                || durationMinutes > ApplicationConfig.MAX_SLOT_DURATION_MINUTES) {
            LOGGER.error("Order creation failed: invalid service duration {} min (allowed: {}..{})",
                    durationMinutes,
                    ApplicationConfig.MIN_SLOT_DURATION_MINUTES,
                    ApplicationConfig.MAX_SLOT_DURATION_MINUTES);
            throw new IllegalArgumentException("Недопустимая продолжительность обслуживания: "
                    + durationMinutes + " мин (допустимо: "
                    + ApplicationConfig.MIN_SLOT_DURATION_MINUTES + ".."
                    + ApplicationConfig.MAX_SLOT_DURATION_MINUTES + ")");
        }
        if (car.getOwner() != customer) {
            LOGGER.error("Order creation failed: car {} does not belong to customer {}",
                    car.getId(), customer.getId());
            throw new IllegalArgumentException("Автомобиль не принадлежит этому клиенту");
        }
        long activeOrders = countActiveOrders();
        if (activeOrders >= config.getAvailableWorkstations()) {
            LOGGER.error("Order creation failed: no free workstations available (occupied={}/{})",
                    activeOrders, config.getAvailableWorkstations());
            throw new IllegalStateException("Нет свободных рабочих постов: занято "
                    + activeOrders + " из " + config.getAvailableWorkstations());
        }
        warnIfCarHasOpenOrder(car);
        RepairOrder order = new RepairOrder(
                repository.nextId(), customer, car, description.trim(), durationMinutes);
        repository.save(order);
        LOGGER.info("Order #{} created: carId={}, customerId={}, slotDurationMinutes={}, occupiedWorkstations={}/{}",
                order.getId(), car.getId(), customer.getId(), order.getSlotDurationMinutes(),
                activeOrders + 1, config.getAvailableWorkstations());
        notifyCustomerSafe(order);
        return order;
    }

    /**
     * Отказ дополнительной службы уведомлений не должен портить или отменять сохранённый заказ:
     * сбой фиксируется в журнале и в отдельной метрике надёжности.
     */
    private void notifyCustomerSafe(RepairOrder order) {
        try {
            notificationService.sendNotification(
                    "Order #" + order.getId() + " created for car " + order.getCar().getPlateNumber());
        } catch (RuntimeException e) {
            notificationFailures.increment();
            LOGGER.error("Notification failed for order #{}: {}. Order remains saved.",
                    order.getId(), e.getMessage());
        }
    }

    private long countActiveOrders() {
        return repository.findAll().stream()
                .filter(existing -> existing.getOrderStatus() == OrderStatus.OPEN)
                .count();
    }

    /** WARN: заказ всё равно создаётся, но у автомобиля уже есть незавершённый заказ. */
    private void warnIfCarHasOpenOrder(Car car) {
        for (RepairOrder existing : repository.findAll()) {
            if (existing.getCar().getId() == car.getId() && existing.getOrderStatus() == OrderStatus.OPEN) {
                LOGGER.warn("Car {} already has an open order #{}", car.getId(), existing.getId());
            }
        }
    }

    /** Индивидуальное задание, часть 1: изменение статуса ремонта. */
    public RepairOrder changeRepairStatus(int orderId, RepairStatus newStatus) {
        return recordOperation(() -> updateRepairStatus(orderId, newStatus), null, null);
    }

    private RepairOrder updateRepairStatus(int orderId, RepairStatus newStatus) {
        RepairOrder order = getOrder(orderId);
        if (order.getOrderStatus() != OrderStatus.OPEN) {
            LOGGER.warn("Order #{} is {}: repair status cannot be changed", orderId, order.getOrderStatus());
            throw new IllegalStateException("Заказ уже не открыт ("
                    + order.getOrderStatus() + "), статус ремонта менять нельзя");
        }
        if (!order.getRepairStatus().canMoveTo(newStatus)) {
            LOGGER.warn("Order #{}: invalid repair status change {} -> {}",
                    orderId, order.getRepairStatus(), newStatus);
            throw new IllegalStateException("Недопустимый переход статуса ремонта: "
                    + order.getRepairStatus() + " -> " + newStatus);
        }
        order.setRepairStatus(newStatus);
        repository.save(order);
        LOGGER.info("Order #{}: repair status changed to {}", orderId, newStatus);
        return order;
    }

    /** Индивидуальное задание, часть 2: завершение заказа запрещено, пока ремонт не выполнен. */
    public RepairOrder completeOrder(int orderId) {
        return recordOperation(() -> closeOrder(orderId), null, null);
    }

    private RepairOrder closeOrder(int orderId) {
        RepairOrder order = getOrder(orderId);
        if (order.getOrderStatus() != OrderStatus.OPEN) {
            LOGGER.warn("Order #{} is {}: it cannot be completed", orderId, order.getOrderStatus());
            throw new IllegalStateException("Заказ уже не открыт (" + order.getOrderStatus() + ")");
        }
        if (order.getRepairStatus() != RepairStatus.DONE) {
            LOGGER.warn("Order #{} cannot be completed: repair is not done ({})",
                    orderId, order.getRepairStatus());
            throw new IllegalStateException(
                    "Нельзя завершить заказ: ремонт ещё не выполнен (" + order.getRepairStatus() + ")");
        }
        order.setOrderStatus(OrderStatus.CLOSED);
        repository.save(order);
        LOGGER.info("Order #{} completed", orderId);
        return order;
    }

    /**
     * Индивидуальное задание ЛР №4 (вариант 4): новый сценарий обработки заказа — отмена.
     * Отменить можно только открытый заказ, по которому ремонт ещё не начат (статус WAITING).
     * Если ремонт уже идёт или выполнен, заказ отменить нельзя.
     */
    public RepairOrder cancelOrder(int orderId) {
        return recordOperation(() -> cancelOpenOrder(orderId), null, null);
    }

    private RepairOrder cancelOpenOrder(int orderId) {
        RepairOrder order = getOrder(orderId);
        if (order.getOrderStatus() != OrderStatus.OPEN) {
            LOGGER.warn("Order #{} is {}: it cannot be cancelled", orderId, order.getOrderStatus());
            throw new IllegalStateException("Заказ уже не открыт (" + order.getOrderStatus() + ")");
        }
        if (order.getRepairStatus() != RepairStatus.WAITING) {
            LOGGER.warn("Order #{} cannot be cancelled: repair already started ({})",
                    orderId, order.getRepairStatus());
            throw new IllegalStateException(
                    "Нельзя отменить заказ: ремонт уже начат (" + order.getRepairStatus() + ")");
        }
        order.setOrderStatus(OrderStatus.CANCELLED);
        repository.save(order);
        LOGGER.info("Order #{} cancelled", orderId);
        return order;
    }

    /**
     * Индивидуальное задание ЛР №7 (вариант 4):
     * административное изменение статуса заказа с проверкой тестового ключа доступа (секрета).
     */
    public RepairOrder changeOrderStatusWithKey(int orderId, OrderStatus newStatus, String accessKey) {
        return recordOperation(() -> updateOrderStatusAuthorized(orderId, newStatus, accessKey), null, null);
    }

    private RepairOrder updateOrderStatusAuthorized(int orderId, OrderStatus newStatus, String accessKey) {
        if (newStatus == null) {
            LOGGER.error("Order #{} status change failed: target status is null", orderId);
            throw new IllegalArgumentException("Новый статус заказа не задан");
        }
        if (!config.hasStatusChangeSecret()) {
            LOGGER.error("Order #{} status change denied: status access key is not configured", orderId);
            throw new IllegalStateException("Ключ доступа к изменению статуса заказа не настроен");
        }
        if (!config.matchesStatusChangeSecret(accessKey)) {
            LOGGER.error("Order #{} status change denied: invalid access key", orderId);
            throw new SecurityException("Неверный ключ доступа к изменению статуса заказа");
        }
        RepairOrder order = getOrder(orderId);
        OrderStatus previousStatus = order.getOrderStatus();
        order.setOrderStatus(newStatus);
        repository.save(order);
        LOGGER.info("Order #{}: order status changed {} -> {} via authorized access key",
                orderId, previousStatus, newStatus);
        return order;
    }

    public long getOccupiedWorkstations() {
        return countActiveOrders();
    }

    public int getAvailableWorkstations() {
        return config.getAvailableWorkstations();
    }

    public int getSlotDurationMinutes() {
        return config.getSlotDurationMinutes();
    }

    public int calculateTotalScheduledMinutes() {
        return (int) countActiveOrders() * config.getSlotDurationMinutes();
    }

    public RepairOrder getOrder(int orderId) {
        return repository.findById(orderId).orElseThrow(() -> {
            LOGGER.error("Order #{} not found", orderId);
            return new IllegalArgumentException("Заказ не найден: " + orderId);
        });
    }

    public List<RepairOrder> getAllOrders() {
        return repository.findAll();
    }

    private RepairOrder recordOperation(Supplier<RepairOrder> operation, Counter onSuccess, Counter onError) {
        RepairOrder order;
        try {
            order = operation.get();
        } catch (RuntimeException e) {
            failedOperations.increment();
            if (onError != null) {
                onError.increment();
            }
            throw e;
        } finally {
            operations.increment();
        }
        successfulOperations.increment();
        if (onSuccess != null) {
            onSuccess.increment();
        }
        return order;
    }
}
