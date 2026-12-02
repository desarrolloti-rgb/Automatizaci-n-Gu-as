package com.calimport.guias.service;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.model.EnvioPortal;

/**
 * Las reglas que deciden a qué GD corresponde un envío del informe de un transportista externo (D-05
 * del plan {@code asociacion-envios-samex}). Lógica pura: recibe el envío y lo que SAP dijo de sus
 * folios, y no consulta nada.
 *
 * <p>El jefe de bodega escribe el folio de la GD entre los números de documento del envío (en
 * noviembre de 2026, en 66 de 68 envíos a clientes), junto a la OC o el folio de la factura. Un
 * número que es el folio de una GD es la llave; la fecha y la comuna son los controles que impiden
 * que un folio mal tipeado, o una OC que coincide con el folio de una GD vieja, cierre otra guía:
 * <ol>
 *   <li>la agencia del transportista que lo recibió es de esta bodega;</li>
 *   <li>el número es el folio de <b>una sola</b> GD en SAP;</li>
 *   <li>la GD es del día del envío o de hasta {@value #DIAS_ANTES} días antes (en noviembre: de 0 a
 *       4);</li>
 *   <li>la comuna de destino aparece, como palabra completa, en la dirección o el pie de la GD.</li>
 * </ol>
 * Si falla la comuna, la decide bodega ({@link DecisionEnvio#PROPUESTA}). Que el mismo folio esté en
 * dos envíos lo mira {@code ClasificacionEnviosService}, que ve todos los envíos.
 */
public final class ClasificadorEnvios {

    /** Cuántos días antes del envío puede ser la GD. En noviembre de 2026 fueron de 0 a 4. */
    static final int DIAS_ANTES = 7;

    /** El envío se crea en Chile: su día se cuenta en Chile, como DocDate. */
    private static final ZoneId ZONA_CHILE = ZoneId.of("America/Santiago");

    /** Un número que puede ser un folio. La OC con letras ("OC175057") no lo es. */
    private static final Pattern FOLIO = Pattern.compile("\\d{1,10}");

    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    private ClasificadorEnvios() {
    }

    /**
     * Una GD de SAP que nombra un envío, con lo que las reglas necesitan.
     *
     * @param direccion la dirección de despacho, la de facturación y el pie juntos: la comuna puede
     *     estar en cualquiera.
     */
    public record GdCandidata(int docEntry, long folio, LocalDate fecha, String direccion) {
    }

    /**
     * @param motivo por qué no quedó en {@link DecisionEnvio#GUIA}; null si quedó.
     * @param folios los de las GD que sostienen la decisión, en orden; vacío si no hay.
     */
    public record Clasificacion(DecisionEnvio decision, String motivo, List<Long> folios) {
    }

    /**
     * Los números de documento que pueden ser folios, sin repetir y en su orden. {@code FolioNumber} es
     * un entero de 32 bits en SAP: un número más grande (una OC de 10 dígitos) no puede ser folio, y
     * preguntarlo haría fallar la consulta entera (revisión R-03 del plan asociacion-envios-samex).
     */
    public static List<Long> foliosCandidatos(List<String> documentos) {
        Set<Long> folios = new LinkedHashSet<>();
        for (String documento : documentos == null ? List.<String>of() : documentos) {
            String limpio = documento == null ? "" : documento.strip();
            if (FOLIO.matcher(limpio).matches()) {
                long folio = Long.parseLong(limpio);
                if (folio <= Integer.MAX_VALUE) {
                    folios.add(folio);
                }
            }
        }
        return List.copyOf(folios);
    }

    /** Si el transportista recibió el envío en una de las agencias de esta bodega. */
    public static boolean esDeAgencia(EnvioPortal envio, Collection<String> agencias) {
        String agencia = normalizar(envio.getAgenciaOrigen());
        return agencia != null && agencias.stream().map(ClasificadorEnvios::normalizar).anyMatch(agencia::equals);
    }

