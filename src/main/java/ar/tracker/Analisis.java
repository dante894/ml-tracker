package ar.tracker;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

public class Analisis {
    private final Connection db;

    public Analisis(Connection db) { this.db = db; }

    private double mediana() throws SQLException {
        List<Double> v = new ArrayList<>();
        try (Statement st = db.createStatement();
             ResultSet rs = st.executeQuery("SELECT precio FROM items ORDER BY precio")) {
            while (rs.next()) v.add(rs.getDouble(1));
        }
        if (v.isEmpty()) return 0;
        int n = v.size();
        return n % 2 == 1 ? v.get(n / 2) : (v.get(n / 2 - 1) + v.get(n / 2)) / 2;
    }

    public void resumen() throws SQLException {
        System.out.println("\n=== Resumen general ===");
        try (Statement st = db.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*), MIN(precio), AVG(precio), MAX(precio) FROM items")) {
            if (rs.next()) {
                System.out.printf("Productos: %d | mín: %.2f | prom: %.2f | mediana: %.2f | máx: %.2f%n",
                        rs.getInt(1), rs.getDouble(2), rs.getDouble(3), mediana(), rs.getDouble(4));
            }
        }
    }

    public void masBaratos(int n) throws SQLException {
        System.out.println("\n=== Los " + n + " más baratos ===");
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT titulo, precio, moneda FROM items ORDER BY precio LIMIT ?")) {
            ps.setInt(1, n);
            ResultSet rs = ps.executeQuery();
            while (rs.next())
                System.out.printf("  %-45s %8.2f %s%n", rs.getString(1), rs.getDouble(2), rs.getString(3));
        }
    }

    public void porVendedor(int n) throws SQLException {
        System.out.println("\n=== Vendedores con más publicaciones ===");
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT vendedor_id, COUNT(*), AVG(precio) FROM items " +
                        "GROUP BY vendedor_id ORDER BY COUNT(*) DESC LIMIT ?")) {
            ps.setInt(1, n);
            ResultSet rs = ps.executeQuery();
            while (rs.next())
                System.out.printf("  vendedor %-12d %3d publicaciones | precio medio %.2f%n",
                        rs.getLong(1), rs.getInt(2), rs.getDouble(3));
        }
    }

    private double medianaDe(String consulta) throws SQLException {
        List<Double> v = new ArrayList<>();
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT precio FROM items WHERE consulta = ? ORDER BY precio")) {
            ps.setString(1, consulta);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) v.add(rs.getDouble(1));
        }
        if (v.isEmpty()) return 0;
        int n = v.size();
        return n % 2 == 1 ? v.get(n / 2) : (v.get(n / 2 - 1) + v.get(n / 2)) / 2;
    }

    /** Atípico = menos de 50% o más de 200% de la mediana de su propio grupo. */
    public void atipicos() throws SQLException {
        System.out.println("\n=== Precios atípicos por grupo (<50% o >200% de la mediana) ===");
        List<String> grupos = new ArrayList<>();
        try (Statement st = db.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT DISTINCT consulta FROM items WHERE consulta IS NOT NULL")) {
            while (rs.next()) grupos.add(rs.getString(1));
        }
        for (String g : grupos) {
            double med = medianaDe(g);
            System.out.printf("  [%s] mediana %.2f%n", g, med);
            try (PreparedStatement ps = db.prepareStatement(
                    "SELECT titulo, precio FROM items WHERE consulta = ? " +
                            "AND (precio < ? OR precio > ?) ORDER BY precio")) {
                ps.setString(1, g);
                ps.setDouble(2, med * 0.5);
                ps.setDouble(3, med * 2);
                ResultSet rs = ps.executeQuery();
                boolean alguno = false;
                while (rs.next()) {
                    alguno = true;
                    System.out.printf("      %-42s %9.2f%n", rs.getString(1), rs.getDouble(2));
                }
                if (!alguno) System.out.println("      (ninguno)");
            }
        }
    }

    public void cambiosDePrecio() throws SQLException {
        System.out.println("\n=== Productos con cambios de precio ===");
        try (Statement st = db.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT i.titulo, " +
                             "(SELECT precio FROM precios WHERE id = p.id ORDER BY fecha ASC LIMIT 1), " +
                             "(SELECT precio FROM precios WHERE id = p.id ORDER BY fecha DESC LIMIT 1), " +
                             "COUNT(*) " +
                             "FROM precios p JOIN items i ON i.id = p.id " +
                             "GROUP BY p.id HAVING MIN(p.precio) <> MAX(p.precio)")) {
            boolean alguno = false;
            while (rs.next()) {
                alguno = true;
                double ini = rs.getDouble(2), fin = rs.getDouble(3);
                System.out.printf("  %-40s %.2f -> %.2f (%+.1f%%, %d registros)%n",
                        rs.getString(1), ini, fin, (fin - ini) / ini * 100, rs.getInt(4));
            }
            if (!alguno) System.out.println("  (todavía no hay cambios registrados)");
        }
    }
}
