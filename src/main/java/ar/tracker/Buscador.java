package ar.tracker;

import java.text.Normalizer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class Buscador {
    public enum Estado { LISTO, EN_COLA, TRABAJANDO, ERROR, OCUPADO, SIN_CREDENCIALES }

    private static final long VIGENCIA_MS = 30 * 60 * 1000L;   // no repetir la misma búsqueda antes de 30 min
    private static final int PAGINAS = 2;
    private static final int MAX_PENDIENTES = 5;

    private final String dbArchivo;
    private final MlClient ml;   // null si faltan credenciales
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "buscador");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Long> ultima = new ConcurrentHashMap<>();
    private final Map<String, Estado> estados = new ConcurrentHashMap<>();
    private final AtomicInteger pendientes = new AtomicInteger();

    public Buscador(String dbArchivo, MlClient ml) {

        this.dbArchivo = dbArchivo;
        this.ml = ml;
    }

    public static String normalizar(String s) { return Texto.clave(s); }

    public synchronized Estado solicitar(String q) {
        if (ml == null) return Estado.SIN_CREDENCIALES;
        Estado actual = estados.get(q);
        if (actual == Estado.EN_COLA || actual == Estado.TRABAJANDO) return actual;
        Long t = ultima.get(q);
        if (t != null && System.currentTimeMillis() - t < VIGENCIA_MS) return Estado.LISTO;
        if (pendientes.get() >= MAX_PENDIENTES) return Estado.OCUPADO;

        if (ultima.size() > 5000) ultima.clear();
        if (estados.size() > 5000)
            estados.values().removeIf(e -> e != Estado.EN_COLA && e != Estado.TRABAJANDO);

        pendientes.incrementAndGet();
        estados.put(q, Estado.EN_COLA);
        worker.submit(() -> ejecutar(q));
        return Estado.EN_COLA;
    }

    private void ejecutar(String q) {
        estados.put(q, Estado.TRABAJANDO);
        long inicio = System.currentTimeMillis();
        try (Storage db = new Storage(dbArchivo)) {
            int n = new Spider(new MercadoLibreFuente(ml), db, PAGINAS).buscarPalabra(q);
            ultima.put(q, System.currentTimeMillis());
            estados.put(q, Estado.LISTO);
            System.out.println("[buscador] solicitud '" + q + "'");
            System.out.println("[buscador] '" + q + "': " + n + " publicaciones en "
                    + (System.currentTimeMillis() - inicio) / 1000 + " s");
        } catch (Exception e) {
            System.err.println("[buscador] '" + q + "': " + e.getMessage());
            estados.put(q, Estado.ERROR);
        } finally {
            pendientes.decrementAndGet();
        }
    }

    public Estado estadoDe(String q) {
        Estado e = estados.get(q);
        return e != null ? e : Estado.LISTO;
    }

}