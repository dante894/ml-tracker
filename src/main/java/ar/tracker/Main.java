package ar.tracker;

public class Main {
    public static void main(String[] args) throws Exception {
        String id = System.getenv("ML_CLIENT_ID");
        String secret = System.getenv("ML_CLIENT_SECRET");
        if (id == null || secret == null) {
            System.err.println("Faltan ML_CLIENT_ID / ML_CLIENT_SECRET");
            System.exit(1);
        }
        String[] consultas = args.length > 0 ? args : new String[]{"casco moto"};

        try (Storage db = new Storage("ml.db")) {
            Spider spider = new Spider(new MercadoLibreFuente(new MlClient(id, secret)), db, 3);
            for (String q : consultas) {
                System.out.println("[+] '" + q + "': " + spider.buscarPalabra(q) + " publicaciones");
            }
            Analisis an = new Analisis(db.conexion());
            an.resumen();
            an.masBaratos(5);
            an.porVendedor(5);
            an.atipicos();
            an.cambiosDePrecio();
        }
    }
}