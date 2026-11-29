package ar.tracker;

import java.text.Normalizer;

public final class Texto {
    private Texto() { }

    /** Minúsculas, sin tildes, solo letras y dígitos separados por espacios simples. */
    public static String normalizar(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s.toLowerCase(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.replaceAll("[^a-z0-9]+", " ").trim();
    }

    /** Clave de una búsqueda: normalizada y de largo acotado. */
    public static String clave(String s) {
        String n = normalizar(s);
        return n.length() > 60 ? n.substring(0, 60).trim() : n;
    }
}