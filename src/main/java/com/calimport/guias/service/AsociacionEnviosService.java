package com.calimport.guias.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.model.EnvioExterno;
import com.calimport.guias.model.EnvioPortal;
import com.calimport.guias.model.EstadoGuia;
import com.calimport.guias.model.Guia;
import com.calimport.guias.model.ResultadoEnvio;
import com.calimport.guias.repository.EnvioExternoRepository;
import com.calimport.guias.repository.EnvioPortalRepository;
import com.calimport.guias.repository.GuiaRepository;
import com.calimport.guias.sap.SapClient;
import com.calimport.guias.utils.ApiException;

import tools.jackson.databind.JsonNode;

/**
 * Trae a la app la GD de cada envío que A-05 dejó en {@link DecisionEnvio#GUIA}, la marca con el
 * transportista y la asocia al envío (A-06 del plan {@code asociacion-envios-samex}). También refresca
 * el estado y la fecha de entrega de las guías ya asociadas, y dice qué PDF faltan.
 *
 * <p>Va detrás de {@code guias.samex.importar} ({@code GUIAS_SAMEX_IMPORTAR}, apagado por defecto):
 * traer GD de otras series y escribirles T en SAP es nuevo, y primero se mira en sombra lo que haría
 * (la decisión de A-05 queda anotada igual).
 *
 * <p>Lo que no se puede asociar sin pisar algo pasa a {@link DecisionEnvio#PROPUESTA} con el motivo,
 * para que lo vea bodega: la guía la lleva un repartidor u otro transportista, ya se resolvió, ya
 * tiene otro envío, o en SAP la tomó alguien sin pasar por la app. Un envío con varias guías se asocia
 * entero, o va entero a propuesta (A-06b). Si SAP no responde, no lanza: se intenta en el informe
 * siguiente.
 */
@Service
public class AsociacionEnviosService {

    private static final Logger log = LoggerFactory.getLogger(AsociacionEnviosService.class);

    /** Cuánto hacia atrás se miran los envíos: la misma ventana que los folios repetidos (A-05). */
    private static final Duration VENTANA = Duration.ofDays(60);

    private final EnvioPortalRepository envioPortalRepository;
    private final EnvioExternoRepository envioExternoRepository;
    private final GuiaRepository guiaRepository;
    private final GuiaService guiaService;
    private final GuiaSyncService guiaSyncService;
    private final EnviosExternosService enviosExternos;
    private final SapClient sapClient;
    private final boolean importar;
    private final boolean udfEstadoLogistico;

    public AsociacionEnviosService(EnvioPortalRepository envioPortalRepository,
                                   EnvioExternoRepository envioExternoRepository, GuiaRepository guiaRepository,
                                   GuiaService guiaService, GuiaSyncService guiaSyncService,
                                   EnviosExternosService enviosExternos, SapClient sapClient,
                                   @Value("${guias.samex.importar:false}") boolean importar,
                                   @Value("${guias.sap.udf-estado-logistico:false}") boolean udfEstadoLogistico) {
        this.envioPortalRepository = envioPortalRepository;
        this.envioExternoRepository = envioExternoRepository;
        this.guiaRepository = guiaRepository;
        this.guiaService = guiaService;
        this.guiaSyncService = guiaSyncService;
        this.enviosExternos = enviosExternos;
        this.sapClient = sapClient;
        this.importar = importar;
        this.udfEstadoLogistico = udfEstadoLogistico;
    }

    /**
     * @param encendida si {@code guias.samex.importar} está encendido; apagado no se hizo nada.
     * @param asociadas las guías que quedaron asociadas a su envío en esta corrida.
     * @param importadas las que no estaban en la app y se trajeron de SAP.
     * @param aPropuesta los envíos que pasaron a propuesta para que decida bodega.
     * @param necesitanEvidencia los envíos asociados, entregados y sin PDF: el lector los baja.
     */
    public record Asociacion(boolean encendida, int asociadas, int importadas, int aPropuesta,
                             List<String> necesitanEvidencia) {
    }

