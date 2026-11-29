package ar.tracker;

import java.util.List;

public class Spider {
    private static final long PAUSA_MS = 500;

    private final FuenteProductos fuente;
    private final Storage db;
    private final int maxPaginas;

    public Spider(FuenteProductos fuente, Storage db) { this(fuente, db, 20); }

    public Spider(FuenteProductos fuente, Storage db, int maxPaginas) {
        this.fuente = fuente;
        this.db = db;
        this.maxPaginas = maxPaginas;
    }

    public int buscarPalabra(String consulta) throws Exception {
        int total = 0;
        for (int pag = 0; pag < maxPaginas; pag++) {
            List<Producto> lote = fuente.buscar(consulta, pag);
            if (lote.isEmpty()) break;
            for (Producto p : lote) {
                db.guardar(p, p.categoria() != null ? p.categoria() : consulta);
                db.asociar(consulta, p.id());
            }
            total += lote.size();
            Thread.sleep(PAUSA_MS);
        }
        return total;
    }
}