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
 * tiene otro envío, o en SAP la tomó alguien sin pasar por la app. Un envío con más de una guía
 * también, hasta A-06b. Si SAP no responde, no lanza: se intenta en el informe siguiente.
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

        List<EnvioPortal> porAsociar = ventana.stream()
                .filter(e -> e.getDecision() == DecisionEnvio.GUIA && !asociados.containsKey(e.getNumero()))
                .toList();
        Resultado resultado = new Resultado();
        List<EnvioPortal> deUnaGuia = new ArrayList<>();
        for (EnvioPortal envio : porAsociar) {
            if (envio.foliosGd().size() == 1) {
                deUnaGuia.add(envio);
            } else {
                resultado.aPropuesta(envio, "el envío lleva " + envio.foliosGd().size()
                        + " guías: todavía se asocian a mano (A-06b)", ahora);
            }
        }
        if (!deUnaGuia.isEmpty()) {
            Map<Long, List<JsonNode>> gds = buscarEnSap(transportista, deUnaGuia);
            if (gds != null) {
                for (EnvioPortal envio : deUnaGuia) {
                    try {
                        asociarUno(transportista, envio, gds.getOrDefault(envio.foliosGd().get(0), List.of()),
                                ahora, resultado, necesitan);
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

    private void asociarUno(String transportista, EnvioPortal envio, List<JsonNode> filas, Instant ahora,
                            Resultado resultado, Set<String> necesitan) {
        long folio = envio.foliosGd().get(0);
        if (filas.size() != 1) {
            resultado.aPropuesta(envio, "SAP ya no tiene una sola GD con el folio " + folio, ahora);
            return;
        }
        JsonNode fila = filas.get(0);
        int docEntry = fila.get("DocEntry").asInt();
        // Si el envío ya es de otra guía, no se trae la GD: quedaría en la app pendiente y sin marcar,
        // como una guía más para repartir (revisión R-05).
        Optional<EnvioExterno> deOtra = envioExternoRepository.findByTransportistaAndNumero(transportista,
                envio.getNumero());
        if (deOtra.isPresent()) {
            Guia suya = guiaRepository.findById(deOtra.get().getGuiaId()).orElse(null);
            if (suya == null || suya.getDocEntry() != docEntry) {
                resultado.aPropuesta(envio, "el envío ya es de la guía folio " + deOtra.get().getFolio(), ahora);
                return;
            }
        }
        Guia guia = guiaRepository.findByDocEntry(docEntry).orElse(null);
        if (guia == null) {
            // No está en la app, pero en SAP alguien la movió (T, E o R): se despachó por otro lado.
            String estadoLog = texto(fila, "U_EstadoLog");
            if (!estadoLog.isEmpty() && !"P".equals(estadoLog)) {
                resultado.aPropuesta(envio, "en SAP la GD folio " + folio + " tiene U_EstadoLog = " + estadoLog
                        + ": la tomó alguien sin pasar por la app", ahora);
                return;
            }
            guia = guiaSyncService.importarSinFiltros(fila);
            if (guia == null) {
                resultado.aPropuesta(envio, "la GD folio " + folio + " no se pudo traer de SAP", ahora);
                return;
            }
            resultado.importadas++;
        }

        String motivo = motivoParaNoTocar(guia, transportista, envio.getNumero());
        if (motivo != null) {
            resultado.aPropuesta(envio, motivo, ahora);
            return;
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
        }
    }

    private boolean asociarEnLaApp(String transportista, Long guiaId, EnvioPortal envio, Instant ahora) {
        return enviosExternos.asociarDesdeInforme(transportista, guiaId, envio.getNumero(), envio.getEstadoPortal(),
                envio.documentos(), envio.getFechaEntrega(), ahora);
    }

    /**
     * Por qué no se marca ni se asocia esta guía, o null si se puede. Lo que bodega decidió en la
     * app no lo pisa el informe.
     */
    private String motivoParaNoTocar(Guia guia, String transportista, String numero) {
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
        Optional<EnvioExterno> seguimiento = envioExternoRepository.findByGuiaId(guia.getId());
        if (seguimiento.isPresent() && seguimiento.get().getResultado() == ResultadoEnvio.ASOCIADO
                && seguimiento.get().getNumero() != null && !numero.equals(seguimiento.get().getNumero())) {
            return folio + " ya tiene el envío " + seguimiento.get().getNumero();
        }
        // Que el envío ya sea de otra guía se revisa antes de traer la GD (asociarUno).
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
