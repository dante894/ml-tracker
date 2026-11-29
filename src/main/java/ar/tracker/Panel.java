package ar.tracker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

public class Panel {
    private static final String DB = "ml.db";
    private static final String JSON = "application/json; charset=utf-8";
    private static final ObjectMapper OM = new ObjectMapper();

    // Activar solo si el panel está detrás de TU proxy, que sobrescribe estos encabezados
    private static final boolean CONFIAR_PROXY = "true".equalsIgnoreCase(System.getenv("CONFIAR_PROXY"));
    private static final String ADMIN_TOKEN = System.getenv("ADMIN_TOKEN");

    private static Visitas visitas;
    private static Buscador buscador;
    private static final Limitador LIM_BUSCAR = new Limitador(8, 60_000);
    private static final Limitador LIM_ADMIN = new Limitador(10, 60_000);

    interface Consulta { Object run(Map<String, String> p) throws Exception; }

    static class ErrorHttp extends Exception {
        final int codigo;
        ErrorHttp(int codigo, String mensaje) { super(mensaje); this.codigo = codigo; }
    }

    static class Limitador {
        private final int max;
        private final long ventanaMs;
        private final Map<String, Deque<Long>> hist = new ConcurrentHashMap<>();

        Limitador(int max, long ventanaMs) { this.max = max; this.ventanaMs = ventanaMs; }

