package ar.tracker;

import java.util.List;

public interface FuenteProductos {
    /** Devuelve una página de resultados; lista vacía = no hay más. */
    List<Producto> buscar(String consulta, int pagina) throws Exception;
}