    /**
     * No es transaccional, como la clasificación: la consulta a SAP no espera con la base tomada.
     *
     * @param delInforme los números de envío que trajo el informe de esta corrida: solo de esos el
     *     estado y la fecha de entrega guardados son de hoy (revisión R-06).
     */
    public Asociacion asociar(String transportista, Collection<String> delInforme, Instant ahora) {
        if (!importar) {
            return new Asociacion(false, 0, 0, 0, List.of());
        }
        Set<String> deHoy = delInforme == null ? Set.of() : Set.copyOf(delInforme);
        List<EnvioPortal> ventana = envioPortalRepository
                .findByTransportistaAndFechaEmisionAfterOrderByNumero(transportista, ahora.minus(VENTANA));
        if (ventana.isEmpty()) {
            return new Asociacion(true, 0, 0, 0, List.of());
        }
        Map<String, List<EnvioExterno>> asociados = envioExternoRepository
                .findByTransportistaAndNumeroIn(transportista, ventana.stream().map(EnvioPortal::getNumero).toList())
                .stream()
                .filter(s -> s.getResultado() == ResultadoEnvio.ASOCIADO)
                .collect(Collectors.groupingBy(EnvioExterno::getNumero));

        Set<String> necesitan = new LinkedHashSet<>();
        // Las ya asociadas se refrescan aunque su envío haya pasado después a propuesta (un folio
        // repetido, A-05): eso no deshace la asociación que ya estaba. Solo las que vinieron en este
        // informe: de las demás, lo guardado es una foto vieja que pisaría lo que dejó la búsqueda
        // por número.
        for (EnvioPortal envio : ventana) {
            if (!deHoy.contains(envio.getNumero())) {
                continue;
            }
            for (EnvioExterno seguimiento : asociados.getOrDefault(envio.getNumero(), List.of())) {
                try {
                    if (asociarEnLaApp(transportista, seguimiento.getGuiaId(), envio, ahora)) {
                        necesitan.add(envio.getNumero());
                    }
                } catch (RuntimeException e) {
                    anotarError(transportista, envio, e);
                }
            }
        }

        // Un envío está resuelto cuando todos sus folios tienen su guía asociada a él. Que otra guía
        // tenga el número no alcanza: puede ser una que el envío no nombra (bodega se lo fijó), y
        // entonces la GD del envío tiene que ir a propuesta, no quedar ignorada.
        List<EnvioPortal> porAsociar = ventana.stream()
                .filter(e -> e.getDecision() == DecisionEnvio.GUIA)
                .filter(e -> !asociados.getOrDefault(e.getNumero(), List.of()).stream()
                        .map(EnvioExterno::getFolio).toList().containsAll(e.foliosGd()))
                .toList();
        Resultado resultado = new Resultado();
        if (!porAsociar.isEmpty()) {
            Map<Long, List<JsonNode>> gds = buscarEnSap(transportista, porAsociar);
            if (gds != null) {
                for (EnvioPortal envio : porAsociar) {
                    try {
                        asociarEnvio(transportista, envio, gds, ahora, resultado, necesitan);
                    } catch (RuntimeException e) {
                        anotarError(transportista, envio, e);
                    }
                }
            }
        }
        envioPortalRepository.saveAll(resultado.cambiados);

        // Sin datos de clientes: cuántas de cada cosa.
        log.info("Asociacion de {}: {} guias asociadas ({} traidas de SAP), {} envios a propuesta, {} PDF por bajar",
                transportista, resultado.asociadas, resultado.importadas, resultado.cambiados.size(), necesitan.size());
        return new Asociacion(true, resultado.asociadas, resultado.importadas, resultado.cambiados.size(),
                List.copyOf(necesitan));
    }

    /**
     * Un envío que falla (la base rechazó un insert, SAP no respondió al avisar) no corta la corrida
     * ni se pierde lo demás: queda como estaba y se intenta en el informe siguiente (revisión R-04).
     */
    private static void anotarError(String transportista, EnvioPortal envio, RuntimeException e) {
        log.warn("No se pudo asociar el envio {} de {} ({}: {}); queda para el informe siguiente",
                envio.getNumero(), transportista, e.getClass().getSimpleName(), e.getMessage());
    }

