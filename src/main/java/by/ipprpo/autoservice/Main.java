package by.ipprpo.autoservice;

import by.ipprpo.autoservice.config.ApplicationConfig;
import by.ipprpo.autoservice.config.ConfigurationException;
import by.ipprpo.autoservice.model.Car;
import by.ipprpo.autoservice.model.Customer;
import by.ipprpo.autoservice.model.OrderStatus;
import by.ipprpo.autoservice.model.RepairOrder;
import by.ipprpo.autoservice.monitoring.MonitoringServer;
import by.ipprpo.autoservice.repository.InMemoryRepairRepository;
import by.ipprpo.autoservice.repository.RepairRepository;
import by.ipprpo.autoservice.service.RepairService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Слой Application. Единственное место, где загружается конфигурация,
 * создаются конкретные объекты и связываются между собой (Constructor Injection).
 */
public class Main {

    public static final String APP_VERSION = "1.0-lab8";

    private static final Logger LOGGER = LoggerFactory.getLogger(Main.class);

    public static void main(String[] args) throws IOException {
        if (args.length == 1 && "--monitoring".equals(args[0])) {
            MonitoringServer.start();
            return;
        }

        ApplicationConfig config;
        try {
            config = ApplicationConfig.load();
        } catch (ConfigurationException e) {
            LOGGER.error("Startup aborted due to invalid configuration: {}", e.getMessage());
            System.exit(1);
            return;
        }

        if (args.length == 1 && "--check-config".equals(args[0])) {
            LOGGER.info("Configuration check PASSED [version={}, env={}, workstations={}, slotDurationMinutes={}m, "
                            + "loggingLevel={}, statusAccessKeyConfigured={}]",
                    APP_VERSION,
                    config.getEnvironment(),
                    config.getAvailableWorkstations(),
                    config.getSlotDurationMinutes(),
                    config.getLoggingLevel(),
                    config.hasStatusChangeSecret());
            return;
        }

        if (args.length == 1 && "--smoke-test".equals(args[0])) {
            try {
                runSmokeTest(config, resolveSuppliedKey());
            } catch (RuntimeException e) {
                LOGGER.error("SMOKE TEST FAILED: {}", e.getMessage());
                System.exit(1);
            }
            return;
        }

        runConfiguredDemo(config, resolveSuppliedKey());
    }

    /**
     * Дымовой тест развернутого приложения (ЛР №8, вариант 4):
     * проверяет загрузку окружения, заполнение всех рабочих постов,
     * длительность слота, отказ при отсутствии свободных постов и работу секретного ключа.
     */
    public static void runSmokeTest(ApplicationConfig config, String suppliedKey) {
        LOGGER.info("=== SMOKE TEST START [version={}, env={}, app={}] ===",
                APP_VERSION, config.getEnvironment(), config.getAppName());

        RepairService service = new RepairService(new InMemoryRepairRepository(), config);
        int expectedWorkstations = config.getAvailableWorkstations();
        int expectedSlot = config.getSlotDurationMinutes();

        List<RepairOrder> createdOrders = new ArrayList<>();
        for (int i = 1; i <= expectedWorkstations; i++) {
            Customer customer = new Customer(i, "Клиент " + i, "+7-900-000-00-0" + i);
            Car car = new Car(i, "A10" + i + "BV", "Toyota", "Camry", customer);
            RepairOrder order = service.createOrder(customer, car, "Smoke test service #" + i);
            if (order.getSlotDurationMinutes() != expectedSlot) {
                throw new IllegalStateException("Expected slotDurationMinutes=" + expectedSlot
                        + ", got " + order.getSlotDurationMinutes());
            }
            createdOrders.add(order);
        }

        if (service.getOccupiedWorkstations() != expectedWorkstations) {
            throw new IllegalStateException("Expected occupiedWorkstations=" + expectedWorkstations
                    + ", got " + service.getOccupiedWorkstations());
        }

        int expectedTotalMinutes = expectedWorkstations * expectedSlot;
        if (service.calculateTotalScheduledMinutes() != expectedTotalMinutes) {
            throw new IllegalStateException("Expected totalScheduledMinutes=" + expectedTotalMinutes
                    + ", got " + service.calculateTotalScheduledMinutes());
        }

        Customer extraCustomer = new Customer(expectedWorkstations + 1, "Лишний клиент", "+7-900-999-99-99");
        Car extraCar = new Car(expectedWorkstations + 1, "E999EE", "Honda", "Civic", extraCustomer);
        boolean capacityEnforced = false;
        try {
            service.createOrder(extraCustomer, extraCar, "Overflow order");
        } catch (IllegalStateException e) {
            capacityEnforced = true;
            LOGGER.info("Smoke check: workstation limit enforced ({})", e.getMessage());
        }
        if (!capacityEnforced) {
            throw new IllegalStateException("Workstation capacity limit was not enforced");
        }

        if (suppliedKey != null) {
            RepairOrder firstOrder = createdOrders.get(0);
            boolean wrongKeyRejected = false;
            try {
                service.changeOrderStatusWithKey(firstOrder.getId(), OrderStatus.CANCELLED, "wrong-key");
            } catch (SecurityException e) {
                wrongKeyRejected = true;
            }
            if (!wrongKeyRejected) {
                throw new IllegalStateException("Invalid status access key was not rejected");
            }

            service.changeOrderStatusWithKey(firstOrder.getId(), OrderStatus.CANCELLED, suppliedKey);
            if (service.getOrder(firstOrder.getId()).getOrderStatus() != OrderStatus.CANCELLED) {
                throw new IllegalStateException("Authorized status change did not update order status");
            }
            RepairOrder replacement = service.createOrder(extraCustomer, extraCar, "Post-cancel booking");
            if (replacement.getSlotDurationMinutes() != expectedSlot) {
                throw new IllegalStateException("Replacement order received unexpected slot duration");
            }
        }

        LOGGER.info("SMOKE TEST PASSED [version={}, env={}, workstations={}/{}, slotDurationMinutes={}m, "
                        + "totalScheduledMinutes={}m]",
                APP_VERSION,
                config.getEnvironment(),
                service.getOccupiedWorkstations(),
                service.getAvailableWorkstations(),
                service.getSlotDurationMinutes(),
                service.calculateTotalScheduledMinutes());
    }

