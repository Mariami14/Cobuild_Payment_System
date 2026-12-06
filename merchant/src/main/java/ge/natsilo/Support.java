package ge.natsilo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatusCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class Support {
    private final JdbcTemplate db;
    final ObjectMapper json;
    private final Environment env;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();

    Support(JdbcTemplate db, ObjectMapper json, Environment env) {
        this.db = db;
        this.json = json;
        this.env = env;
        if (env.getProperty("INTERNAL_SERVICE_TOKEN", "").isBlank()) {
            throw new IllegalArgumentException("Set INTERNAL_SERVICE_TOKEN in .env");
        }
        db.execute("CREATE TABLE IF NOT EXISTS service_state (id INT PRIMARY KEY, body CLOB NOT NULL)");
    }

    ObjectNode load() {
        return db.query("SELECT body FROM service_state WHERE id=1",
            rs -> rs.next() ? (ObjectNode) parse(rs.getString(1)) : json.createObjectNode());
    }

    void save(ObjectNode value) {
        db.update("MERGE INTO service_state (id, body) KEY(id) VALUES (1, ?)", value.toString());
    }

    ObjectNode obj(Object... pairs) {
        ObjectNode value = json.createObjectNode();
        for (int i=0; i<pairs.length; i+=2) value.set((String) pairs[i], json.valueToTree(pairs[i+1]));
        return value;
    }

    JsonNode parse(String value) {
        try { return json.readTree(value); }
        catch (Exception failure) { throw error(502, "INVALID_RESPONSE"); }
    }

    String cfg(String name, String fallback) { return env.getProperty(name, fallback); }
    String token() { return env.getRequiredProperty("INTERNAL_SERVICE_TOKEN"); }

    String paymentBase() {
        String url = cfg("PAYMENT_BASE_URL","http://127.0.0.1:8091");
        URI base = URI.create(url);
        if (!"http".equals(base.getScheme()) || !Set.of("127.0.0.1", "localhost", "[::1]").contains(String.valueOf(base.getHost())) ||
                base.getRawUserInfo()!=null || base.getQuery()!=null || base.getFragment()!=null || !base.getPath().matches("/?")) {
            throw new IllegalArgumentException("PAYMENT_BASE_URL must be a local HTTP mock");
        }
        return url.endsWith("/") ? url.substring(0,url.length()-1) : url;
    }

    void auth(String token) {
        if (token == null || !java.security.MessageDigest.isEqual(token().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                token.getBytes(java.nio.charset.StandardCharsets.UTF_8))) throw error(401,"UNAUTHORIZED");
    }

    JsonNode call(String method, String url, JsonNode body) {
        return call(method, url, body, 3, Map.of());
    }

    JsonNode call(String method, String url, JsonNode body, int seconds, Map<String,String> headers) {
        return send(method, url, body == null ? null : body.toString(), "application/json", seconds, headers);
    }

    JsonNode send(String method, String url, String body, String contentType, int seconds, Map<String,String> headers) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(seconds))
                .header("Content-Type", contentType);
            if (!url.startsWith("https://api.openai.com/")) request.header("X-Service-Token",token());
            headers.forEach(request::header);
            var response = client.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() :
                HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                JsonNode problem = parse(response.body());
                throw error(response.statusCode(), problem.path("message").asText(problem.path("reason").asText("SERVICE_ERROR")));
            }
            return response.body().isBlank() ? obj() : parse(response.body());
        } catch (java.net.http.HttpTimeoutException timeout) { throw error(504,"TIMEOUT"); }
        catch (java.io.IOException failure) { throw error(503,"SERVICE_UNAVAILABLE"); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw error(503,"SERVICE_UNAVAILABLE"); }
    }

    static ResponseStatusException error(int status,String code) {
        return new ResponseStatusException(HttpStatusCode.valueOf(status),code);
    }
    static String id() { return UUID.randomUUID().toString(); }
    static String now() { return Instant.now().toString(); }
}
