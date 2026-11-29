package ar.tracker;

import com.fasterxml.jackson.databind.JsonNode;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class MercadoLibreFuente implements FuenteProductos {
    private static final int PRODUCTOS_POR_PAGINA = 10;
    private static final int MAX_PAGINAS_SIN_RESULTADOS = 6;
    private static final int MAX_PUBLICACIONES_POR_PRODUCTO = 20;
    private static final long PAUSA_MS = 700;
    private static final long SIN_OFERTAS_MS = 6L * 60 * 60 * 1000;
    private static final long REINTENTO_GENERAL_MS = 60L * 60 * 1000;
    private static final int MAX_403_SEGUIDOS = 3;
    private static final long ENFRIAMIENTO_MS = 30L * 60 * 1000;

    private static final Set<String> VACIAS = Set.of(
            "de", "del", "la", "el", "los", "las", "un", "una", "para", "con", "y", "e", "en", "por", "a", "al", "o");

    private static final String[][] SINONIMOS = {
            {"celular", "smartphone", "telefono", "movil"},
            {"notebook", "laptop", "portatil"},
            {"tele", "tv", "televisor", "television"},
            {"heladera", "refrigerador"},
            {"auriculares", "auricular", "audifonos", "headphones", "headset"},
            {"zapatillas", "zapatilla", "championes"},
            {"lavarropas", "lavadora"},
            {"compu", "computadora", "pc"},
            {"cafetera", "cafe"},
            {"bici", "bicicleta"}
    };

    private static final Map<String, Long> SIN_OFERTAS = new ConcurrentHashMap<>();
    private static volatile long generalBloqueadaHasta = 0;
    private static volatile long catalogoBloqueadoHasta = 0;

    /** Se lanza cuando Mercado Libre rechaza con 403 de forma repetida. */
    public static class AccesoBloqueado extends Exception {
        public AccesoBloqueado(String mensaje) { super(mensaje); }
    }

    private final MlClient ml;
    private int cursor = 0;
    private boolean usaCatalogo = false;

    public MercadoLibreFuente(MlClient ml) { this.ml = ml; }

    @Override
    public List<Producto> buscar(String consulta, int pagina) throws Exception {
        if (pagina == 0) { cursor = 0; usaCatalogo = false; }

        if (!usaCatalogo && System.currentTimeMillis() >= generalBloqueadaHasta) {
            List<Producto> general = buscarGeneral(consulta, pagina);
            if (general != null) return general;
        }
        usaCatalogo = true;
        return buscarCatalogo(consulta);
    }

    /** Búsqueda general de publicaciones. Devuelve null si Mercado Libre la bloquea (403). */
    private List<Producto> buscarGeneral(String consulta, int pagina) throws Exception {
        JsonNode res;
        try {
            res = ml.get("/sites/MLA/search?q=" + MlClient.q(consulta) + "&limit=50&offset=" + (pagina * 50));
        } catch (Exception e) {
            if (String.valueOf(e.getMessage()).startsWith("HTTP 403")) {
                generalBloqueadaHasta = System.currentTimeMillis() + REINTENTO_GENERAL_MS;
                System.out.println("  (búsqueda general bloqueada por Mercado Libre: uso el catálogo; reintento en 1 h)");
                return null;
            }
            throw e;
        }

        List<Producto> lista = new ArrayList<>();
        for (JsonNode it : res.path("results")) {
            String id = it.path("id").asText(null);
            if (id == null) continue;
            String miniatura = it.path("thumbnail").asText(null);
            if (miniatura != null && miniatura.startsWith("http://")) miniatura = "https://" + miniatura.substring(7);
            lista.add(new Producto(
                    id,
                    it.path("title").asText(),
                    it.path("price").asDouble(),
                    it.path("currency_id").asText("ARS"),
                    it.path("condition").asText(null),
                    it.path("seller").path("id").asLong(0),
                    it.path("address").path("state_name").asText(null),
                    it.path("address").path("city_name").asText(null),
                    it.path("sold_quantity").asInt(0),
                    it.path("permalink").asText(null),
                    it.path("category_id").asText(null),
                    miniatura,
                    atributo(it, "BRAND"),
                    0));
        }
        System.out.println("  (búsqueda general: " + lista.size() + " publicaciones)");
        return lista;
    }

    /** Catálogo: productos con ficha y sus publicaciones. */
    private List<Producto> buscarCatalogo(String consulta) throws Exception {
        if (System.currentTimeMillis() < catalogoBloqueadoHasta)
            throw new AccesoBloqueado("Consulta de precios en pausa tras errores 403 de Mercado Libre");

        List<Producto> lista = new ArrayList<>();
        int revisados = 0, sinPublicaciones = 0, seguidos403 = 0;

        for (int intento = 0; intento < MAX_PAGINAS_SIN_RESULTADOS && lista.isEmpty(); intento++) {
            JsonNode res = ml.get("/products/search?status=active&site_id=MLA&q=" + MlClient.q(consulta)
                    + "&limit=" + PRODUCTOS_POR_PAGINA + "&offset=" + cursor);
            JsonNode productos = res.path("results");
            if (!productos.isArray() || productos.isEmpty()) break;   // fin real del catálogo
            cursor += PRODUCTOS_POR_PAGINA;

            for (JsonNode prod : productos) {
                revisados++;
                String idProd = prod.path("id").asText();
                String nombre = prod.path("name").asText();
                String marca = atributo(prod, "BRAND");
                String dominio = prod.path("domain_id").asText(null);

                if (!coincide(nombre + " " + (marca == null ? "" : marca), consulta)) continue;

                Long visto = SIN_OFERTAS.get(idProd);
                if (visto != null && System.currentTimeMillis() - visto < SIN_OFERTAS_MS) {
                    sinPublicaciones++;
                    continue;
                }

                String imagen = imagen(prod);

                Thread.sleep(PAUSA_MS);
                JsonNode items;
                try {
                    items = ml.get("/products/" + idProd + "/items");
                } catch (Exception e) {
                    String m = String.valueOf(e.getMessage());
                    if (m.startsWith("HTTP 404")) {
                        seguidos403 = 0;
                        SIN_OFERTAS.put(idProd, System.currentTimeMillis());
                        sinPublicaciones++;
                    } else if (m.startsWith("HTTP 403")) {
                        if (++seguidos403 >= MAX_403_SEGUIDOS) {
                            catalogoBloqueadoHasta = System.currentTimeMillis() + ENFRIAMIENTO_MS;
                            throw new AccesoBloqueado("Mercado Libre devolvió 403 en /products/{id}/items "
                                    + seguidos403 + " veces seguidas");
                        }
                    } else {
                        System.err.println("  [!] " + idProd + ": " + m);
                    }
                    continue;
                }
                seguidos403 = 0;

                int n = 0;
                for (JsonNode it : items.path("results")) {
                    if (n++ >= MAX_PUBLICACIONES_POR_PRODUCTO) break;
                    lista.add(new Producto(
                            it.path("item_id").asText(),
                            nombre,
                            it.path("price").asDouble(),
                            it.path("currency_id").asText("ARS"),
                            it.path("condition").asText(null),
                            it.path("seller_id").asLong(0),
                            null, null, 0,
                            "https://www.mercadolibre.com.ar/p/" + idProd,
                            dominio, imagen, marca, 0));
                }
            }
        }
        System.out.println("  (catálogo: " + revisados + " revisados, "
                + sinPublicaciones + " sin ofertas, " + lista.size() + " publicaciones)");
        return lista;
    }

    /**
     * Los códigos con números (g06, a15, 128gb) son obligatorios; del resto alcanza el 60 %.
     * Se ignoran las palabras vacías y se aceptan sinónimos comunes.
     */
    private static boolean coincide(String texto, String consulta) {
        String t = normalizar(texto);
        String compacto = t.replace(" ", "");

        List<String> palabras = new ArrayList<>();
        for (String p : normalizar(consulta).split("\\s+"))
            if (!p.isBlank() && !VACIAS.contains(p)) palabras.add(p);
        if (palabras.isEmpty()) return true;

        int letras = 0, aciertosLetras = 0;
        for (String p : palabras) {
            boolean ok = aparece(t, compacto, p);
            if (p.matches(".*\\d.*")) {
                if (!ok) return false;
            } else {
                letras++;
                if (ok) aciertosLetras++;
            }
        }
        return letras == 0 || aciertosLetras >= Math.ceil(letras * 0.6);
    }

    private static boolean aparece(String t, String compacto, String palabra) {
        if (palabra.length() < 3) return (" " + t + " ").contains(" " + palabra + " ");
        if (t.contains(palabra) || compacto.contains(palabra)) return true;
        for (String[] grupo : SINONIMOS) {
            if (Arrays.asList(grupo).contains(palabra))
                for (String s : grupo) if (t.contains(s)) return true;
        }
        return false;
    }

    private static String normalizar(String s) {
        return Normalizer.normalize(s.toLowerCase(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^a-z0-9]+", " ").trim();
    }

    private static String atributo(JsonNode nodo, String id) {
        for (JsonNode a : nodo.path("attributes"))
            if (id.equals(a.path("id").asText())) return a.path("value_name").asText(null);
        return null;
    }

    private static String imagen(JsonNode prod) {
        JsonNode pic = prod.path("pictures").path(0);
        String u = pic.path("secure_url").asText(null);
        if (u == null) u = pic.path("url").asText(null);
        if (u != null && u.startsWith("http://")) u = "https://" + u.substring(7);
        return u;
    }
}