    /** Lo que va pasando en una corrida. */
    private static final class Resultado {
        private int asociadas;
        private int importadas;
        private final List<EnvioPortal> cambiados = new ArrayList<>();

        void aPropuesta(EnvioPortal envio, String motivo, Instant ahora) {
            envio.decidir(DecisionEnvio.PROPUESTA, motivo, envio.foliosGd(), ahora);
            cambiados.add(envio);
        }
    }

    /** Una GD del envío ya revisada: su fila de SAP y su guía en la app, si ya está. */
    private record Revisada(long folio, JsonNode fila, Guia guia) {
    }

    /**
     * Asocia el envío entero: todas sus guías o ninguna (A-06b). Primero revisa cada GD sin tocar nada,
     * y solo si todas se pueden las trae, las marca y las asocia. Si alguna no se puede, el envío entero
     * va a propuesta y ninguna se trae ni se marca.
     *
     * <p>Lo único que puede dejar una a medias es un cambio entre la revisión y la marca (bodega la tomó
     * justo entonces): ese envío va a propuesta con el motivo, y bodega ve lo que quedó.
     */
    private void asociarEnvio(String transportista, EnvioPortal envio, Map<Long, List<JsonNode>> gds,
                              Instant ahora, Resultado resultado, Set<String> necesitan) {
        // Si el envío ya es de una guía que no nombra, no se trae nada: la GD quedaría en la app
        // pendiente y sin marcar, como una guía más para repartir (revisión R-05).
        String ajena = duenaQueNoNombra(transportista, envio);
        if (ajena != null) {
            resultado.aPropuesta(envio, ajena, ahora);
            return;
        }
        List<Revisada> revisadas = new ArrayList<>();
        for (Long folio : envio.foliosGd()) {
            List<JsonNode> filas = gds.getOrDefault(folio, List.of());
            if (filas.size() != 1) {
                resultado.aPropuesta(envio, "SAP ya no tiene una sola GD con el folio " + folio, ahora);
                return;
            }
            JsonNode fila = filas.get(0);
            Guia guia = guiaRepository.findByDocEntry(fila.get("DocEntry").asInt()).orElse(null);
            String motivo = guia == null ? motivoParaNoTraer(fila, folio)
                    : motivoParaNoTocar(guia, transportista, envio.getNumero(), fila);
            if (motivo != null) {
                resultado.aPropuesta(envio, motivo, ahora);
                return;
            }
            revisadas.add(new Revisada(folio, fila, guia));
        }

        for (Revisada revisada : revisadas) {
            Guia guia = revisada.guia();
            if (guia == null) {
                guia = guiaSyncService.importarSinFiltros(revisada.fila());
                if (guia == null) {
                    resultado.aPropuesta(envio, "la GD folio " + revisada.folio() + " no se pudo traer de SAP", ahora);
                    return;
                }
                resultado.importadas++;
            }
            try {
                if (guia.getTransportista() == null) {
                    guiaService.marcarPorEnvioExterno(guia.getId(), transportista, envio.getFechaEmision());
                }
                if (asociarEnLaApp(transportista, guia.getId(), envio, ahora)) {
                    necesitan.add(envio.getNumero());
                }
                resultado.asociadas++;
            } catch (ApiException conflicto) {
                // Cambió algo entre la revisión y ahora (bodega la asignó, otro envío la tomó).
                resultado.aPropuesta(envio, conflicto.getMessage(), ahora);
                return;
            }
        }
    }

    /**
     * La guía que ya es dueña del envío (asociada, o fijada por bodega) aunque el envío no nombre su
     * folio, como motivo; null si no hay. Una búsqueda sin resolver no la hace dueña.
     */
    private String duenaQueNoNombra(String transportista, EnvioPortal envio) {
        List<Long> nombrados = ClasificadorEnvios.foliosCandidatos(envio.documentos());
        return envioExternoRepository.findByTransportistaAndNumero(transportista, envio.getNumero()).stream()
                .filter(s -> s.getResultado() == ResultadoEnvio.ASOCIADO || s.isFijadoAMano())
                .filter(s -> !nombrados.contains(s.getFolio()))
                .findFirst()
                .map(s -> "el envío ya es de la guía folio " + s.getFolio() + ", que el envío no nombra")
                .orElse(null);
    }

