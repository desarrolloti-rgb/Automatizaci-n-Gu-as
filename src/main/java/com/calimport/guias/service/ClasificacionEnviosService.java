package com.calimport.guias.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.model.EnvioPortal;
import com.calimport.guias.repository.EnvioPortalRepository;
import com.calimport.guias.sap.SapClient;
import com.calimport.guias.service.ClasificadorEnvios.Clasificacion;
import com.calimport.guias.service.ClasificadorEnvios.GdCandidata;

import tools.jackson.databind.JsonNode;

/**
 * Decide, para cada envío del informe de un transportista externo que todavía no tiene decisión, a
 * qué GD de SAP corresponde (A-05 del plan {@code asociacion-envios-samex}). Las reglas están en
 * {@link ClasificadorEnvios}; acá se buscan las GD en SAP, se mira si un folio está en dos envíos y
 * se guarda lo decidido en el envío. Todavía no se toca ninguna guía: eso viene después (A-06).
 *
 * <p>Corre después de guardar cada informe. Si SAP no responde, los envíos quedan sin decidir y se
 * retoman en el informe siguiente, sin lanzar: el lector no tiene por qué fallar por eso.
 */
@Service
public class ClasificacionEnviosService {

    private static final Logger log = LoggerFactory.getLogger(ClasificacionEnviosService.class);

    /**
     * Hasta qué antigüedad se busca un folio repetido en otro envío. La GD es de hasta una semana
     * antes del envío, así que dos envíos de la misma GD no pueden estar más lejos que esto.
     */
    private static final Duration VENTANA_REPETIDOS = Duration.ofDays(60);

    private final EnvioPortalRepository repository;
    private final SapClient sapClient;
    private final boolean udfEstadoLogistico;
    private final List<String> agencias;

    /**
     * @param agencias {@code guias.samex.agencias-origen}: las agencias del transportista cuyos envíos
     *     son de esta bodega. Los que recibió en otra son de otra sucursal y no se buscan en SAP.
     */
    public ClasificacionEnviosService(EnvioPortalRepository repository, SapClient sapClient,
                                      @Value("${guias.sap.udf-estado-logistico:false}") boolean udfEstadoLogistico,
                                      @Value("${guias.samex.agencias-origen:SANTIAGO}") List<String> agencias) {
        this.repository = repository;
        this.sapClient = sapClient;
        this.udfEstadoLogistico = udfEstadoLogistico;
        this.agencias = List.copyOf(agencias);
    }

    /**
     * @param porDecision cuántos envíos se decidieron en esta corrida, por decisión.
     * @param sinClasificar los que quedaron sin decidir porque SAP no respondió.
     */
    public record Clasificados(Map<DecisionEnvio, Integer> porDecision, int sinClasificar) {
    }

    /**
     * Decide los envíos sin decisión de este transportista. Un envío ya decidido no se vuelve a
     * consultar, salvo que un envío nuevo nombre la misma GD: entonces los dos pasan a propuesta.
     *
     * <p>No es transaccional a propósito: la consulta a SAP no tiene por qué tener una transacción
     * de la base abierta mientras espera.
     */
    public Clasificados clasificarPendientes(String transportista, Instant ahora) {
        List<EnvioPortal> pendientes = repository.findByTransportistaAndDecisionIsNullOrderByNumero(transportista);
        if (pendientes.isEmpty()) {
            return new Clasificados(Map.of(), 0);
        }
        Map<EnvioPortal, Clasificacion> decididos = new LinkedHashMap<>();
        List<EnvioPortal> porBuscar = new ArrayList<>();
        for (EnvioPortal envio : pendientes) {
            if (ClasificadorEnvios.esDeAgencia(envio, agencias)) {
                porBuscar.add(envio);
            } else {
                decididos.put(envio, ClasificadorEnvios.clasificar(envio, Map.of(), agencias));
            }
        }

        int sinClasificar = 0;
        if (!porBuscar.isEmpty()) {
            Map<Long, List<GdCandidata>> gds = new HashMap<>();
            Set<EnvioPortal> sinRespuesta = buscarEnSap(transportista, porBuscar, gds);
            sinClasificar = sinRespuesta.size();
            porBuscar.stream().filter(envio -> !sinRespuesta.contains(envio))
                    .forEach(envio -> decididos.put(envio, ClasificadorEnvios.clasificar(envio, gds, agencias)));
        }

        List<EnvioPortal> cambiados = marcarFoliosRepetidos(transportista, decididos, ahora);
        decididos.forEach((envio, c) -> envio.decidir(c.decision(), c.motivo(), c.folios(), ahora));
        List<EnvioPortal> guardar = new ArrayList<>(decididos.keySet());
        guardar.addAll(cambiados);
        repository.saveAll(guardar);

        Map<DecisionEnvio, Integer> porDecision = new EnumMap<>(DecisionEnvio.class);
        decididos.values().forEach(c -> porDecision.merge(c.decision(), 1, Integer::sum));
        // Sin datos de clientes: cuántos de cada decisión.
        log.info("Envios de {} clasificados: {}{}{}", transportista, porDecision,
                sinClasificar > 0 ? ", sin clasificar por SAP: " + sinClasificar : "",
                cambiados.isEmpty() ? "" : ", pasados a propuesta por un folio repetido: " + cambiados.size());
        return new Clasificados(porDecision, sinClasificar);
    }

