package ar.tracker;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

public class Visitas {
    private static final ZoneId ZONA = ZoneId.of("America/Argentina/Buenos_Aires");
    private static final int RETENCION_DIAS = 180;

    private final String archivo;
    private final SecureRandom rnd = new SecureRandom();
    private final byte[] sal = new byte[16];
    private LocalDate diaDeLaSal;

    public Visitas(String archivo) throws SQLException {
        this.archivo = archivo;
        try (Connection c = abrir(); Statement st = c.createStatement()) {
            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS visitas(
                  id INTEGER PRIMARY KEY AUTOINCREMENT,
                  momento TEXT, dia TEXT, visitante TEXT, tipo TEXT,
                  pais TEXT, region TEXT, origen TEXT, dispositivo TEXT, consulta TEXT)""");
            st.executeUpdate("CREATE INDEX IF NOT EXISTS idx_visitas_dia ON visitas(dia)");
        }
        purgar();
    }

    private Connection abrir() throws SQLException {
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + archivo);
        try (Statement st = c.createStatement()) { st.execute("PRAGMA busy_timeout = 5000"); }
        return c;
    }

    /** Borra datos viejos: guardar menos es parte de cuidar la privacidad. */
    private void purgar() throws SQLException {
        try (Connection c = abrir(); PreparedStatement ps = c.prepareStatement("DELETE FROM visitas WHERE dia < ?")) {
            ps.setString(1, LocalDate.now(ZONA).minusDays(RETENCION_DIAS).toString());
            ps.executeUpdate();
        }
    }

    /** tipo = "pagina" o "busqueda". Nunca se guarda la IP. */
    public void registrar(String tipo, String ip, String userAgent, String pais, String region,
                          String referer, String hostPropio, String refParam, String consulta) throws SQLException {
        if (esBot(userAgent)) return;
        boolean pagina = "pagina".equals(tipo);
        LocalDateTime ahora = LocalDateTime.now(ZONA);
        try (Connection c = abrir(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO visitas(momento, dia, visitante, tipo, pais, region, origen, dispositivo, consulta) " +
                        "VALUES (?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, ahora.toString());
            ps.setString(2, ahora.toLocalDate().toString());
            ps.setString(3, pagina ? hash(ip, userAgent) : null);   // las búsquedas no se asocian a un visitante
            ps.setString(4, tipo);
            ps.setString(5, pais);
            ps.setString(6, region);
            ps.setString(7, pagina ? origen(referer, hostPropio, refParam) : null);
            ps.setString(8, userAgent != null && userAgent.contains("Mobi") ? "móvil" : "escritorio");
            ps.setString(9, consulta);
            ps.executeUpdate();
        }
    }

    private static boolean esBot(String ua) {
        if (ua == null || ua.isBlank()) return true;
        String u = ua.toLowerCase();
        return u.contains("bot") || u.contains("crawl") || u.contains("spider") || u.contains("curl")
                || u.contains("python-requests") || u.contains("headless");
    }

    /** Hash corto con sal que rota cada día y vive solo en memoria. */
    private synchronized String hash(String ip, String ua) {
        LocalDate hoy = LocalDate.now(ZONA);
        if (!hoy.equals(diaDeLaSal)) { rnd.nextBytes(sal); diaDeLaSal = hoy; }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(sal);
            md.update((ip + "|" + ua).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest(), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Solo el dominio de origen, sin ruta ni parámetros. */
    private static String origen(String referer, String hostPropio, String refParam) {
        if (refParam != null && !refParam.isBlank()) {
            String r = refParam.toLowerCase().replaceAll("[^a-z0-9_-]", "");
            if (!r.isEmpty()) return "campaña:" + (r.length() > 40 ? r.substring(0, 40) : r);
        }
        if (referer == null || referer.isBlank()) return "directo";
        try {
            String h = java.net.URI.create(referer).getHost();
            if (h == null) return "directo";
            h = h.toLowerCase().replaceFirst("^www\\.", "");
            String propio = hostPropio == null ? "" :
                    hostPropio.toLowerCase().replaceFirst(":\\d+$", "").replaceFirst("^www\\.", "");
            return h.equals(propio) ? "interno" : h;
        } catch (IllegalArgumentException e) {
            return "otro";
        }
    }

    public Map<String, Object> resumen(int dias) throws SQLException {
        String desde = LocalDate.now(ZONA).minusDays(dias - 1L).toString();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("dias", dias);
        try (Connection c = abrir()) {
            List<Map<String, Object>> porDia = filas(c,
                    "SELECT dia, COUNT(*) AS visitas, COUNT(DISTINCT visitante) AS unicos FROM visitas " +
                            "WHERE tipo='pagina' AND dia >= ? GROUP BY dia ORDER BY dia", desde);
            long unicos = 0;
            for (Map<String, Object> f : porDia) unicos += ((Number) f.get("unicos")).longValue();

            Map<String, Object> tot = filas(c,
                    "SELECT COALESCE(SUM(CASE WHEN tipo='pagina' THEN 1 ELSE 0 END),0) AS visitas, " +
                            "COALESCE(SUM(CASE WHEN tipo='busqueda' THEN 1 ELSE 0 END),0) AS busquedas " +
                            "FROM visitas WHERE dia >= ?", desde).get(0);
            r.put("visitas", tot.get("visitas"));
            r.put("visitantesDiarios", unicos);   // suma de únicos de cada día
            r.put("busquedas", tot.get("busquedas"));
            r.put("porDia", porDia);
            r.put("porPais", filas(c,
                    "SELECT COALESCE(NULLIF(pais,''),'desconocido') AS pais, COUNT(*) AS visitas FROM visitas " +
                            "WHERE tipo='pagina' AND dia >= ? GROUP BY 1 ORDER BY visitas DESC LIMIT 20", desde));
            r.put("porOrigen", filas(c,
                    "SELECT COALESCE(origen,'directo') AS origen, COUNT(*) AS visitas FROM visitas " +
                            "WHERE tipo='pagina' AND dia >= ? GROUP BY 1 ORDER BY visitas DESC LIMIT 20", desde));
            r.put("porDispositivo", filas(c,
                    "SELECT dispositivo, COUNT(*) AS visitas FROM visitas " +
                            "WHERE tipo='pagina' AND dia >= ? GROUP BY 1 ORDER BY visitas DESC", desde));
            r.put("topBusquedas", filas(c,
                    "SELECT consulta, COUNT(*) AS veces FROM visitas " +
                            "WHERE tipo='busqueda' AND dia >= ? AND consulta IS NOT NULL GROUP BY consulta " +
                            "ORDER BY veces DESC LIMIT 10", desde));
        }
        return r;
    }

    private static List<Map<String, Object>> filas(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                List<Map<String, Object>> out = new ArrayList<>();
                while (rs.next()) {
                    Map<String, Object> f = new LinkedHashMap<>();
                    for (int k = 1; k <= md.getColumnCount(); k++) f.put(md.getColumnLabel(k), rs.getObject(k));
                    out.add(f);
                }
                return out;
            }
        }
    }
}