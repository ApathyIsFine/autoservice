package by.ipprpo.autoservice.monitoring;

import by.ipprpo.autoservice.config.ApplicationConfig;
import by.ipprpo.autoservice.model.Car;
import by.ipprpo.autoservice.model.Customer;
import by.ipprpo.autoservice.model.RepairOrder;
import by.ipprpo.autoservice.model.RepairStatus;
import by.ipprpo.autoservice.notification.FailingNotificationService;
import by.ipprpo.autoservice.repository.InMemoryRepairRepository;
import by.ipprpo.autoservice.service.RepairService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/** Локальный HTTP-сервер метрик и сценариев моделирования сбоев для ЛР №6 и ЛР №9. */
public final class MonitoringServer {

    private static final Logger LOGGER = LoggerFactory.getLogger(MonitoringServer.class);
    private static final String HOST = "127.0.0.1";
    private static final int PORT = 8081;
    private static final String TEXT = "text/plain; charset=utf-8";
    private static final String METRICS_TEXT = "text/plain; version=0.0.4; charset=utf-8";

    private MonitoringServer() {
    }

    public static void start() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(HOST, PORT), 0);
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        ApplicationConfig devLimits = new ApplicationConfig("dev", "Autoservice-Monitoring", 2, 30, "INFO", null);
        RepairService service = new RepairService(new InMemoryRepairRepository(), registry, devLimits);
        RepairService failingNotifyService = new RepairService(
                new InMemoryRepairRepository(), registry, devLimits, new FailingNotificationService());

        Customer owner = new Customer(1, "Иван Петров", "+7-900-111-22-33");
        Customer stranger = new Customer(2, "Анна Сидорова", "+7-900-444-55-66");
        Car car = new Car(1, "A123BV", "Toyota", "Camry", owner);

        server.createContext("/metrics", exchange -> {
            try (exchange) {
                if (accepts(exchange, "GET")) {
                    respond(exchange, 200, METRICS_TEXT, registry.scrape());
                }
            }
        });
        server.createContext("/demo/success", exchange -> {
            try (exchange) {
                if (accepts(exchange, "POST")) {
                    RepairOrder order = service.createOrder(owner, car, "Brake pads replacement");
                    service.changeRepairStatus(order.getId(), RepairStatus.IN_PROGRESS);
                    service.changeRepairStatus(order.getId(), RepairStatus.DONE);
                    service.completeOrder(order.getId());
                    respond(exchange, 200, TEXT, "Order #" + order.getId() + " completed\n");
                }
            }
        });
        server.createContext("/demo/error", exchange -> {
            try (exchange) {
                if (accepts(exchange, "POST")) {
                    try {
                        service.createOrder(stranger, car, "Repair of somebody else's car");
                        respond(exchange, 500, TEXT, "Expected order creation to fail\n");
                    } catch (IllegalArgumentException e) {
                        respond(exchange, 400, TEXT, e.getMessage() + "\n");
                    }
                }
            }
        });
        server.createContext("/demo/invalid-duration", exchange -> {
            try (exchange) {
                if (accepts(exchange, "POST")) {
                    try {
                        service.createOrder(owner, car, "Diagnostics", -30);
                        respond(exchange, 500, TEXT, "Expected invalid duration to fail\n");
                    } catch (IllegalArgumentException e) {
                        respond(exchange, 400, TEXT, e.getMessage() + "\n");
                    }
                }
            }
        });
        server.createContext("/demo/capacity-exceeded", exchange -> {
            try (exchange) {
                if (accepts(exchange, "POST")) {
                    RepairService limited = new RepairService(new InMemoryRepairRepository(), registry, devLimits);
                    limited.createOrder(owner, car, "Slot 1");
                    limited.createOrder(owner, car, "Slot 2");
                    try {
                        limited.createOrder(owner, car, "Slot 3 overflow");
                        respond(exchange, 500, TEXT, "Expected capacity overflow to fail\n");
                    } catch (IllegalStateException e) {
                        respond(exchange, 409, TEXT, e.getMessage() + "\n");
                    }
                }
            }
        });
        server.createContext("/demo/notification-failure", exchange -> {
            try (exchange) {
                if (accepts(exchange, "POST")) {
                    RepairOrder order = failingNotifyService.createOrder(owner, car, "Oil change");
                    failingNotifyService.cancelOrder(order.getId());
                    respond(exchange, 200, TEXT,
                            "Order #" + order.getId() + " saved despite notification failure\n");
                }
            }
        });

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(1);
            registry.close();
        }));
        server.start();
        LOGGER.info("Metrics endpoint: http://{}:{}/metrics", HOST, PORT);
    }

    private static boolean accepts(HttpExchange exchange, String method) throws IOException {
        if (!exchange.getHttpContext().getPath().equals(exchange.getRequestURI().getPath())) {
            respond(exchange, 404, TEXT, "Not found\n");
            return false;
        }
        if (!method.equals(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Allow", method);
            respond(exchange, 405, TEXT, "Method not allowed\n");
            return false;
        }
        return true;
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
