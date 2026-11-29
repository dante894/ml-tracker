package ar.tracker;

public record Producto(String id, String titulo, double precio, String moneda,
                       String condicion, long vendedorId, String provincia,
                       String ciudad, int vendidos, String link, String categoria,
                       String imagen, String marca, double rating) {}