    private static void runConfiguredDemo(ApplicationConfig config, String suppliedKey) {
        LOGGER.info("=== Autoservice startup [version={}, env={}, app={}] ===",
                APP_VERSION, config.getEnvironment(), config.getAppName());
        LOGGER.info("Active limits: availableWorkstations={}, slotDurationMinutes={} min, loggingLevel={}",
                config.getAvailableWorkstations(), config.getSlotDurationMinutes(), config.getLoggingLevel());

        RepairRepository repository = new InMemoryRepairRepository();
        RepairService service = new RepairService(repository, config);

        int workstations = config.getAvailableWorkstations();
        List<RepairOrder> createdOrders = new ArrayList<>();

        LOGGER.info("=== Scenario 1: fill all {} available workstations ===", workstations);
        for (int i = 1; i <= workstations; i++) {
            Customer customer = new Customer(i, "Клиент " + i, "+7-900-000-00-0" + i);
            Car car = new Car(i, "A10" + i + "BV", "Toyota", "Camry", customer);
            RepairOrder order = service.createOrder(customer, car, "Planned maintenance #" + i);
            createdOrders.add(order);
        }
        LOGGER.info("Workstations occupied: {}/{}, total scheduled slot load: {} min",
                service.getOccupiedWorkstations(),
                service.getAvailableWorkstations(),
                service.calculateTotalScheduledMinutes());

        LOGGER.info("=== Scenario 2: attempt to exceed workstation capacity ===");
        Customer extraCustomer = new Customer(workstations + 1, "Лишний клиент", "+7-900-999-99-99");
        Car extraCar = new Car(workstations + 1, "E999EE", "Honda", "Civic", extraCustomer);
        try {
            service.createOrder(extraCustomer, extraCar, "Urgent diagnostics");
        } catch (IllegalStateException e) {
            LOGGER.info("Capacity limit enforced as expected: {}", e.getMessage());
        }

        LOGGER.info("=== Scenario 3: secret-protected order status change ===");
        RepairOrder firstOrder = createdOrders.get(0);
        try {
            service.changeOrderStatusWithKey(firstOrder.getId(), OrderStatus.CANCELLED, "wrong-key");
        } catch (SecurityException | IllegalStateException e) {
            LOGGER.info("Unauthorized status change rejected as expected: {}", e.getMessage());
        }

        if (suppliedKey != null) {
            service.changeOrderStatusWithKey(firstOrder.getId(), OrderStatus.CANCELLED, suppliedKey);
            LOGGER.info("Workstation freed after authorized status change (occupied={}/{})",
                    service.getOccupiedWorkstations(), service.getAvailableWorkstations());
            RepairOrder replacement = service.createOrder(extraCustomer, extraCar, "Urgent diagnostics");
            LOGGER.info("Replacement order #{} scheduled with slot {} min",
                    replacement.getId(), replacement.getSlotDurationMinutes());
        } else {
            LOGGER.warn("No status access key provided via {} or -D{}; skipping authorized status change demo",
                    ApplicationConfig.ENV_STATUS_SECRET, ApplicationConfig.PROP_STATUS_SECRET);
        }
    }

    private static String resolveSuppliedKey() {
        String propKey = System.getProperty(ApplicationConfig.PROP_STATUS_SECRET);
        if (propKey != null && !propKey.trim().isEmpty()) {
            return propKey;
        }
        String envKey = System.getenv(ApplicationConfig.ENV_STATUS_SECRET);
        if (envKey != null && !envKey.trim().isEmpty()) {
            return envKey;
        }
        return null;
    }
}
