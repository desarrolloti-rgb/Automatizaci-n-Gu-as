package com.calimport.guias.service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.calimport.guias.model.EnvioPortal;
import com.calimport.guias.repository.EnvioPortalRepository;

/**
 * Guarda el informe de envíos que el lector baja del portal de un transportista externo (el "Reporte
 * envios completo" de Samex): una fila por envío, que se refresca en cada corrida.
 *
 * <p>Es el primer paso de la asociación por folio (plan {@code asociacion-envios-samex}): de los
 * números de documento de cada envío sale el folio de la GD que después se busca en SAP. Acá solo
 * se guarda; no se toca ninguna guía.
 *
 * <p>Cada fila se valida por separado: una mala se descarta con su motivo y el resto se guarda, para
 * que un cambio en una columna del portal no deje sin leer todo el informe.
 */
@Service
public class InformeEnviosService {

    private static final Logger log = LoggerFactory.getLogger(InformeEnviosService.class);

    /**
     * El número de envío, y también cada número de documento: dígitos, letras y guion, como en
     * {@code EnviosExternosService.fijarNumero}. Más adelante se usan para buscar en SAP y en el
     * portal, así que lo que no calza no se guarda.
     */
    private static final Pattern NUMERO = Pattern.compile("[A-Za-z0-9-]{1,30}");

    /** El largo de la columna {@code documentos}: no se guarda un documento que no cabe entero. */
    private static final int LARGO_DOCUMENTOS = 500;

    private final EnvioPortalRepository repository;

    public InformeEnviosService(EnvioPortalRepository repository) {
        this.repository = repository;
    }

    /**
     * Un envío del informe, con solo las columnas que la app usa. Las fechas llegan como texto ISO
     * ("2026-11-24T18:21:43Z") y se leen acá, fila por fila: una ilegible descarta esa fila, no el
     * informe completo.
     *
     * @param numero el número de envío ("N° OT").
     * @param agenciaOrigen la agencia del transportista que lo recibió (SANTIAGO, CONCEPCION…).
     * @param referencia la primera referencia ("CLIENTE FINAL", "TRASLADO SUCURSAL").
     * @param documentos los números de las columnas de documentos (DOC 1, DOC 2, DOC 3, OTROS).
     * @param fechaEntrega null mientras no se entregue.
     */
    public record FilaInforme(String numero, String fechaEmision, String agenciaOrigen, String comunaDestino,
                              String servicio, String referencia, List<String> documentos,
                              String estadoPortal, String fechaEntrega, Integer bultos) {
    }

    /**
     * Una fila que no se guardó.
     *
     * @param envio su número, o "fila N" (desde 1) si el número no sirve: no se repite lo que vino.
     */
    public record Descartado(String envio, String motivo) {
    }

    /**
     * @param recibidos los envíos guardados (nuevos o refrescados).
     * @param nuevos los que no estaban.
     * @param numeros los números de los envíos guardados: los que trae este informe. Solo de esos el
     *     estado es de hoy (revisión R-06).
     */
    public record InformeRecibido(int recibidos, int nuevos, List<Descartado> descartados, List<String> numeros) {
    }

    /** Una fila que pasó la validación, con las fechas ya leídas. */
    private record Valida(FilaInforme fila, Instant emision, Instant entrega, List<String> documentos) {
    }

