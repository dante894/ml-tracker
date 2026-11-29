package ar.tracker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.util.ArrayList;
import java.util.List;

public class DummyJsonFuente implements FuenteProductos {
    private static final int TAM_PAGINA = 30;
    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper om = new ObjectMapper();

    @Override
    public List<Producto> buscar(String consulta, int pagina) throws Exception {
        String url = "https://dummyjson.com/products/search?q=" + MlClient.q(consulta)
                + "&limit=" + TAM_PAGINA + "&skip=" + (pagina * TAM_PAGINA);
        HttpResponse<String> r = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200)
            throw new java.io.IOException("HTTP " + r.statusCode() + ": " + r.body());

        List<Producto> lista = new ArrayList<>();
        for (JsonNode n : om.readTree(r.body()).path("products")) {
            String marca = n.path("brand").asText(null);
            lista.add(new Producto(
                    "DJ" + n.get("id").asInt(),
                    n.path("title").asText(),
                    n.path("price").asDouble(),
                    "USD", "nuevo",
                    Math.abs((marca == null ? "sin-marca" : marca).hashCode()),
                    null, null, 0,
                    "https://dummyjson.com/products/" + n.get("id").asInt(),
                    n.path("category").asText(null),
                    n.path("thumbnail").asText(null),
                    marca,
                    n.path("rating").asDouble(0)));
        }
        return lista;
    }
}