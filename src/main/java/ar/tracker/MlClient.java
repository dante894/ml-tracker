package ar.tracker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

public class MlClient {
    private static final String API = "https://api.mercadolibre.com";
    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper om = new ObjectMapper();
    private final String clientId, clientSecret;
    private String token;
    private Instant vence = Instant.EPOCH;

    public MlClient(String clientId, String clientSecret) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private void auth() throws Exception {
        String body = "grant_type=client_credentials&client_id=" + enc(clientId)
                + "&client_secret=" + enc(clientSecret);
        HttpRequest req = HttpRequest.newBuilder(URI.create(API + "/oauth/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200)
            throw new IOException("Auth falló: HTTP " + r.statusCode() + " " + r.body());
        JsonNode j = om.readTree(r.body());
        token = j.get("access_token").asText();
        vence = Instant.now().plusSeconds(j.path("expires_in").asLong(21600) - 60);
    }

    public JsonNode get(String pathYQuery) throws Exception {
        for (int i = 0; i < 5; i++) {
            if (token == null || Instant.now().isAfter(vence)) auth();
            HttpRequest req = HttpRequest.newBuilder(URI.create(API + pathYQuery))
                    .header("Authorization", "Bearer " + token).GET().build();
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
            int s = r.statusCode();
            if (s == 401) { token = null; continue; }
            if (s == 429 || s >= 500) { Thread.sleep(1000L << i); continue; }
            if (s != 200) throw new IOException("HTTP " + s + ": " + r.body());
            return om.readTree(r.body());
        }
        throw new IOException("Falló " + pathYQuery);
    }

    public static String q(String s) { return enc(s); }
}