    /** Folios por consulta a SAP, como en {@code SapClient}: los envíos se agrupan hasta llegar a esto. */
    private static final int FOLIOS_POR_LOTE = 15;

    /**
     * Busca en SAP las GD de los folios de esos envíos y las deja en {@code gds}, por folio. Devuelve
     * los envíos que no se pudieron buscar: quedan para el informe siguiente (revisión R-03).
     *
     * <ul>
     *   <li>Si SAP <b>rechaza</b> un lote (4xx), se repetiría en cada corrida: se busca envío por envío y
     *       solo queda pendiente el que la hace fallar.</li>
     *   <li>Si SAP <b>no responde</b> (caído, sesión rechazada, una respuesta rara), insistir envío por
     *       envío solo alarga la corrida: queda pendiente todo lo que falta.</li>
     * </ul>
     */
    private Set<EnvioPortal> buscarEnSap(String transportista, List<EnvioPortal> envios,
                                         Map<Long, List<GdCandidata>> gds) {
        Set<EnvioPortal> sinRespuesta = new LinkedHashSet<>();
        RuntimeException caida = null;
        for (List<EnvioPortal> lote : lotes(envios)) {
            if (caida != null) {
                sinRespuesta.addAll(lote);
                continue;
            }
            try {
                agregar(gds, consultar(lote));
            } catch (HttpClientErrorException rechazo) {
                for (EnvioPortal envio : lote) {
                    if (caida != null) {
                        sinRespuesta.add(envio);
                        continue;
                    }
                    try {
                        agregar(gds, consultar(List.of(envio)));
                    } catch (HttpClientErrorException deEste) {
                        sinRespuesta.add(envio);
                        log.warn("SAP rechazo la busqueda de las GD del envio {} de {} ({}); queda para el informe "
                                + "siguiente", envio.getNumero(), transportista, deEste.getStatusCode());
                    } catch (RuntimeException e) {
                        caida = e;
                        sinRespuesta.add(envio);
                    }
                }
            } catch (RuntimeException e) {
                caida = e;
                sinRespuesta.addAll(lote);
            }
        }
        if (caida != null) {
            log.warn("No se pudieron buscar en SAP las GD de {} envios de {} ({}: {}); quedan para el informe "
                    + "siguiente", sinRespuesta.size(), transportista, caida.getClass().getSimpleName(), caida.getMessage());
        }
        return sinRespuesta;
    }

    /** Los envíos agrupados para que cada consulta lleve hasta {@link #FOLIOS_POR_LOTE} folios. */
    private static List<List<EnvioPortal>> lotes(List<EnvioPortal> envios) {
        List<List<EnvioPortal>> lotes = new ArrayList<>();
        List<EnvioPortal> actual = new ArrayList<>();
        int folios = 0;
        for (EnvioPortal envio : envios) {
            int suyos = ClasificadorEnvios.foliosCandidatos(envio.documentos()).size();
            if (!actual.isEmpty() && folios + suyos > FOLIOS_POR_LOTE) {
                lotes.add(actual);
                actual = new ArrayList<>();
                folios = 0;
            }
            actual.add(envio);
            folios += suyos;
        }
        if (!actual.isEmpty()) {
            lotes.add(actual);
        }
        return lotes;
    }

    private List<JsonNode> consultar(List<EnvioPortal> envios) {
        Set<Long> folios = new LinkedHashSet<>();
        envios.forEach(envio -> folios.addAll(ClasificadorEnvios.foliosCandidatos(envio.documentos())));
        return folios.isEmpty() ? List.of() : sapClient.fetchGuiasPorFolio(folios, udfEstadoLogistico);
    }

    private static void agregar(Map<Long, List<GdCandidata>> gds, List<JsonNode> filas) {
        for (JsonNode fila : filas) {
            GdCandidata gd = candidata(fila);
            if (gd != null) {
                gds.computeIfAbsent(gd.folio(), f -> new ArrayList<>()).add(gd);
            }
        }
    }