        boolean permitir(String clave) {
            long ahora = System.currentTimeMillis();
            if (hist.size() > 10_000) hist.clear();
            Deque<Long> d = hist.computeIfAbsent(clave, k -> new ArrayDeque<>());
            synchronized (d) {
                while (!d.isEmpty() && ahora - d.peekFirst() > ventanaMs) d.pollFirst();
                if (d.size() >= max) return false;
                d.addLast(ahora);
                return true;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int puerto = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        String host = Optional.ofNullable(System.getenv("PANEL_HOST")).orElse("127.0.0.1");

        try (Storage s = new Storage(DB)) { /* aplica las migraciones */ }
        visitas = new Visitas(DB);

        String id = System.getenv("ML_CLIENT_ID"), secret = System.getenv("ML_CLIENT_SECRET");
        MlClient ml = (id != null && secret != null) ? new MlClient(id, secret) : null;
        buscador = new Buscador(DB, ml);

        HttpServer srv = HttpServer.create(new InetSocketAddress(host, puerto), 0);
        srv.setExecutor(Executors.newFixedThreadPool(8));
        srv.createContext("/", Panel::pagina);
        srv.createContext("/admin", ex -> {
            if (ex.getRequestURI().getPath().equals("/admin")) estatico(ex, "/admin.html");
            else noEncontrado(ex);
        });
        srv.createContext("/api/productos", ex -> api(ex, Panel::productos));
        srv.createContext("/api/grupos", ex -> api(ex, p -> grupos()));
        srv.createContext("/api/historial", ex -> api(ex, Panel::historial));
        srv.createContext("/api/buscar", ex -> api(ex, p -> buscar(ex, p)));
        srv.createContext("/api/estado", ex -> api(ex, Panel::estado));
        srv.createContext("/api/stats", ex -> api(ex, p -> stats(ex, p)));
        srv.start();

        System.out.println("Panel en http://" + host + ":" + puerto);
        System.out.println(ml == null ? "Búsqueda en vivo DESACTIVADA (faltan ML_CLIENT_ID / ML_CLIENT_SECRET)"
                : "Búsqueda en vivo activada");
        System.out.println(ADMIN_TOKEN == null || ADMIN_TOKEN.isBlank()
                ? "Estadísticas DESACTIVADAS (falta ADMIN_TOKEN)" : "Estadísticas en /admin");
    }

    // ---------- páginas ----------

    private static void pagina(HttpExchange ex) throws IOException {
        if (!ex.getRequestURI().getPath().equals("/")) { noEncontrado(ex); return; }
        if ("GET".equals(ex.getRequestMethod())) contarVisita(ex);
        estatico(ex, "/index.html");
    }

    private static void estatico(HttpExchange ex, String recurso) throws IOException {
        try (InputStream in = Panel.class.getResourceAsStream(recurso)) {
            if (in == null) {
                responder(ex, 500, "text/plain; charset=utf-8", ("Falta src/main/resources" + recurso).getBytes(StandardCharsets.UTF_8));
                return;
            }
            responder(ex, 200, "text/html; charset=utf-8", in.readAllBytes());
        }
    }

    private static void noEncontrado(HttpExchange ex) throws IOException {
        responder(ex, 404, "text/plain; charset=utf-8", "No encontrado".getBytes(StandardCharsets.UTF_8));
    }

    private static void contarVisita(HttpExchange ex) {
        try {
            String[] geo = ubicacion(ex);
            Map<String, String> p = params(ex.getRequestURI().getRawQuery());
            visitas.registrar("pagina", ip(ex), cabecera(ex, "User-Agent"), geo[0], geo[1],
                    cabecera(ex, "Referer"), cabecera(ex, "Host"), p.get("ref"), null);
        } catch (Exception e) {
            System.err.println("[visitas] " + e.getMessage());   // contar nunca debe romper la página
        }
    }

    // ---------- API ----------

    private static void api(HttpExchange ex, Consulta c) throws IOException {
        try {
            Object r = c.run(params(ex.getRequestURI().getRawQuery()));
            responder(ex, 200, JSON, OM.writeValueAsBytes(r));
        } catch (ErrorHttp e) {
            responder(ex, e.codigo, JSON, OM.writeValueAsBytes(Map.of("error", e.getMessage())));
        } catch (Exception e) {
            System.err.println("[api] " + e);   // el detalle queda en el log, no en la respuesta
            responder(ex, 500, JSON, OM.writeValueAsBytes(Map.of("error", "Error interno")));
        }
    }

    private static Object buscar(HttpExchange ex, Map<String, String> p) throws Exception {
        String ip = ip(ex);
        if (!LIM_BUSCAR.permitir(ip)) throw new ErrorHttp(429, "Demasiadas búsquedas seguidas. Esperá un minuto.");
        String q = Buscador.normalizar(p.get("q"));
        if (q.length() < 3) throw new ErrorHttp(400, "Escribí al menos 3 letras.");

        Buscador.Estado e = buscador.solicitar(q);
        try {
            String[] geo = ubicacion(ex);
            visitas.registrar("busqueda", ip, cabecera(ex, "User-Agent"), geo[0], geo[1], "", "", null, q);
        } catch (Exception ignorar) { /* las estadísticas no deben frenar la búsqueda */ }
        return Map.of("estado", e.name(), "consulta", q);
    }

    private static Object estado(Map<String, String> p) {
        Buscador.Estado e = buscador.estadoDe(Buscador.normalizar(p.get("q")));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("estado", e.name());
        if (e == Buscador.Estado.ERROR) r.put("mensaje", "No se pudo consultar Mercado Libre en este momento.");
        return r;
    }

    private static Object stats(HttpExchange ex, Map<String, String> p) throws Exception {
        if (!LIM_ADMIN.permitir(ip(ex))) throw new ErrorHttp(429, "Demasiados intentos.");
        if (ADMIN_TOKEN == null || ADMIN_TOKEN.isBlank()) throw new ErrorHttp(404, "No disponible.");
        String dado = cabecera(ex, "X-Admin-Token");
        if (!MessageDigest.isEqual(dado.getBytes(StandardCharsets.UTF_8), ADMIN_TOKEN.getBytes(StandardCharsets.UTF_8)))
            throw new ErrorHttp(401, "Clave incorrecta.");
        int dias = 30;
        try { dias = Math.max(1, Math.min(365, Integer.parseInt(p.getOrDefault("dias", "30")))); }
        catch (NumberFormatException ignorar) { }
        return visitas.resumen(dias);
    }

    // ---------- utilidades de red ----------

    private static String cabecera(HttpExchange ex, String nombre) {
        String v = ex.getRequestHeaders().getFirst(nombre);
        return v == null ? "" : v;
    }

    /** Con un único proxy de confianza, la última IP de X-Forwarded-For es la que ese proxy vio. */
    private static String ip(HttpExchange ex) {
        if (CONFIAR_PROXY) {
            String xff = cabecera(ex, "X-Forwarded-For");
            if (!xff.isBlank()) {
                String[] t = xff.split(",");
                return t[t.length - 1].trim();
            }
        }
        return ex.getRemoteAddress().getAddress().getHostAddress();
    }

    /** País y región. Hoy solo el país, y solo detrás de Cloudflare. */
    private static String[] ubicacion(HttpExchange ex) {
        if (CONFIAR_PROXY) {
            String pais = cabecera(ex, "CF-IPCountry");
            if (pais.matches("[A-Za-z]{2}") && !pais.equalsIgnoreCase("XX"))
                return new String[]{pais.toUpperCase(), ""};
        }
        return new String[]{"desconocido", ""};
    }

    private static void responder(HttpExchange ex, int codigo, String tipo, byte[] cuerpo) throws IOException {
        ex.getResponseHeaders().set("Content-Type", tipo);
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(codigo, cuerpo.length);
        try (var os = ex.getResponseBody()) { os.write(cuerpo); }
    }

    private static Map<String, String> params(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null) return m;
        for (String par : raw.split("&")) {
            int i = par.indexOf('=');
            if (i < 0) continue;
            m.put(URLDecoder.decode(par.substring(0, i), StandardCharsets.UTF_8),
                    URLDecoder.decode(par.substring(i + 1), StandardCharsets.UTF_8));
        }
        return m;
    }

