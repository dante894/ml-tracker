package ar.tracker;

import java.sql.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

public class Storage implements AutoCloseable {
    private final Connection db;

    public Storage(String archivo) throws SQLException {
        db = DriverManager.getConnection("jdbc:sqlite:" + archivo);
        try (Statement st = db.createStatement()) {
            st.execute("PRAGMA busy_timeout = 5000");
            st.execute("PRAGMA journal_mode = WAL");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS resultados(q TEXT, id TEXT, PRIMARY KEY(q, id))");
            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS items(
                  id TEXT PRIMARY KEY, titulo TEXT, precio REAL, moneda TEXT,
                  condicion TEXT, vendedor_id INTEGER, provincia TEXT, ciudad TEXT,
                  vendidos INTEGER, link TEXT, visto TEXT)""");
            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS precios(
                  id TEXT, precio REAL, fecha TEXT)""");
            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS vendedores(
                  id INTEGER PRIMARY KEY, visitado INTEGER DEFAULT 0)""");
        }
        agregarColumna("items", "consulta", "TEXT");
        agregarColumna("items", "imagen", "TEXT");
        agregarColumna("items", "marca", "TEXT");
        agregarColumna("items", "rating", "REAL");
        agregarColumna("items", "busqueda", "TEXT");
        completarBusqueda();
    }

    private void agregarColumna(String tabla, String columna, String tipo) throws SQLException {
        try (Statement st = db.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA table_info(" + tabla + ")")) {
            while (rs.next()) {
                if (columna.equalsIgnoreCase(rs.getString("name"))) return;
            }
        }
        try (Statement st = db.createStatement()) {
            st.executeUpdate("ALTER TABLE " + tabla + " ADD COLUMN " + columna + " " + tipo);
        }
    }

    /** Rellena "busqueda" en las filas guardadas antes de que existiera la columna. */
    private void completarBusqueda() throws SQLException {
        List<String[]> pendientes = new ArrayList<>();
        try (Statement st = db.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, titulo, marca FROM items WHERE busqueda IS NULL")) {
            while (rs.next()) pendientes.add(new String[]{rs.getString(1), rs.getString(2), rs.getString(3)});
        }
        if (pendientes.isEmpty()) return;

        db.setAutoCommit(false);
        try (PreparedStatement ps = db.prepareStatement("UPDATE items SET busqueda = ? WHERE id = ?")) {
            for (String[] f : pendientes) {
                String titulo = f[1] == null ? "" : f[1];
                String marca = f[2] == null ? "" : f[2];
                ps.setString(1, Texto.normalizar(titulo + " " + marca));
                ps.setString(2, f[0]);
                ps.addBatch();
            }
            ps.executeBatch();
            db.commit();
        } catch (SQLException e) {
            db.rollback();
            throw e;
        } finally {
            db.setAutoCommit(true);
        }
    }

    public void guardar(Producto p, String grupo) throws SQLException {
        String ahora = LocalDateTime.now().toString();

        Double previo = null;
        try (PreparedStatement ps = db.prepareStatement("SELECT precio FROM items WHERE id=?")) {
            ps.setString(1, p.id());
            ResultSet rs = ps.executeQuery();
            if (rs.next()) previo = rs.getDouble(1);
        }

        String busqueda = Texto.normalizar(p.titulo() + " " + (p.marca() == null ? "" : p.marca()));

        try (PreparedStatement ps = db.prepareStatement(
                "INSERT OR REPLACE INTO items " +
                        "(id, titulo, precio, moneda, condicion, vendedor_id, provincia, ciudad, " +
                        "vendidos, link, visto, consulta, imagen, marca, rating, busqueda) " +
                        "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, p.id());
            ps.setString(2, p.titulo());
            ps.setDouble(3, p.precio());
            ps.setString(4, p.moneda());
            ps.setString(5, p.condicion());
            ps.setLong(6, p.vendedorId());
            ps.setString(7, p.provincia());
            ps.setString(8, p.ciudad());
            ps.setInt(9, p.vendidos());
            ps.setString(10, p.link());
            ps.setString(11, ahora);
            ps.setString(12, grupo);
            ps.setString(13, p.imagen());
            ps.setString(14, p.marca());
            ps.setDouble(15, p.rating());
            ps.setString(16, busqueda);
            ps.executeUpdate();
        }

        if (previo == null || previo != p.precio()) {
            try (PreparedStatement ps = db.prepareStatement("INSERT INTO precios VALUES (?,?,?)")) {
                ps.setString(1, p.id()); ps.setDouble(2, p.precio()); ps.setString(3, ahora);
                ps.executeUpdate();
            }
        }
        if (p.vendedorId() != 0) {
            try (PreparedStatement ps = db.prepareStatement(
                    "INSERT OR IGNORE INTO vendedores(id) VALUES (?)")) {
                ps.setLong(1, p.vendedorId());
                ps.executeUpdate();
            }
        }
    }

    public Connection conexion() { return db; }
    /** Recuerda que esta publicación apareció como resultado de esta búsqueda. */
    public void asociar(String consulta, String idItem) throws SQLException {
        String q = Texto.clave(consulta);
        if (q.isEmpty()) return;
        try (PreparedStatement ps = db.prepareStatement("INSERT OR IGNORE INTO resultados(q, id) VALUES (?,?)")) {
            ps.setString(1, q);
            ps.setString(2, idItem);
            ps.executeUpdate();
        }
    }
    @Override public void close() throws SQLException { db.close(); }
}