    /**
     * Una fila de DeliveryNotes como GD candidata; null si no sirve: sin folio, o el documento de
     * anulación que SAP crea al anular ({@code CancelStatus} distinto de {@code csNo}), que la
     * consulta no saca porque trae {@code Cancelled = tNO}. Igual que en la sincronización.
     */
    private static GdCandidata candidata(JsonNode fila) {
        String cancelacion = texto(fila, "CancelStatus");
        if (!fila.hasNonNull("FolioNumber") || !fila.hasNonNull("DocEntry")
                || (!cancelacion.isEmpty() && !"csNo".equals(cancelacion))) {
            return null;
        }
        String direccion = String.join(" ", texto(fila, "Address"), texto(fila, "Address2"),
                texto(fila, "ClosingRemarks"));
        return new GdCandidata(fila.get("DocEntry").asInt(), fila.get("FolioNumber").asLong(),
                fecha(texto(fila, "DocDate")), direccion);
    }

    /** DocDate llega como "2026-11-24" o "2026-11-24T00:00:00Z": la fecha son los diez primeros. */
    private static LocalDate fecha(String texto) {
        if (texto.length() < 10) {
            return null;
        }
        try {
            return LocalDate.parse(texto.substring(0, 10));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String texto(JsonNode fila, String campo) {
        return fila.hasNonNull(campo) ? fila.get(campo).asText("").trim() : "";
    }

    /**
     * Si un folio está en dos envíos, ninguno se asocia solo: los dos quedan como propuesta y decide
     * bodega. Mira los envíos de esta corrida y los ya decididos de los últimos
     * {@link #VENTANA_REPETIDOS}. Cambia en el lugar la clasificación de los de esta corrida y
     * devuelve los ya decididos que pasaron de {@link DecisionEnvio#GUIA} a propuesta.
     *
     * <p>Si ese envío anterior ya quedó asociado a su guía, pasarlo a propuesta no deshace la
     * asociación: eso lo resuelve la etapa que asocia (A-06).
     */
    private List<EnvioPortal> marcarFoliosRepetidos(String transportista, Map<EnvioPortal, Clasificacion> decididos,
                                                    Instant ahora) {
        List<EnvioPortal> anteriores = repository.findByTransportistaAndFoliosGdIsNotNullAndFechaEmisionAfter(
                transportista, ahora.minus(VENTANA_REPETIDOS)).stream()
                .filter(e -> !decididos.containsKey(e) && nombraUnaGd(e.getDecision()))
                .toList();
        Map<Long, Set<String>> enviosPorFolio = new HashMap<>();
        anteriores.forEach(e -> e.foliosGd().forEach(f ->
                enviosPorFolio.computeIfAbsent(f, k -> new TreeSet<>()).add(e.getNumero())));
        decididos.forEach((e, c) -> {
            if (nombraUnaGd(c.decision())) {
                c.folios().forEach(f -> enviosPorFolio.computeIfAbsent(f, k -> new TreeSet<>()).add(e.getNumero()));
            }
        });

        decididos.replaceAll((envio, c) -> {
            String repetidos = nombraUnaGd(c.decision()) ? repetidos(envio.getNumero(), c.folios(), enviosPorFolio) : null;
            return repetidos == null ? c : new Clasificacion(DecisionEnvio.PROPUESTA, repetidos, c.folios());
        });
        List<EnvioPortal> cambiados = new ArrayList<>();
        for (EnvioPortal anterior : anteriores) {
            String repetidos = repetidos(anterior.getNumero(), anterior.foliosGd(), enviosPorFolio);
            if (repetidos != null && anterior.getDecision() == DecisionEnvio.GUIA) {
                anterior.decidir(DecisionEnvio.PROPUESTA, repetidos, anterior.foliosGd(), ahora);
                cambiados.add(anterior);
            }
        }
        return cambiados;
    }

    private static boolean nombraUnaGd(DecisionEnvio decision) {
        return decision == DecisionEnvio.GUIA || decision == DecisionEnvio.PROPUESTA;
    }

    /** "el folio 312104 también está en el envío 999905776116"; null si ningún folio se repite. */
    private static String repetidos(String numero, List<Long> folios, Map<Long, Set<String>> enviosPorFolio) {
        List<String> partes = new ArrayList<>();
        for (Long folio : folios) {
            List<String> otros = enviosPorFolio.getOrDefault(folio, Set.of()).stream()
                    .filter(otro -> !otro.equals(numero)).toList();
            if (!otros.isEmpty()) {
                partes.add("el folio " + folio + " también está en el envío " + String.join(", ", otros));
            }
        }
        return partes.isEmpty() ? null : String.join("; ", partes);
    }
}
