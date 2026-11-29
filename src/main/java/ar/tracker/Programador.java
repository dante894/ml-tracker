package ar.tracker;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class Programador {
    private static final int PAGINAS = 2;
    private static final long MINIMO_MINUTOS = 30;   // no consultar más seguido que esto

    public static void main(String[] args) {
        String id = System.getenv("ML_CLIENT_ID");
        String secret = System.getenv("ML_CLIENT_SECRET");
        if (id == null || secret == null) {
            System.err.println("Faltan ML_CLIENT_ID / ML_CLIENT_SECRET");
            System.exit(1);
        }
        if (args.length < 2) {
            System.err.println("Uso: Programador <horas> \"consulta 1\" \"consulta 2\" ...");
            System.err.println("Ejemplo: 6 \"motorola moto g06\"");
            System.exit(1);
        }

        long minutos;
        try {
            minutos = Math.max(MINIMO_MINUTOS, Math.round(Double.parseDouble(args[0]) * 60));
        } catch (NumberFormatException e) {
            System.err.println("El primer argumento son las horas entre ciclos (por ejemplo 6).");
            System.exit(1);
            return;
        }
        String[] consultas = Arrays.copyOfRange(args, 1, args.length);
        MlClient ml = new MlClient(id, secret);

        System.out.println("Rastreo cada " + (minutos / 60.0) + " h de: " + Arrays.toString(consultas));
        System.out.println("Detené con el cuadrado rojo.");

        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor();
        Runtime.getRuntime().addShutdownHook(new Thread(ex::shutdownNow));
        ex.scheduleWithFixedDelay(() -> ciclo(ml, consultas), 0, minutos, TimeUnit.MINUTES);
    }

    private static void ciclo(MlClient ml, String[] consultas) {
        System.out.println("\n[" + LocalDateTime.now() + "] Inicio de ciclo");
        // Se abre y cierra la base en cada ciclo para no dejarla bloqueada entre uno y otro
        try (Storage db = new Storage("ml.db")) {
            Spider spider = new Spider(new MercadoLibreFuente(ml), db, PAGINAS);
            for (String q : consultas) {
                try {
                    System.out.println("  [+] '" + q + "': " + spider.buscarPalabra(q) + " publicaciones");
                } catch (Exception e) {
                    // un error en una consulta no frena las demás
                    System.err.println("  [!] '" + q + "': " + e.getMessage());
                }
            }
            new Analisis(db.conexion()).cambiosDePrecio();
        } catch (Exception e) {
            // si no se captura, el programador deja de ejecutar los ciclos siguientes
            System.err.println("  [!] Ciclo falló: " + e.getMessage());
        }
    }
}