    @Transactional
    public InformeRecibido recibir(String transportista, List<FilaInforme> filas, Instant ahora) {
        if (filas == null || filas.isEmpty()) {
            return new InformeRecibido(0, 0, List.of(), List.of());
        }
        // Si un envío viene dos veces en el mismo informe, queda la última fila.
        Map<String, Valida> validas = new LinkedHashMap<>();
        List<Descartado> descartados = new ArrayList<>();
        for (int i = 0; i < filas.size(); i++) {
            FilaInforme fila = filas.get(i);
            String numero = fila == null || fila.numero() == null ? "" : fila.numero().strip();
            if (!NUMERO.matcher(numero).matches()) {
                descartados.add(new Descartado("fila " + (i + 1), "sin número de envío válido"));
                continue;
            }
            String motivo = motivoParaDescartar(fila);
            if (motivo != null) {
                descartados.add(new Descartado(numero, motivo));
                continue;
            }
            validas.put(numero, new Valida(fila, instante(fila.fechaEmision()), instante(fila.fechaEntrega()),
                    documentosValidos(fila.documentos())));
        }

        Map<String, EnvioPortal> guardados = validas.isEmpty() ? Map.of()
                : repository.findByTransportistaAndNumeroIn(transportista, validas.keySet()).stream()
                        .collect(Collectors.toMap(EnvioPortal::getNumero, Function.identity()));
        int nuevos = 0;
        for (Map.Entry<String, Valida> entrada : validas.entrySet()) {
            EnvioPortal envio = guardados.get(entrada.getKey());
            if (envio == null) {
                envio = new EnvioPortal(transportista, entrada.getKey(), ahora);
                nuevos++;
            }
            aplicar(envio, entrada.getValue());
            envio.setUltimaVez(ahora);
            repository.save(envio);
        }

        // Sin datos de clientes: el número de envío y el motivo.
        log.info("Informe de {}: {} envios guardados ({} nuevos), {} descartados", transportista,
                validas.size(), nuevos, descartados.size());
        if (!descartados.isEmpty()) {
            log.warn("Informe de {}: filas descartadas {}", transportista, descartados);
        }
        return new InformeRecibido(validas.size(), nuevos, descartados, List.copyOf(validas.keySet()));
    }

    /** Por qué no se guarda una fila con número válido; null si se guarda. */
    private static String motivoParaDescartar(FilaInforme fila) {
        if (instante(fila.fechaEmision()) == null) {
            return "fecha de emisión ilegible o vacía";
        }
        if (fila.fechaEntrega() != null && !fila.fechaEntrega().isBlank() && instante(fila.fechaEntrega()) == null) {
            return "fecha de entrega ilegible";
        }
        if (fila.bultos() != null && fila.bultos() < 0) {
            return "bultos negativos";
        }
        return null;
    }

    private static void aplicar(EnvioPortal envio, Valida valida) {
        FilaInforme fila = valida.fila();
        envio.setFechaEmision(valida.emision());
        envio.setAgenciaOrigen(recortar(fila.agenciaOrigen(), 100));
        envio.setComunaDestino(recortar(fila.comunaDestino(), 100));
        envio.setServicio(recortar(fila.servicio(), 100));
        envio.setReferencia(recortar(fila.referencia(), 200));
        envio.setDocumentos(valida.documentos());
        envio.setEstadoPortal(recortar(fila.estadoPortal(), 200));
        envio.setFechaEntrega(valida.entrega());
        envio.setBultos(fila.bultos());
    }

    /**
     * Los números de documento que sirven, sin repetir y en su orden. Lo que no es un número (texto
     * con comillas, espacios) se deja fuera: esta columna se lee después para buscar en SAP.
     */
    static List<String> documentosValidos(List<String> documentos) {
        List<String> validos = new ArrayList<>();
        int largo = 0;
        for (String documento : documentos == null ? List.<String>of() : documentos) {
            String limpio = documento == null ? "" : documento.strip();
            if (!NUMERO.matcher(limpio).matches() || validos.contains(limpio)) {
                continue;
            }
            int conSeparador = largo + (validos.isEmpty() ? 0 : 2) + limpio.length();
            if (conSeparador > LARGO_DOCUMENTOS) {
                break;
            }
            validos.add(limpio);
            largo = conSeparador;
        }
        return validos;
    }

    /** Un instante ISO con zona ("2026-11-24T18:21:43Z" o con "-03:00"); null si no se puede leer. */
    private static Instant instante(String texto) {
        if (texto == null || texto.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(texto.strip()).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** Un texto del portal más largo que su columna haría fallar el informe entero: se corta. */
    private static String recortar(String texto, int largo) {
        if (texto == null || texto.isBlank()) {
            return null;
        }
        String limpio = texto.strip();
        return limpio.length() <= largo ? limpio : limpio.substring(0, largo);
    }
}