    /** Una GD que no está en la app y que en SAP alguien movió (T, E o R): se despachó por otro lado. */
    private static String motivoParaNoTraer(JsonNode fila, long folio) {
        String estadoLog = texto(fila, "U_EstadoLog");
        return estadoLog.isEmpty() || "P".equals(estadoLog) ? null
                : "en SAP la GD folio " + folio + " tiene U_EstadoLog = " + estadoLog
                        + ": la tomó alguien sin pasar por la app";
    }

    private boolean asociarEnLaApp(String transportista, Long guiaId, EnvioPortal envio, Instant ahora) {
        return enviosExternos.asociarDesdeInforme(transportista, guiaId, envio.getNumero(), envio.getEstadoPortal(),
                envio.documentos(), envio.getFechaEntrega(), envio.isConfirmadoPorBodega(), ahora);
    }

    /**
     * Por qué no se marca ni se asocia esta guía, o null si se puede. Lo que bodega decidió en la
     * app no lo pisa el informe.
     */
    private String motivoParaNoTocar(Guia guia, String transportista, String numero, JsonNode fila) {
        String folio = "la guía folio " + guia.getFolio();
        if (guia.getEstado() != EstadoGuia.PENDIENTE) {
            return folio + " ya está " + guia.getEstado() + " en la app";
        }
        if (guia.getRepartidorId() != null) {
            return folio + " está asignada a un repartidor";
        }
        if (guia.getTransportista() != null && !transportista.equals(guia.getTransportista())) {
            return folio + " va por " + guia.getTransportista();
        }
        // Pregunta 7 del plan (revisión P-02): una guía que en la app nadie lleva, y que en SAP alguien
        // movió, se despachó por otro lado. Solo si SAP ya sabe todo lo de la app (sincronizada): si no,
        // lo que dice SAP puede ser lo último que la app le mandó.
        String estadoLog = texto(fila, "U_EstadoLog");
        if (guia.getTransportista() == null && guia.isSincronizada()
                && !estadoLog.isEmpty() && !"P".equals(estadoLog)) {
            return "en SAP la GD folio " + guia.getFolio() + " tiene U_EstadoLog = " + estadoLog
                    + " sin que la app lo sepa";
        }
        Optional<EnvioExterno> seguimiento = envioExternoRepository.findByGuiaId(guia.getId());
        if (seguimiento.isPresent() && seguimiento.get().getResultado() == ResultadoEnvio.ASOCIADO
                && seguimiento.get().getNumero() != null && !numero.equals(seguimiento.get().getNumero())) {
            return folio + " ya tiene el envío " + seguimiento.get().getNumero();
        }
        return null;
    }

    /**
     * Las filas de SAP de los folios de esos envíos, por folio, sin los documentos de anulación;
     * null si SAP no respondió.
     */
    private Map<Long, List<JsonNode>> buscarEnSap(String transportista, List<EnvioPortal> envios) {
        Set<Long> folios = new LinkedHashSet<>();
        envios.forEach(e -> folios.addAll(e.foliosGd()));
        try {
            Map<Long, List<JsonNode>> porFolio = new HashMap<>();
            for (JsonNode fila : sapClient.fetchGuiasPorFolio(folios, udfEstadoLogistico)) {
                String cancelacion = texto(fila, "CancelStatus");
                if (fila.hasNonNull("FolioNumber") && fila.hasNonNull("DocEntry")
                        && (cancelacion.isEmpty() || "csNo".equals(cancelacion))) {
                    porFolio.computeIfAbsent(fila.get("FolioNumber").asLong(), f -> new ArrayList<>()).add(fila);
                }
            }
            return porFolio;
        } catch (RuntimeException e) {
            log.warn("No se pudieron traer de SAP las GD de {} envios de {} ({}: {}); quedan para el informe "
                    + "siguiente", envios.size(), transportista, e.getClass().getSimpleName(), e.getMessage());
            return null;
        }
    }

    private static String texto(JsonNode fila, String campo) {
        return fila.hasNonNull(campo) ? fila.get(campo).asText("").trim() : "";
    }
}
