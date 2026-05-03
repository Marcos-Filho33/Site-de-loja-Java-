import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

public class App {
    private static final int PORT = 9090;

    private static final Path STATIC_DIR = Path.of("src", "static");

    public static void main(String[] args) throws IOException {
        StoreRepository repository = new StoreRepository();
        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.createContext("/", new AppHandler(repository));
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();

        System.out.println("Loja Java rodando em http://localhost:" + PORT);
    }

    private static final class AppHandler implements HttpHandler {
        private final StoreRepository repository;

        private AppHandler(StoreRepository repository) {
            this.repository = repository;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                addCorsHeaders(exchange.getResponseHeaders());
                if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(204, -1);
                    return;
                }

                String path = exchange.getRequestURI().getPath();
                if (path.startsWith("/api/")) {
                    handleApi(exchange, path);
                    return;
                }

                serveStatic(exchange, path);
            } catch (BadRequestException ex) {
                sendJson(exchange, ex.statusCode(), Json.stringify(Map.of("error", ex.getMessage())));
            } catch (Exception ex) {
                ex.printStackTrace();
                sendJson(exchange, 500, Json.stringify(Map.of("error", "Erro interno no servidor.")));
            } finally {
                exchange.close();
            }
        }

        private void handleApi(HttpExchange exchange, String path) throws IOException {
            String method = exchange.getRequestMethod();
            if ("/api/products".equals(path) && "GET".equalsIgnoreCase(method)) {
                sendJson(exchange, 200, Json.stringify(repository.listProductsPayload()));
                return;
            }

            if ("/api/products".equals(path) && "POST".equalsIgnoreCase(method)) {
                User admin = requireUser(exchange);
                requireAdmin(admin);
                Map<String, String> body = Json.parseObject(readBody(exchange));
                Product product = repository.addProduct(body);
                sendJson(exchange, 201, Json.stringify(repository.toProductPayload(product)));
                return;
            }

            if (path.startsWith("/api/products/") && "PUT".equalsIgnoreCase(method)) {
                User admin = requireUser(exchange);
                requireAdmin(admin);
                String productId = path.substring("/api/products/".length());
                Map<String, String> body = Json.parseObject(readBody(exchange));
                Product product = repository.updateProduct(productId, body);
                sendJson(exchange, 200, Json.stringify(repository.toProductPayload(product)));
                return;
            }

            if ("/api/login".equals(path) && "POST".equalsIgnoreCase(method)) {
                Map<String, String> body = Json.parseObject(readBody(exchange));
                Session session = repository.login(body.get("email"), body.get("password"));
                sendJson(exchange, 200, Json.stringify(repository.toSessionPayload(session)));
                return;
            }

            if ("/api/register".equals(path) && "POST".equalsIgnoreCase(method)) {
                Map<String, String> body = Json.parseObject(readBody(exchange));
                Session session = repository.register(body);
                sendJson(exchange, 201, Json.stringify(repository.toSessionPayload(session)));
                return;
            }

            if ("/api/me".equals(path) && "GET".equalsIgnoreCase(method)) {
                User user = requireUser(exchange);
                sendJson(exchange, 200, Json.stringify(repository.toUserPayload(user)));
                return;
            }

            if ("/api/account/password".equals(path) && "POST".equalsIgnoreCase(method)) {
                User user = requireUser(exchange);
                Map<String, String> body = Json.parseObject(readBody(exchange));
                repository.changePassword(user.id(), body.get("currentPassword"), body.get("newPassword"));
                sendJson(exchange, 200, Json.stringify(Map.of("message", "Senha atualizada com sucesso.")));
                return;
            }

            if ("/api/orders".equals(path) && "POST".equalsIgnoreCase(method)) {
                User user = requireUser(exchange);
                Map<String, String> body = Json.parseObject(readBody(exchange));
                Order order = repository.createOrder(user.id(), body.get("productIds"));
                sendJson(exchange, 201, Json.stringify(repository.toOrderPayload(order)));
                return;
            }

            throw new BadRequestException(404, "Rota não encontrada.");
        }

        private User requireUser(HttpExchange exchange) {
            String authHeader = exchange.getRequestHeaders().getFirst("Authorization");
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                throw new BadRequestException(401, "Faça login para continuar.");
            }

            String token = authHeader.substring("Bearer ".length()).trim();
            return repository.findUserByToken(token)
                    .orElseThrow(() -> new BadRequestException(401, "Sessão inválida."));
        }

        private void requireAdmin(User user) {
            if (!user.admin()) {
                throw new BadRequestException(403, "Apenas administradores podem alterar produtos.");
            }
        }

        private void serveStatic(HttpExchange exchange, String requestPath) throws IOException {
            String normalizedPath = "/".equals(requestPath) ? "/index.html" : requestPath;
            Path file = STATIC_DIR.resolve(normalizedPath.substring(1)).normalize();
            if (!file.startsWith(STATIC_DIR) || !Files.exists(file) || Files.isDirectory(file)) {
                sendText(exchange, 404, "Arquivo não encontrado.", "text/plain; charset=UTF-8");
                return;
            }

            String contentType = detectContentType(file);
            byte[] content = Files.readAllBytes(file);
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.sendResponseHeaders(200, content.length);
            try (OutputStream outputStream = exchange.getResponseBody()) {
                outputStream.write(content);
            }
        }

        private String detectContentType(Path file) {
            String filename = file.getFileName().toString();
            if (filename.endsWith(".html")) {
                return "text/html; charset=UTF-8";
            }
            if (filename.endsWith(".css")) {
                return "text/css; charset=UTF-8";
            }
            if (filename.endsWith(".js")) {
                return "application/javascript; charset=UTF-8";
            }
            return "application/octet-stream";
        }
    }

    private static final class StoreRepository {
        private final Map<String, Product> products = new ConcurrentHashMap<>();
        private final Map<String, User> users = new ConcurrentHashMap<>();
        private final Map<String, Session> sessions = new ConcurrentHashMap<>();
        private final List<Order> orders = new ArrayList<>();

        private StoreRepository() {
            User admin = new User(
                    UUID.randomUUID().toString(),
                    "Administrador",
                    "admin@lojajava.com",
                    hash("admin123"),
                    true
            );
            users.put(admin.id(), admin);

            addSeedProduct("Teclado Mecânico Aurora", "Conforto e resposta rápida para estudo e jogos.", 249.90, "Periféricos", 12);
            addSeedProduct("Mouse Pixel Pro", "Mouse leve com sensor preciso e acabamento fosco.", 139.90, "Periféricos", 20);
            addSeedProduct("Headset Orbit", "Som imersivo com microfone removível.", 319.90, "Áudio", 8);
            addSeedProduct("Monitor Horizon 24", "Tela Full HD com cores vibrantes para o dia a dia.", 899.90, "Monitores", 5);
        }

        private void addSeedProduct(String name, String description, double price, String category, int stock) {
            Product product = new Product(UUID.randomUUID().toString(), name, description, price, category, stock);
            products.put(product.id(), product);
        }

        private List<Map<String, Object>> listProductsPayload() {
            return products.values().stream()
                    .sorted(Comparator.comparing(Product::name))
                    .map(this::toProductPayload)
                    .toList();
        }

        private Map<String, Object> toProductPayload(Product product) {
            return Map.of(
                    "id", product.id(),
                    "name", product.name(),
                    "description", product.description(),
                    "price", product.price(),
                    "category", product.category(),
                    "stock", product.stock()
            );
        }

        private Map<String, Object> toUserPayload(User user) {
            return Map.of(
                    "id", user.id(),
                    "name", user.name(),
                    "email", user.email(),
                    "admin", user.admin()
            );
        }

        private Map<String, Object> toSessionPayload(Session session) {
            User user = users.get(session.userId());
            return Map.of(
                    "token", session.token(),
                    "user", toUserPayload(user)
            );
        }

        private Map<String, Object> toOrderPayload(Order order) {
            return Map.of(
                    "id", order.id(),
                    "createdAt", order.createdAt(),
                    "total", order.total(),
                    "items", order.items().stream().map(this::toProductPayload).toList()
            );
        }

        private Session login(String email, String password) {
            requireText(email, "Informe o e-mail.");
            requireText(password, "Informe a senha.");

            User user = users.values().stream()
                    .filter(candidate -> candidate.email().equalsIgnoreCase(email.trim()))
                    .findFirst()
                    .orElseThrow(() -> new BadRequestException(401, "Usuário ou senha inválidos."));

            if (!Objects.equals(user.passwordHash(), hash(password))) {
                throw new BadRequestException(401, "Usuário ou senha inválidos.");
            }

            Session session = new Session(UUID.randomUUID().toString(), user.id());
            sessions.put(session.token(), session);
            return session;
        }

        private Session register(Map<String, String> body) {
            String name = requireText(body.get("name"), "Informe seu nome.");
            String email = requireText(body.get("email"), "Informe seu e-mail.");
            String password = requireText(body.get("password"), "Informe sua senha.");

            if (password.length() < 6) {
                throw new BadRequestException(400, "A senha deve ter pelo menos 6 caracteres.");
            }

            boolean exists = users.values().stream()
                    .anyMatch(user -> user.email().equalsIgnoreCase(email));
            if (exists) {
                throw new BadRequestException(409, "Já existe uma conta com esse e-mail.");
            }

            User user = new User(UUID.randomUUID().toString(), name, email, hash(password), false);
            users.put(user.id(), user);

            Session session = new Session(UUID.randomUUID().toString(), user.id());
            sessions.put(session.token(), session);
            return session;
        }

        private Product addProduct(Map<String, String> body) {
            String name = requireText(body.get("name"), "Informe o nome do produto.");
            String description = requireText(body.get("description"), "Informe a descrição do produto.");
            String category = requireText(body.get("category"), "Informe a categoria do produto.");
            double price = parsePositiveDouble(body.get("price"), "Informe um preço válido.");
            int stock = parsePositiveInt(body.get("stock"), "Informe um estoque válido.");

            Product product = new Product(UUID.randomUUID().toString(), name, description, price, category, stock);
            products.put(product.id(), product);
            return product;
        }

        private Product updateProduct(String productId, Map<String, String> body) {
            Product current = products.get(productId);
            if (current == null) {
                throw new BadRequestException(404, "Produto não encontrado.");
            }

            String name = requireText(body.getOrDefault("name", current.name()), "Informe o nome do produto.");
            String description = requireText(body.getOrDefault("description", current.description()), "Informe a descrição do produto.");
            String category = requireText(body.getOrDefault("category", current.category()), "Informe a categoria do produto.");
            double price = parsePositiveDouble(body.getOrDefault("price", String.valueOf(current.price())), "Informe um preço válido.");
            int stock = parsePositiveInt(body.getOrDefault("stock", String.valueOf(current.stock())), "Informe um estoque válido.");

            Product updated = new Product(current.id(), name, description, price, category, stock);
            products.put(updated.id(), updated);
            return updated;
        }

        private void changePassword(String userId, String currentPassword, String newPassword) {
            User user = users.get(userId);
            if (user == null) {
                throw new BadRequestException(404, "Usuário não encontrado.");
            }

            requireText(currentPassword, "Informe a senha atual.");
            String newPasswordText = requireText(newPassword, "Informe a nova senha.");
            if (!Objects.equals(user.passwordHash(), hash(currentPassword))) {
                throw new BadRequestException(401, "A senha atual está incorreta.");
            }
            if (newPasswordText.length() < 6) {
                throw new BadRequestException(400, "A nova senha deve ter pelo menos 6 caracteres.");
            }

            users.put(user.id(), new User(user.id(), user.name(), user.email(), hash(newPasswordText), user.admin()));
        }

        private Order createOrder(String userId, String productIdsRaw) {
            requireText(productIdsRaw, "Selecione ao menos um produto.");
            String[] ids = productIdsRaw.split(",");
            List<Product> items = new ArrayList<>();
            double total = 0;

            for (String rawId : ids) {
                String productId = rawId.trim();
                if (productId.isEmpty()) {
                    continue;
                }
                Product product = products.get(productId);
                if (product == null) {
                    throw new BadRequestException(404, "Um dos produtos selecionados não existe mais.");
                }
                if (product.stock() <= 0) {
                    throw new BadRequestException(400, "O produto " + product.name() + " está sem estoque.");
                }
                Product updated = new Product(
                        product.id(),
                        product.name(),
                        product.description(),
                        product.price(),
                        product.category(),
                        product.stock() - 1
                );
                products.put(updated.id(), updated);
                items.add(updated);
                total += updated.price();
            }

            if (items.isEmpty()) {
                throw new BadRequestException(400, "Selecione ao menos um produto.");
            }

            Order order = new Order(UUID.randomUUID().toString(), userId, items, total, Instant.now().toString());
            orders.add(order);
            return order;
        }

        private java.util.Optional<User> findUserByToken(String token) {
            Session session = sessions.get(token);
            if (session == null) {
                return java.util.Optional.empty();
            }
            return java.util.Optional.ofNullable(users.get(session.userId()));
        }

        private String requireText(String value, String message) {
            if (value == null || value.trim().isEmpty()) {
                throw new BadRequestException(400, message);
            }
            return value.trim();
        }

        private double parsePositiveDouble(String value, String message) {
            try {
                double parsed = Double.parseDouble(value.replace(",", "."));
                if (parsed <= 0) {
                    throw new BadRequestException(400, message);
                }
                return parsed;
            } catch (NumberFormatException ex) {
                throw new BadRequestException(400, message);
            }
        }

        private int parsePositiveInt(String value, String message) {
            try {
                int parsed = Integer.parseInt(value);
                if (parsed < 0) {
                    throw new BadRequestException(400, message);
                }
                return parsed;
            } catch (NumberFormatException ex) {
                throw new BadRequestException(400, message);
            }
        }
    }

    private record Product(String id, String name, String description, double price, String category, int stock) {}

    private record User(String id, String name, String email, String passwordHash, boolean admin) {}

    private record Session(String token, String userId) {}

    private record Order(String id, String userId, List<Product> items, double total, String createdAt) {}

    private static final class BadRequestException extends RuntimeException {
        private final int statusCode;

        private BadRequestException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }

        private int statusCode() {
            return statusCode;
        }
    }

    private static final class Json {
        private Json() {
        }

        private static Map<String, String> parseObject(String body) {
            String trimmed = body == null ? "" : body.trim();
            if (trimmed.isEmpty()) {
                return new HashMap<>();
            }

            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                return parseJsonObject(trimmed);
            }

            return parseFormEncoded(trimmed);
        }

        private static Map<String, String> parseFormEncoded(String body) {
            Map<String, String> values = new LinkedHashMap<>();
            String[] pairs = body.split("&");
            for (String pair : pairs) {
                String[] parts = pair.split("=", 2);
                String key = urlDecode(parts[0]);
                String value = parts.length > 1 ? urlDecode(parts[1]) : "";
                values.put(key, value);
            }
            return values;
        }

        private static String urlDecode(String value) {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        }

        private static Map<String, String> parseJsonObject(String json) {
            Map<String, String> values = new LinkedHashMap<>();
            int index = 1;
            while (index < json.length() - 1) {
                index = skipWhitespace(json, index);
                if (json.charAt(index) == '}') {
                    break;
                }
                ParsedString key = readJsonString(json, index);
                index = skipWhitespace(json, key.nextIndex());
                if (json.charAt(index) != ':') {
                    throw new BadRequestException(400, "JSON inválido.");
                }
                index = skipWhitespace(json, index + 1);
                ParsedValue value = readJsonValue(json, index);
                values.put(key.value(), value.value());
                index = skipWhitespace(json, value.nextIndex());
                if (json.charAt(index) == ',') {
                    index++;
                }
            }
            return values;
        }

        private static ParsedValue readJsonValue(String json, int index) {
            char current = json.charAt(index);
            if (current == '"') {
                ParsedString parsed = readJsonString(json, index);
                return new ParsedValue(parsed.value(), parsed.nextIndex());
            }

            int cursor = index;
            while (cursor < json.length() && ",}".indexOf(json.charAt(cursor)) < 0) {
                cursor++;
            }
            String raw = json.substring(index, cursor).trim();
            return new ParsedValue(raw, cursor);
        }

        private static ParsedString readJsonString(String json, int index) {
            if (json.charAt(index) != '"') {
                throw new BadRequestException(400, "JSON inválido.");
            }
            StringBuilder builder = new StringBuilder();
            int cursor = index + 1;
            while (cursor < json.length()) {
                char current = json.charAt(cursor);
                if (current == '\\') {
                    cursor++;
                    if (cursor >= json.length()) {
                        break;
                    }
                    builder.append(json.charAt(cursor));
                } else if (current == '"') {
                    return new ParsedString(builder.toString(), cursor + 1);
                } else {
                    builder.append(current);
                }
                cursor++;
            }
            throw new BadRequestException(400, "JSON inválido.");
        }

        private static int skipWhitespace(String text, int index) {
            int cursor = index;
            while (cursor < text.length() && Character.isWhitespace(text.charAt(cursor))) {
                cursor++;
            }
            return cursor;
        }

        private static String stringify(Object value) {
            if (value == null) {
                return "null";
            }
            if (value instanceof String text) {
                return "\"" + escape(text) + "\"";
            }
            if (value instanceof Number || value instanceof Boolean) {
                return String.valueOf(value);
            }
            if (value instanceof Map<?, ?> map) {
                StringBuilder builder = new StringBuilder("{");
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) {
                        builder.append(",");
                    }
                    builder.append(stringify(String.valueOf(entry.getKey())));
                    builder.append(":");
                    builder.append(stringify(entry.getValue()));
                    first = false;
                }
                builder.append("}");
                return builder.toString();
            }
            if (value instanceof List<?> list) {
                StringBuilder builder = new StringBuilder("[");
                boolean first = true;
                for (Object item : list) {
                    if (!first) {
                        builder.append(",");
                    }
                    builder.append(stringify(item));
                    first = false;
                }
                builder.append("]");
                return builder.toString();
            }
            return stringify(String.valueOf(value));
        }

        private static String escape(String value) {
            return value
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\n", "\\n")
                    .replace("\r", "\\r");
        }
    }

    private record ParsedString(String value, int nextIndex) {}

    private record ParsedValue(String value, int nextIndex) {}

    private static String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        sendText(exchange, status, json, "application/json; charset=UTF-8");
    }

    private static void sendText(HttpExchange exchange, int status, String content, String contentType) throws IOException {
        byte[] body = content.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream outputStream = exchange.getResponseBody()) {
            outputStream.write(body);
        }
    }

    private static void addCorsHeaders(Headers headers) {
        headers.set("Access-Control-Allow-Origin", "*");
        headers.set("Access-Control-Allow-Headers", "Content-Type, Authorization");
        headers.set("Access-Control-Allow-Methods", "GET, POST, PUT, OPTIONS");
    }

    private static String hash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponível.", ex);
        }
    }
}