    private static Double num(String s) {
        try { return (s == null || s.isBlank()) ? null : Double.parseDouble(s); }
        catch (NumberFormatException e) { return null; }
    }

    // ---------- consultas ----------

    private static Object productos(Map<String, String> p) throws SQLException {
        StringBuilder sql = new StringBuilder(
                "SELECT i.id, i.titulo, i.precio, i.moneda, i.consulta AS grupo, i.marca, " +
                        "i.rating, i.imagen, i.link, i.condicion, i.vendedor_id, i.visto, " +
                        "(SELECT precio FROM precios WHERE id = i.id ORDER BY fecha ASC LIMIT 1) AS precio_inicial " +
                        "FROM items i WHERE 1=1");
        List<Object> args = new ArrayList<>();

        String grupo = p.get("grupo");
        if (grupo != null && !grupo.isBlank()) { sql.append(" AND i.consulta = ?"); args.add(grupo); }

        String qn = Texto.normalizar(p.get("q"));
        if (!qn.isBlank()) {
            StringBuilder todas = new StringBuilder();
            List<Object> argsPalabras = new ArrayList<>();
            int n = 0;
            for (String palabra : qn.split(" ")) {
                if (palabra.isBlank()) continue;
                if (++n > 6) break;
                if (palabra.length() > 40) palabra = palabra.substring(0, 40);
                todas.append(" AND i.busqueda LIKE ?");
                argsPalabras.add("%" + palabra + "%");
            }
            // Aparece si la trajo esta misma búsqueda, o si contiene todas las palabras
            sql.append(" AND (i.id IN (SELECT id FROM resultados WHERE q = ?) OR (1=1").append(todas).append("))");
            args.add(Texto.clave(qn));
            args.addAll(argsPalabras);
        }

        Double min = num(p.get("min")), max = num(p.get("max"));
        if (min != null) { sql.append(" AND i.precio >= ?"); args.add(min); }
        if (max != null) { sql.append(" AND i.precio <= ?"); args.add(max); }

        sql.append(switch (p.getOrDefault("orden", "")) {
            case "precio_asc" -> " ORDER BY i.precio ASC";
            case "precio_desc" -> " ORDER BY i.precio DESC";
            case "rating" -> " ORDER BY i.rating DESC";
            default -> " ORDER BY i.titulo COLLATE NOCASE";
        });
        sql.append(" LIMIT 500");
        return filas(sql.toString(), args);
    }
    private static Object grupos() throws SQLException {
        return filas("SELECT consulta AS grupo, COUNT(*) AS cantidad FROM items " +
                "WHERE consulta IS NOT NULL GROUP BY consulta ORDER BY consulta", List.of());
    }

    private static Object historial(Map<String, String> p) throws SQLException {
        return filas("SELECT fecha, precio FROM precios WHERE id = ? ORDER BY fecha",
                List.of(p.getOrDefault("id", "")));
    }

    private static List<Map<String, Object>> filas(String sql, List<Object> args) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + DB)) {
            try (Statement st = c.createStatement()) { st.execute("PRAGMA busy_timeout = 5000"); }
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < args.size(); i++) ps.setObject(i + 1, args.get(i));
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData md = rs.getMetaData();
                    List<Map<String, Object>> out = new ArrayList<>();
                    while (rs.next()) {
                        Map<String, Object> f = new LinkedHashMap<>();
                        for (int k = 1; k <= md.getColumnCount(); k++)
                            f.put(md.getColumnLabel(k), rs.getObject(k));
                        out.add(f);
                    }
                    return out;
                }
            }
        }
    }
}