    public static Clasificacion clasificar(EnvioPortal envio, Map<Long, List<GdCandidata>> gdsPorFolio,
                                           Collection<String> agencias) {
        if (!esDeAgencia(envio, agencias)) {
            return new Clasificacion(DecisionEnvio.OTRA_AGENCIA, envio.getAgenciaOrigen() == null
                    ? "el transportista no dice en qué agencia lo recibió"
                    : "el transportista lo recibió en " + envio.getAgenciaOrigen(), List.of());
        }
        boolean traslado = esTraslado(envio);
        List<Long> candidatos = foliosCandidatos(envio.documentos());
        if (candidatos.isEmpty()) {
            return traslado ? new Clasificacion(DecisionEnvio.TRASLADO, null, List.of())
                    : new Clasificacion(DecisionEnvio.SIN_GUIA, "el envío no trae números de documento", List.of());
        }

        LocalDate dia = envio.getFechaEmision().atZone(ZONA_CHILE).toLocalDate();
        List<GdCandidata> sirven = new ArrayList<>();
        List<String> problemas = new ArrayList<>();
        boolean algunaGd = false;
        for (Long folio : candidatos) {
            List<GdCandidata> gds = gdsPorFolio.getOrDefault(folio, List.of());
            if (gds.isEmpty()) {
                continue;
            }
            algunaGd = true;
            String problema = gds.size() > 1
                    ? "el folio " + folio + " es de " + gds.size() + " guías en SAP"
                    : problemaDeFecha(gds.get(0), dia);
            if (problema == null) {
                sirven.add(gds.get(0));
            } else {
                problemas.add(problema);
            }
        }

        if (sirven.isEmpty()) {
            if (!algunaGd && traslado) {
                return new Clasificacion(DecisionEnvio.TRASLADO, null, List.of());
            }
            return new Clasificacion(DecisionEnvio.SIN_GUIA, algunaGd ? String.join("; ", problemas)
                    : "ningún número del envío es el folio de una GD ("
                            + candidatos.stream().map(String::valueOf).collect(Collectors.joining(", ")) + ")",
                    List.of());
        }

        // Una GD fuera de fecha junto a otra que sirve se ignora: suele ser una OC que coincide con
        // el folio de una GD vieja.
        List<Long> folios = sirven.stream().map(GdCandidata::folio).toList();
        String comuna = normalizar(envio.getComunaDestino());
        if (comuna == null) {
            return new Clasificacion(DecisionEnvio.PROPUESTA,
                    "el transportista no trae la comuna de destino: no se pudo comprobar", folios);
        }
        List<String> sinComuna = sirven.stream()
                .filter(gd -> !contienePalabras(normalizar(gd.direccion()), comuna))
                .map(gd -> String.valueOf(gd.folio()))
                .toList();
        if (!sinComuna.isEmpty()) {
            return new Clasificacion(DecisionEnvio.PROPUESTA, "la comuna del envío (" + comuna
                    + ") no aparece en la dirección de la GD folio " + String.join(", ", sinComuna), folios);
        }
        return new Clasificacion(DecisionEnvio.GUIA, null, folios);
    }

    /** Null si la GD es del día del envío o de hasta {@link #DIAS_ANTES} días antes. */
    private static String problemaDeFecha(GdCandidata gd, LocalDate dia) {
        if (gd.fecha() == null) {
            return "la GD folio " + gd.folio() + " no tiene fecha en SAP";
        }
        long antes = ChronoUnit.DAYS.between(gd.fecha(), dia);
        if (antes < 0) {
            return "la GD folio " + gd.folio() + " es del " + gd.fecha().format(FECHA) + ", " + dias(-antes)
                    + " después del envío";
        }
        if (antes > DIAS_ANTES) {
            return "la GD folio " + gd.folio() + " es del " + gd.fecha().format(FECHA) + ", " + dias(antes)
                    + " antes del envío";
        }
        return null;
    }

    private static String dias(long n) {
        return n + (n == 1 ? " día" : " días");
    }

    /** La primera referencia se escribe a mano: "TRASLADO SUCURSAL", "TRASLAADO SUCURSAL"… */
    private static boolean esTraslado(EnvioPortal envio) {
        String referencia = normalizar(envio.getReferencia());
        return referencia != null && referencia.contains("TRASL");
    }

    /** Si {@code palabras} aparece en {@code texto} como palabras completas: "PAINE" no está en "PAINEMAL". */
    private static boolean contienePalabras(String texto, String palabras) {
        return texto != null && (" " + texto + " ").contains(" " + palabras + " ");
    }

    /**
     * Mayúsculas, sin tildes y con todo lo que no es letra o número como un espacio: "Viña del Mar."
     * queda "VINA DEL MAR". Null si no queda nada.
     */
    static String normalizar(String texto) {
        if (texto == null) {
            return null;
        }
        String limpio = Normalizer.normalize(texto, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", " ")
                .strip();
        return limpio.isEmpty() ? null : limpio;
    }
}
