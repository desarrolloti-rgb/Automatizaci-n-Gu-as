package com.calimport.guias.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.ResourceAccessException;

import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.model.EnvioExterno;
import com.calimport.guias.model.EnvioPortal;
import com.calimport.guias.model.EstadoGuia;
import com.calimport.guias.model.Guia;
import com.calimport.guias.model.ResultadoEnvio;
import com.calimport.guias.model.Rol;
import com.calimport.guias.repository.EnvioExternoRepository;
import com.calimport.guias.repository.EnvioPortalRepository;
import com.calimport.guias.repository.GuiaRepository;
import com.calimport.guias.sap.EstadoLogistico;
import com.calimport.guias.sap.SapClient;
import com.calimport.guias.security.UsuarioActual;
import com.calimport.guias.service.AsociacionEnviosService.Asociacion;
import com.calimport.guias.utils.ApiException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Traer de SAP la GD de cada envío decidido {@code GUIA}, marcarla SAMEX y asociarla (A-06 del plan
 * asociacion-envios-samex), contra H2 y con SAP simulado. Incluye lo que pidió la revisión de A-04 a
 * A-06 (R-01, R-04, R-05, R-06 y R-08).
 */
@SpringBootTest(properties = "guias.samex.importar=true")
@Transactional
class AsociacionEnviosServiceTest {

    private static final String SAMEX = "SAMEX";
    /** El envío se creó el 2026-11-24 a las 15:21 de Chile. */
    private static final Instant EMISION = Instant.parse("2026-11-24T18:21:43Z");
    private static final Instant AHORA = Instant.parse("2026-12-01T15:00:00Z");
    private static final String NUMERO = "999905776148";
    private static final String OTRO_NUMERO = "999905776149";

    @Autowired
    private AsociacionEnviosService service;

    @Autowired
    private EnvioPortalRepository envioPortalRepository;

    @Autowired
    private EnvioExternoRepository envioExternoRepository;

    @Autowired
    private GuiaRepository guiaRepository;

    @MockitoSpyBean
    private GuiaService guiaService;

    @Autowired
    private GuiaSyncService guiaSyncService;

    @MockitoSpyBean
    private EnviosExternosService enviosExternos;

    @MockitoBean
    private SapClient sapClient;

    private final ObjectMapper json = new ObjectMapper();

    /** Un envío que A-05 dejó en GUIA: sus folios llevan a GD que pasaron los controles. */
    private EnvioPortal envioGuia(String numero, Long... folios) {
        EnvioPortal envio = new EnvioPortal(SAMEX, numero, AHORA);
        envio.setFechaEmision(EMISION);
        envio.setAgenciaOrigen("SANTIAGO");
        envio.setComunaDestino("TALCAHUANO");
        envio.setReferencia("CLIENTE FINAL");
        envio.setDocumentos(Arrays.stream(folios).map(String::valueOf).toList());
        envio.setEstadoPortal("En Reparto");
        envio.decidir(DecisionEnvio.GUIA, null, List.of(folios), AHORA);
        return envioPortalRepository.saveAndFlush(envio);
    }

    /** Una GD de Concepción (serie 72), cerrada por la factura, como la devuelve Service Layer. */
    private JsonNode gd(int docEntry, long folio, String estadoLog) {
        ObjectNode fila = json.createObjectNode().put("DocEntry", docEntry).put("FolioNumber", folio)
                .put("DocDate", "2026-11-23").put("CardName", "Cliente del Sur").put("Address", "")
                .put("Address2", "Colon 100, Talcahuano").put("Comments", "")
                .put("ClosingRemarks", "DESPACHAR A: Colon 100, Talcahuano").put("DocumentStatus", "bost_Close")
                .put("CancelStatus", "csNo");
        if (estadoLog != null) {
            fila.put("U_EstadoLog", estadoLog);
        }
        return fila;
    }

    private void sapDevuelve(JsonNode... filas) {
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean())).thenReturn(List.of(filas));
    }

    /** Una corrida con un informe que trajo esos envíos. */
    private Asociacion asociar(Instant cuando, String... delInforme) {
        return service.asociar(SAMEX, List.of(delInforme), cuando);
    }

    private EnvioPortal envio(String numero) {
        return envioPortalRepository.findByTransportistaAndNumero(SAMEX, numero).orElseThrow();
    }

    private Guia guiaDe(int docEntry) {
        return guiaRepository.findByDocEntry(docEntry).orElseThrow();
    }

    private Guia guiaSamexEnLaApp(int docEntry, long folio, Instant recibida) {
        Guia guia = new Guia(docEntry, folio, "Cliente del Sur", "Colon 100, Talcahuano");
        guia.setTransportista(SAMEX);
        guia.setRecibidaPorRepartidor(true);
        guia.setFechaRecepcionRepartidor(recibida);
        return guiaRepository.saveAndFlush(guia);
    }

    /** El envío NUMERO, de la GD 312075, asociado en una primera corrida. */
    private Guia yaAsociada() {
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, null));
        asociar(AHORA, NUMERO);
        return guiaDe(46310);
    }

    // --- lo que se asocia ---

    @Test
    void unaGdCerradaDeOtraSerieEntraMarcadaSamexYQuedaAsociada() {
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, null));

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(new Asociacion(true, 1, 1, 0, List.of()), asociacion);
        Guia guia = guiaDe(46310);
        assertEquals(312075L, guia.getFolio());
        assertEquals(EstadoGuia.PENDIENTE, guia.getEstado());
        assertEquals(SAMEX, guia.getTransportista());
        assertNull(guia.getRepartidorId());
        assertTrue(guia.isRecibidaPorRepartidor());
        // Recibida cuando Samex creó el envío, no cuando la app se enteró.
        assertEquals(EMISION, guia.getFechaRecepcionRepartidor());
        // A-16a: la trajo el informe, así que bodega la puede quitar del portal; está en el portal.
        assertTrue(guia.isTraidaPorInforme());
        assertNull(guia.getQuitadaEn());
        // A SAP va T con SAMEX, por el empuje de siempre.
        assertFalse(guia.isSincronizada());
        Map<String, Object> patch = EstadoLogistico.cuerpoPatch(guia, null, null);
        assertEquals("T", patch.get(EstadoLogistico.CAMPO_ESTADO));
        assertEquals(SAMEX, patch.get(EstadoLogistico.CAMPO_DESPACHADOR));

        EnvioExterno seguimiento = envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow();
        assertEquals(ResultadoEnvio.ASOCIADO, seguimiento.getResultado());
        assertEquals(NUMERO, seguimiento.getNumero());
        assertEquals("En Reparto", seguimiento.getEstadoPortal());
        assertEquals("312075", seguimiento.getReferencias());
        assertNull(seguimiento.getFechaEntrega());
        assertEquals(DecisionEnvio.GUIA, envio(NUMERO).getDecision());
    }

    @Test
    void repetirNoDuplicaLaGuiaNiCambiaLaHoraDeRecepcion() {
        yaAsociada();
        long guias = guiaRepository.count();

        Asociacion otra = asociar(AHORA.plusSeconds(3600), NUMERO);

        assertEquals(new Asociacion(true, 0, 0, 0, List.of()), otra);
        assertEquals(guias, guiaRepository.count());
        assertEquals(EMISION, guiaDe(46310).getFechaRecepcionRepartidor());
        // Ya asociada, no hace falta volver a buscarla en SAP.
        verify(sapClient, times(1)).fetchGuiasPorFolio(any(), anyBoolean());
    }

    @Test
    void unaGuiaQueBodegaYaMarcoSamexSeAsociaSinCambiarSuRecepcion() {
        Instant marcada = Instant.parse("2026-11-24T13:00:00Z");
        Guia guia = guiaSamexEnLaApp(46310, 312075, marcada);
        // Lo que dejó la búsqueda por folio de antes: no la encontró.
        envioExternoRepository.saveAndFlush(new EnvioExterno(guia.getId(), SAMEX, 312075L, marcada));
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, "T"));

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(new Asociacion(true, 1, 0, 0, List.of()), asociacion);
        EnvioExterno seguimiento = envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow();
        assertEquals(ResultadoEnvio.ASOCIADO, seguimiento.getResultado());
        assertEquals(NUMERO, seguimiento.getNumero());
        assertEquals(marcada, guiaRepository.findById(guia.getId()).orElseThrow().getFechaRecepcionRepartidor());
        // A-16a: estaba en el portal antes del informe; no es una que el informe haya traído.
        assertFalse(guiaRepository.findById(guia.getId()).orElseThrow().isTraidaPorInforme());
    }

    @Test
    void lasAsociadasDelInformeSeRefrescanYPidenElPdfCuandoSamexLasEntrega() {
        Guia guia = yaAsociada();
        // Llega otro informe: Samex la entregó. Y un folio repetido la pasó a propuesta (A-05), lo
        // que no deshace la asociación que ya estaba.
        EnvioPortal entregado = envio(NUMERO);
        entregado.setEstadoPortal("Entregada");
        entregado.setFechaEntrega(Instant.parse("2026-11-25T14:30:00Z"));
        entregado.decidir(DecisionEnvio.PROPUESTA, "el folio 312075 también está en el envío " + OTRO_NUMERO,
                List.of(312075L), AHORA);
        envioPortalRepository.saveAndFlush(entregado);

        Asociacion otra = asociar(AHORA.plusSeconds(3600), NUMERO);

        assertEquals(List.of(NUMERO), otra.necesitanEvidencia());
        EnvioExterno seguimiento = envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow();
        assertEquals("Entregada", seguimiento.getEstadoPortal());
        assertEquals(Instant.parse("2026-11-25T14:30:00Z"), seguimiento.getFechaEntrega());
        assertEquals(ResultadoEnvio.ASOCIADO, seguimiento.getResultado());
    }

    @Test
    void unEnvioQueNoVinoEnElInformeNoSeRefresca() {
        // R-06: lo guardado de un envío que ya no viene en el informe es una foto vieja.
        Guia guia = yaAsociada();
        EnvioPortal viejo = envio(NUMERO);
        viejo.setEstadoPortal("Entregada");
        viejo.setFechaEntrega(Instant.parse("2026-11-25T14:30:00Z"));
        envioPortalRepository.saveAndFlush(viejo);

        Asociacion otra = asociar(AHORA.plusSeconds(3600));

        assertTrue(otra.necesitanEvidencia().isEmpty());
        EnvioExterno seguimiento = envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow();
        assertEquals("En Reparto", seguimiento.getEstadoPortal());
        assertNull(seguimiento.getFechaEntrega());
    }

    // --- lo que decide bodega no lo deshace el informe (R-01) ---

    @Test
    void quitarElNumeroNoSeDeshaceEnElInformeSiguiente() {
        Guia guia = yaAsociada();

        enviosExternos.fijarNumero(guia.getId(), "");
        asociar(AHORA.plusSeconds(3600), NUMERO);

        EnvioExterno seguimiento = envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow();
        assertEquals(ResultadoEnvio.NO_ENCONTRADO, seguimiento.getResultado());
        assertNull(seguimiento.getNumero());
        assertEquals(DecisionEnvio.PROPUESTA, envio(NUMERO).getDecision());
        assertTrue(envio(NUMERO).getMotivo().contains("bodega quitó"), envio(NUMERO).getMotivo());
    }

    @Test
    void quitarElNumeroYDesmarcarNoLaVuelveASamex() {
        Guia guia = yaAsociada();

        enviosExternos.fijarNumero(guia.getId(), "");
        guiaService.definirTransportista(guia.getId(), null);
        asociar(AHORA.plusSeconds(3600), NUMERO);

        Guia sigue = guiaRepository.findById(guia.getId()).orElseThrow();
        assertNull(sigue.getTransportista());
        assertFalse(sigue.isRecibidaPorRepartidor());
    }

    @Test
    void cambiarElNumeroDejaElEnvioAnteriorEnPropuesta() {
        Guia guia = yaAsociada();

        enviosExternos.fijarNumero(guia.getId(), OTRO_NUMERO);
        asociar(AHORA.plusSeconds(3600), NUMERO);

        assertEquals(OTRO_NUMERO, envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow().getNumero());
        assertEquals(DecisionEnvio.PROPUESTA, envio(NUMERO).getDecision());
        assertTrue(envio(NUMERO).getMotivo().contains("bodega cambió"), envio(NUMERO).getMotivo());
    }

    // --- lo que no se toca y pasa a bodega ---

    @Test
    void unaGuiaConRepartidorNoCambiaYElEnvioQuedaPropuesta() {
        Guia guia = new Guia(46310, 312075L, "Cliente del Sur", "Colon 100, Talcahuano");
        guia.setRepartidorId(5);
        guiaRepository.saveAndFlush(guia);
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, null));

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(1, asociacion.aPropuesta());
        Guia igual = guiaDe(46310);
        assertEquals(5, igual.getRepartidorId());
        assertNull(igual.getTransportista());
        assertTrue(envioExternoRepository.findByGuiaId(igual.getId()).isEmpty());
        EnvioPortal envio = envio(NUMERO);
        assertEquals(DecisionEnvio.PROPUESTA, envio.getDecision());
        assertTrue(envio.getMotivo().contains("repartidor"), envio.getMotivo());
        assertEquals(List.of(312075L), envio.foliosGd());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ENTREGADA", "RECHAZADA"})
    void unaGuiaResueltaNoSeToca(String estado) {
        Guia guia = new Guia(46310, 312075L, "Cliente del Sur", "Colon 100, Talcahuano");
        guia.setEstado(EstadoGuia.valueOf(estado));
        guiaRepository.saveAndFlush(guia);
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, estado.substring(0, 1)));

        asociar(AHORA, NUMERO);

        assertEquals(EstadoGuia.valueOf(estado), guiaDe(46310).getEstado());
        assertNull(guiaDe(46310).getTransportista());
        assertEquals(DecisionEnvio.PROPUESTA, envio(NUMERO).getDecision());
        assertTrue(envio(NUMERO).getMotivo().contains(estado), envio(NUMERO).getMotivo());
    }

    @ParameterizedTest
    @ValueSource(strings = {"T", "E", "R"})
    void unaGdQueOtroMovioEnSapNoSeImporta(String estadoLog) {
        // No está en la app, pero en SAP alguien la movió: se despachó por otro lado.
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, estadoLog));

        asociar(AHORA, NUMERO);

        assertTrue(guiaRepository.findByDocEntry(46310).isEmpty());
        assertEquals(DecisionEnvio.PROPUESTA, envio(NUMERO).getDecision());
        assertTrue(envio(NUMERO).getMotivo().contains("U_EstadoLog = " + estadoLog), envio(NUMERO).getMotivo());
    }

    @Test
    void unaGuiaQueYaTieneOtroEnvioQuedaPropuesta() {
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);
        EnvioExterno otro = new EnvioExterno(guia.getId(), SAMEX, 312075L, EMISION);
        otro.setNumero("999900000001");
        otro.setResultado(ResultadoEnvio.ASOCIADO);
        envioExternoRepository.saveAndFlush(otro);
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, "T"));

        asociar(AHORA, NUMERO);

        assertEquals("999900000001", envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow().getNumero());
        assertEquals(DecisionEnvio.PROPUESTA, envio(NUMERO).getDecision());
        assertTrue(envio(NUMERO).getMotivo().contains("999900000001"), envio(NUMERO).getMotivo());
    }

    @Test
    void siElEnvioYaEsDeOtraGuiaQueNoNombraNoSeTraeLaGd() {
        // R-05: traerla la dejaría en la app pendiente y sin marcar, como una guía más para repartir.
        // Bodega le fijó el envío a otra guía, cuyo folio el envío no nombra.
        Guia otra = guiaSamexEnLaApp(46999, 311999, EMISION);
        EnvioExterno suyo = new EnvioExterno(otra.getId(), SAMEX, 311999L, EMISION);
        suyo.setNumero(NUMERO);
        suyo.setResultado(ResultadoEnvio.ASOCIADO);
        suyo.setFijadoAMano(true);
        envioExternoRepository.saveAndFlush(suyo);
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, null));

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(0, asociacion.importadas());
        assertTrue(guiaRepository.findByDocEntry(46310).isEmpty());
        assertEquals(DecisionEnvio.PROPUESTA, envio(NUMERO).getDecision());
        assertTrue(envio(NUMERO).getMotivo().contains("311999"), envio(NUMERO).getMotivo());
    }

    @Test
    void unSeguimientoSinResolverDeOtraGuiaNoImpideAsociar() {
        // Lo que dejó una búsqueda en conflicto es lo último que se vio, no una asociación.
        Guia otra = guiaSamexEnLaApp(46999, 311999, EMISION);
        EnvioExterno suyo = new EnvioExterno(otra.getId(), SAMEX, 311999L, EMISION);
        suyo.setNumero(NUMERO);
        suyo.setResultado(ResultadoEnvio.CONFLICTO);
        envioExternoRepository.saveAndFlush(suyo);
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, null));

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(1, asociacion.asociadas());
        assertEquals(NUMERO, envioExternoRepository.findByGuiaId(guiaDe(46310).getId()).orElseThrow().getNumero());
    }

    @Test
    void unEnvioConfirmadoPorBodegaQuedaComoFijadoAMano() {
        // A-07: bodega escribió el folio de un envío sin guía. Lo garantizó una persona, así que la
        // búsqueda por número no le va a exigir el folio entre las referencias.
        EnvioPortal envio = envioGuia(NUMERO, 30004178L);
        envio.decidir(DecisionEnvio.SIN_GUIA, "ningún número es una GD", List.of(), AHORA);
        envio.confirmarPorBodega(List.of(312075L), AHORA);
        envioPortalRepository.saveAndFlush(envio);
        sapDevuelve(gd(46310, 312075, null));

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(1, asociacion.asociadas());
        EnvioExterno seguimiento = envioExternoRepository.findByGuiaId(guiaDe(46310).getId()).orElseThrow();
        assertEquals(ResultadoEnvio.ASOCIADO, seguimiento.getResultado());
        assertTrue(seguimiento.isFijadoAMano());
    }

    // --- un envío con varias guías (A-06b) ---

    @Test
    void unEnvioConDosGuiasTraeYAsociaLasDos() {
        envioGuia(NUMERO, 311903L, 311904L);
        sapDevuelve(gd(46320, 311903, null), gd(46321, 311904, null));

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(new Asociacion(true, 2, 2, 0, List.of()), asociacion);
        for (int docEntry : List.of(46320, 46321)) {
            Guia guia = guiaDe(docEntry);
            assertEquals(SAMEX, guia.getTransportista());
            assertEquals(EMISION, guia.getFechaRecepcionRepartidor());
            EnvioExterno seguimiento = envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow();
            assertEquals(ResultadoEnvio.ASOCIADO, seguimiento.getResultado());
            assertEquals(NUMERO, seguimiento.getNumero());
        }
        assertEquals(DecisionEnvio.GUIA, envio(NUMERO).getDecision());
    }

    @Test
    void siUnaDeLasGuiasNoSePuedeElEnvioQuedaEnteroEnPropuesta() {
        // Nada a medias: la otra guía tampoco se trae ni se marca.
        Guia conRepartidor = new Guia(46321, 311904L, "Cliente del Sur", "Colon 100, Talcahuano");
        conRepartidor.setRepartidorId(5);
        guiaRepository.saveAndFlush(conRepartidor);
        envioGuia(NUMERO, 311903L, 311904L);
        sapDevuelve(gd(46320, 311903, null), gd(46321, 311904, null));

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(new Asociacion(true, 0, 0, 1, List.of()), asociacion);
        assertTrue(guiaRepository.findByDocEntry(46320).isEmpty());
        assertEquals(5, guiaDe(46321).getRepartidorId());
        assertEquals(DecisionEnvio.PROPUESTA, envio(NUMERO).getDecision());
        assertTrue(envio(NUMERO).getMotivo().contains("311904"), envio(NUMERO).getMotivo());
    }

    // --- pregunta 7: una guía de la app que alguien movió en SAP (revisión P-02) ---

    @Test
    void unaGuiaSinDuenoQueOtroMovioEnSapNoSeMarca() {
        // La app no la tiene asignada y SAP ya sabe todo lo de la app (sincronizada): la E es de otro.
        guiaRepository.saveAndFlush(new Guia(46310, 312075L, "Cliente del Sur", "Colon 100, Talcahuano"));
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, "E"));

        asociar(AHORA, NUMERO);

        assertNull(guiaDe(46310).getTransportista());
        assertEquals(DecisionEnvio.PROPUESTA, envio(NUMERO).getDecision());
        assertTrue(envio(NUMERO).getMotivo().contains("U_EstadoLog = E"), envio(NUMERO).getMotivo());
    }

    @Test
    void siSapTodaviaNoSabeLoUltimoDeLaAppNoSeLeCree() {
        // Bodega la desmarcó y el aviso a SAP (P) todavía no sale: la T que queda allá es de la app.
        // Desde A-10c una guía del portal sin marcar solo se marca si bodega confirmó el envío.
        Guia guia = new Guia(46310, 312075L, "Cliente del Sur", "Colon 100, Talcahuano");
        guia.setSincronizada(false);
        guiaRepository.saveAndFlush(guia);
        EnvioPortal envio = envioGuia(NUMERO, 312075L);
        envio.confirmarPorBodega(List.of(312075L), AHORA);
        envioPortalRepository.saveAndFlush(envio);
        sapDevuelve(gd(46310, 312075, "T"));

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(1, asociacion.asociadas());
        assertEquals(SAMEX, guiaDe(46310).getTransportista());
    }

    // --- A-10c: la importación trae lo que el portal no tiene; lo que tiene lo marca el jefe ---

    @Test
    void conImportarEncendidoUnaGuiaQueYaEstaEnElPortalEsperaAlJefe() {
        // Decisión del usuario (2026-12-02): el informe trae las GD que el portal no muestra (las de las
        // series 71 y 72); las que el jefe ya ve, las marca él.
        guiaRepository.saveAndFlush(new Guia(46310, 312075L, "Cliente del Sur", "Colon 100, Talcahuano"));
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, null));

        Asociacion antes = asociar(AHORA, NUMERO);

        assertEquals(new Asociacion(true, 0, 0, 0, List.of()), antes);
        assertNull(guiaDe(46310).getTransportista());
        assertTrue(envioExternoRepository.findByGuiaId(guiaDe(46310).getId()).isEmpty());
        assertEquals(DecisionEnvio.GUIA, envio(NUMERO).getDecision());

        guiaService.definirTransportista(guiaDe(46310).getId(), SAMEX);
        Asociacion despues = asociar(AHORA.plusSeconds(3600), NUMERO);

        assertEquals(1, despues.asociadas());
        assertEquals(NUMERO, seguimientoDe(guiaDe(46310)).getNumero());
    }

    @Test
    void conImportarEncendidoUnEnvioConUnaGuiaDelPortalSinMarcarNoTraeLaOtra() {
        // A-06b: entero o nada. La que no está en el portal no se trae mientras el jefe no marque la otra.
        guiaRepository.saveAndFlush(new Guia(46321, 311904L, "Cliente del Sur", "Colon 100, Talcahuano"));
        envioGuia(NUMERO, 311903L, 311904L);
        sapDevuelve(gd(46320, 311903, null), gd(46321, 311904, null));

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(0, asociacion.importadas());
        assertTrue(guiaRepository.findByDocEntry(46320).isEmpty());
        assertNull(guiaDe(46321).getTransportista());
        assertEquals(DecisionEnvio.GUIA, envio(NUMERO).getDecision());
    }

    // --- cuando algo cambia entre medio, o falla ---

    @Test
    void siBodegaLaTomaEntreLaRevisionYLaMarcaQuedaPropuesta() {
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, null));
        doThrow(new ApiException(HttpStatus.CONFLICT, "La guía folio 312075 ya tiene un repartidor o un transportista"))
                .when(guiaService).marcarPorEnvioExterno(any(), any(), any());

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(0, asociacion.asociadas());
        assertEquals(DecisionEnvio.PROPUESTA, envio(NUMERO).getDecision());
        assertTrue(envio(NUMERO).getMotivo().contains("ya tiene un repartidor"), envio(NUMERO).getMotivo());
        assertTrue(envioExternoRepository.findByGuiaId(guiaDe(46310).getId()).isEmpty());
    }

    @Test
    void unEnvioQueFallaNoCortaLaCorridaYQuedaParaLaSiguiente() {
        // R-04: un error de un envío (la base, SAP al avisar) no se lleva por delante a los demás.
        envioGuia(NUMERO, 312075L);
        envioGuia(OTRO_NUMERO, 312076L);
        sapDevuelve(gd(46310, 312075, null), gd(46311, 312076, null));
        doAnswer(invocacion -> {
            Guia guia = guiaRepository.findById(invocacion.getArgument(0)).orElseThrow();
            if (guia.getFolio() == 312075L) {
                throw new IllegalStateException("la base rechazó el cambio");
            }
            return invocacion.callRealMethod();
        }).when(guiaService).marcarPorEnvioExterno(any(), any(), any());

        Asociacion asociacion = asociar(AHORA, NUMERO, OTRO_NUMERO);

        assertEquals(1, asociacion.asociadas());
        assertEquals(DecisionEnvio.GUIA, envio(NUMERO).getDecision());
        assertNull(guiaDe(46310).getTransportista());
        assertEquals(SAMEX, guiaDe(46311).getTransportista());
    }

    @Test
    void conSapCaidoNoLanzaYSeIntentaEnElInformeSiguiente() {
        envioGuia(NUMERO, 312075L);
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean()))
                .thenThrow(new ResourceAccessException("SAP no responde"))
                .thenReturn(List.of(gd(46310, 312075, null)));

        Asociacion primera = asociar(AHORA, NUMERO);

        assertEquals(new Asociacion(true, 0, 0, 0, List.of()), primera);
        assertTrue(guiaRepository.findByDocEntry(46310).isEmpty());
        assertEquals(DecisionEnvio.GUIA, envio(NUMERO).getDecision());

        Asociacion segunda = asociar(AHORA.plusSeconds(3600), NUMERO);

        assertEquals(1, segunda.asociadas());
        assertTrue(guiaRepository.findByDocEntry(46310).isPresent());
    }

    // --- con la importación apagada: el jefe marca SAMEX y el informe hace el resto ---

    /** Como corre por defecto ({@code GUIAS_SAMEX_IMPORTAR=false}). */
    private AsociacionEnviosService sinImportar() {
        return new AsociacionEnviosService(envioPortalRepository, envioExternoRepository,
                guiaRepository, guiaService, guiaSyncService, enviosExternos, sapClient, false, false);
    }

    @Test
    void conImportarApagadoNoTraeNiMarcaNada() {
        envioGuia(NUMERO, 312075L);
        long guias = guiaRepository.count();

        Asociacion asociacion = sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA);

        assertEquals(new Asociacion(false, 0, 0, 0, List.of()), asociacion);
        assertEquals(guias, guiaRepository.count());
        // Ninguna de sus GD está marcada en la app: no hay nada que preguntarle a SAP.
        verify(sapClient, never()).fetchGuiasPorFolio(any(), anyBoolean());
        // Lo decidido queda anotado igual (A-05).
        assertEquals(DecisionEnvio.GUIA, envio(NUMERO).getDecision());
    }

    @Test
    void conImportarApagadoLaGuiaQueElJefeMarcoSamexSeAsociaYPideSuPdf() {
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);
        EnvioPortal envio = envioGuia(NUMERO, 312075L);
        envio.setEstadoPortal("Entregada");
        envio.setFechaEntrega(Instant.parse("2026-11-25T14:30:00Z"));
        envioPortalRepository.saveAndFlush(envio);
        sapDevuelve(gd(46310, 312075, "T"));

        Asociacion asociacion = sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA);

        assertEquals(new Asociacion(false, 1, 0, 0, List.of(NUMERO)), asociacion);
        EnvioExterno seguimiento = envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow();
        assertEquals(ResultadoEnvio.ASOCIADO, seguimiento.getResultado());
        assertEquals(NUMERO, seguimiento.getNumero());
        assertEquals(EMISION, guiaRepository.findById(guia.getId()).orElseThrow().getFechaRecepcionRepartidor());
    }

    @Test
    void conImportarApagadoUnaGuiaSinMarcarEsperaAQueElJefeLaMarque() {
        guiaRepository.saveAndFlush(new Guia(46310, 312075L, "Cliente del Sur", "Colon 100, Talcahuano"));
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, null));

        Asociacion antes = sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA);

        assertEquals(new Asociacion(false, 0, 0, 0, List.of()), antes);
        assertNull(guiaDe(46310).getTransportista());
        assertTrue(envioExternoRepository.findByGuiaId(guiaDe(46310).getId()).isEmpty());
        // No pasa a propuesta: si pasara, ya no se asociaría solo cuando el jefe la marque.
        assertEquals(DecisionEnvio.GUIA, envio(NUMERO).getDecision());

        guiaService.definirTransportista(guiaDe(46310).getId(), SAMEX);
        Asociacion despues = sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA.plusSeconds(3600));

        assertEquals(1, despues.asociadas());
        assertEquals(NUMERO, envioExternoRepository.findByGuiaId(guiaDe(46310).getId()).orElseThrow().getNumero());
    }

    @Test
    void conImportarApagadoNoTraeUnaGdDistintaDeLaMarcadaAunqueTengaSuFolio() {
        // El folio está marcado en la app, pero en SAP la GD con ese folio es otra (otro DocEntry).
        guiaSamexEnLaApp(46310, 312075, EMISION);
        envioGuia(NUMERO, 312075L);
        sapDevuelve(gd(46999, 312075, null));

        Asociacion asociacion = sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA);

        assertEquals(0, asociacion.importadas());
        assertTrue(guiaRepository.findByDocEntry(46999).isEmpty());
        assertEquals(DecisionEnvio.GUIA, envio(NUMERO).getDecision());
        // R-04 de la revisión de A-10b: la guía sí está marcada; lo que no calza es el documento.
        String motivo = seguimientoDe(guiaDe(46310)).getMotivo();
        assertTrue(motivo.contains("otro documento"), motivo);
    }

    @Test
    void conImportarApagadoUnEnvioQueConfirmoBodegaSeTraeYSeAsocia() {
        // R-01: confirmarlo en "Samex: revisar" es una decisión del jefe, como marcar la guía: no espera
        // a que se encienda la importación.
        EnvioPortal envio = envioGuia(NUMERO, 30004178L);
        envio.decidir(DecisionEnvio.SIN_GUIA, "ningún número es una GD", List.of(), AHORA);
        envio.confirmarPorBodega(List.of(312075L), AHORA);
        envioPortalRepository.saveAndFlush(envio);
        sapDevuelve(gd(46310, 312075, null));

        Asociacion asociacion = sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA);

        assertEquals(1, asociacion.importadas());
        Guia guia = guiaDe(46310);
        assertEquals(SAMEX, guia.getTransportista());
        EnvioExterno seguimiento = seguimientoDe(guia);
        assertEquals(ResultadoEnvio.ASOCIADO, seguimiento.getResultado());
        assertTrue(seguimiento.isFijadoAMano());
    }

    @Test
    void conImportarApagadoSiUnaDeLasGuiasDelEnvioNoEstaMarcadaNoSeAsociaNinguna() {
        // A-06b: el envío entero o nada. Queda por asociar hasta que el jefe marque la otra.
        Guia marcada = guiaSamexEnLaApp(46320, 311903, EMISION);
        envioGuia(NUMERO, 311903L, 311904L);
        sapDevuelve(gd(46320, 311903, "T"), gd(46321, 311904, null));

        Asociacion asociacion = sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA);

        assertEquals(0, asociacion.asociadas());
        assertTrue(guiaRepository.findByDocEntry(46321).isEmpty());
        assertEquals(DecisionEnvio.GUIA, envio(NUMERO).getDecision());
        EnvioExterno seguimiento = envioExternoRepository.findByGuiaId(marcada.getId()).orElseThrow();
        assertEquals(ResultadoEnvio.NO_ENCONTRADO, seguimiento.getResultado());
        assertTrue(seguimiento.getMotivo().contains("311904"), seguimiento.getMotivo());
    }

    @Test
    void conImportarApagadoUnEnvioFijadoPorBodegaSeRefrescaYPideSuPdf() {
        // El lector no lo busca por número si viene en el informe: lo refresca el informe.
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);
        enviosExternos.fijarNumero(guia.getId(), NUMERO);
        EnvioPortal envio = envioGuia(NUMERO, 30004178L);
        envio.decidir(DecisionEnvio.SIN_GUIA, "ningún número es una GD", List.of(), AHORA);
        envio.setEstadoPortal("Entregada");
        envio.setFechaEntrega(Instant.parse("2026-11-25T14:30:00Z"));
        envioPortalRepository.saveAndFlush(envio);

        Asociacion asociacion = sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA);

        assertEquals(List.of(NUMERO), asociacion.necesitanEvidencia());
        EnvioExterno seguimiento = envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow();
        assertEquals(Instant.parse("2026-11-25T14:30:00Z"), seguimiento.getFechaEntrega());
        assertTrue(seguimiento.isFijadoAMano());
    }

    @Test
    void unaGdQueBodegaConfirmoYElInformeTrajoTambienQuedaComoTraidaPorElInforme() {
        // A-16a: la confirmó bodega, pero la trajo el informe: también se puede quitar del portal.
        EnvioPortal envio = envioGuia(NUMERO, 30004178L);
        envio.decidir(DecisionEnvio.SIN_GUIA, "ningún número es una GD", List.of(), AHORA);
        envio.confirmarPorBodega(List.of(312075L), AHORA);
        envioPortalRepository.saveAndFlush(envio);
        sapDevuelve(gd(46310, 312075, null));

        sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA);

        assertTrue(guiaDe(46310).isTraidaPorInforme());
    }

    // --- la guía marcada que ningún envío asocia: bodega la revisa ---
    // Lo que antes dejaba la búsqueda por folio del lector, que A-10 retiró.

    private EnvioExterno seguimientoDe(Guia guia) {
        return envioExternoRepository.findByGuiaId(guia.getId()).orElseThrow();
    }

    private boolean revisar(Guia guia, Instant cuando) {
        return enviosExternos.vistaBodega(SAMEX, cuando).envios().stream()
                .filter(s -> s.guiaId().equals(guia.getId()))
                .findFirst().orElseThrow().revisar();
    }

    @Test
    void unaGuiaMarcadaSinEnvioQuedaNoEncontradaYSeRevisaALosDosDiasHabiles() {
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);

        sinImportar().asociar(SAMEX, List.of(), AHORA);
        sinImportar().asociar(SAMEX, List.of(), AHORA.plusSeconds(3600));

        EnvioExterno seguimiento = seguimientoDe(guia);
        assertEquals(ResultadoEnvio.NO_ENCONTRADO, seguimiento.getResultado());
        assertTrue(seguimiento.getMotivo().contains("312075"), seguimiento.getMotivo());
        // Desde el primer informe que no la trajo; el siguiente solo dice que se volvió a mirar.
        assertEquals(AHORA, seguimiento.getPrimeraBusqueda());
        assertEquals(AHORA.plusSeconds(3600), seguimiento.getUltimaBusqueda());
        // AHORA es martes: el miércoles va un día hábil, el jueves dos.
        assertFalse(revisar(guia, AHORA.plus(Duration.ofDays(1))));
        assertTrue(revisar(guia, AHORA.plus(Duration.ofDays(2))));
    }

    @Test
    void conImportarEncendidoTambienSeAnotaLaMarcadaSinEnvio() {
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);

        asociar(AHORA);

        assertEquals(ResultadoEnvio.NO_ENCONTRADO, seguimientoDe(guia).getResultado());
    }

    @Test
    void siUnEnvioLaNombraPeroNoSeAsocioElMotivoDiceCualYPorQue() {
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);
        EnvioPortal envio = envioGuia(NUMERO, 312075L);
        envio.decidir(DecisionEnvio.PROPUESTA, "la comuna TALCAHUANO no está en la dirección de la GD",
                List.of(312075L), AHORA);
        envioPortalRepository.saveAndFlush(envio);

        sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA);

        EnvioExterno seguimiento = seguimientoDe(guia);
        assertEquals(ResultadoEnvio.NO_ENCONTRADO, seguimiento.getResultado());
        assertTrue(seguimiento.getMotivo().contains(NUMERO), seguimiento.getMotivo());
        assertTrue(seguimiento.getMotivo().contains("comuna TALCAHUANO"), seguimiento.getMotivo());
    }

    /** La GD 312075 quedó como propuesta en el envío NUMERO. */
    private void propuestaDe312075() {
        EnvioPortal propuesta = envioGuia(NUMERO, 312075L);
        propuesta.decidir(DecisionEnvio.PROPUESTA, "la comuna TALCAHUANO no está en la dirección de la GD",
                List.of(312075L), AHORA);
        envioPortalRepository.saveAndFlush(propuesta);
    }

    @Test
    void elMotivoPrefiereElEnvioCuyaGdEsEseFolioAlQueSoloTraeElNumero() {
        // R-03: otro envío, más cerca de asociarse, trae el 312075 entre sus documentos por coincidencia
        // (una OC, por ejemplo), pero su GD es otra. El de la guía es el que tiene la 312075 como GD.
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);
        EnvioPortal otro = envioGuia("999905000001", 311111L);
        otro.setDocumentos(List.of("311111", "312075"));
        envioPortalRepository.saveAndFlush(otro);
        propuestaDe312075();

        sinImportar().asociar(SAMEX, List.of(NUMERO, "999905000001"), AHORA);

        String motivo = seguimientoDe(guia).getMotivo();
        assertTrue(motivo.contains(NUMERO), motivo);
        assertFalse(motivo.contains("999905000001"), motivo);
    }

    @Test
    void entreLosEnviosConEsaGdGanaElQueQuedoMasCercaDeAsociarse() {
        // R-03: uno que bodega descartó tiene número menor, pero el que importa es la propuesta.
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);
        EnvioPortal descartado = envioGuia("999905000001", 312075L);
        descartado.decidir(DecisionEnvio.DESCARTADO, "bodega lo descartó", List.of(312075L), AHORA);
        envioPortalRepository.saveAndFlush(descartado);
        propuestaDe312075();

        sinImportar().asociar(SAMEX, List.of(NUMERO, "999905000001"), AHORA);

        String motivo = seguimientoDe(guia).getMotivo();
        assertTrue(motivo.contains(NUMERO), motivo);
        assertFalse(motivo.contains("999905000001"), motivo);
    }

    @Test
    void siSapNoRespondeLaMarcadaDiceQueSeIntentaEnElInformeSiguiente() {
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);
        envioGuia(NUMERO, 312075L);
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean())).thenThrow(new ResourceAccessException("SAP no responde"));

        sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA);

        String motivo = seguimientoDe(guia).getMotivo();
        assertTrue(motivo.contains(NUMERO) && motivo.contains("SAP no respondió"), motivo);
    }

    @Test
    void unNumeroFijadoPorBodegaQueLaBusquedaNoEncontroNoSeToca() {
        // R-05: el problema es el número que fijó bodega, no el folio; y la última búsqueda ordena lo que
        // el lector busca primero.
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);
        EnvioExterno fijado = new EnvioExterno(guia.getId(), SAMEX, 312075L, EMISION);
        fijado.setNumero(OTRO_NUMERO);
        fijado.setFijadoAMano(true);
        fijado.setMotivo("SAMEX no tiene un envío con el número " + OTRO_NUMERO);
        envioExternoRepository.saveAndFlush(fijado);

        sinImportar().asociar(SAMEX, List.of(), AHORA);

        EnvioExterno igual = seguimientoDe(guia);
        assertEquals("SAMEX no tiene un envío con el número " + OTRO_NUMERO, igual.getMotivo());
        assertEquals(EMISION, igual.getUltimaBusqueda());
    }

    @Test
    void anotarSinEnvioNoPisaUnNumeroQueBodegaFijoEntreLaLecturaYLaEscritura() {
        // R-02: la escritura es un UPDATE condicionado, no un save de lo que se leyó antes.
        Guia guia = guiaSamexEnLaApp(46310, 312075, EMISION);
        EnvioExterno leido = envioExternoRepository.saveAndFlush(new EnvioExterno(guia.getId(), SAMEX, 312075L, EMISION));
        enviosExternos.fijarNumero(guia.getId(), NUMERO);

        int anotadas = envioExternoRepository.anotarSinEnvio(leido.getId(), "no se encontró", AHORA);

        assertEquals(0, anotadas);
        EnvioExterno seguimiento = seguimientoDe(guia);
        assertEquals(ResultadoEnvio.ASOCIADO, seguimiento.getResultado());
        assertEquals(NUMERO, seguimiento.getNumero());
    }

    @Test
    void siFallaAnotarLasSinEnvioLoAsociadoIgualPideSuPdf() {
        // R-04: lo asociado ya quedó guardado y el lector necesita la lista de PDF; las sin envío se
        // anotan en el informe siguiente.
        guiaSamexEnLaApp(46310, 312075, EMISION);
        EnvioPortal envio = envioGuia(NUMERO, 312075L);
        envio.setFechaEntrega(Instant.parse("2026-11-25T14:30:00Z"));
        envioPortalRepository.saveAndFlush(envio);
        sapDevuelve(gd(46310, 312075, "T"));
        doThrow(new IllegalStateException("la base rechazó el cambio"))
                .when(enviosExternos).anotarSinEnvio(any(), any(), any());

        Asociacion asociacion = asociar(AHORA, NUMERO);

        assertEquals(List.of(NUMERO), asociacion.necesitanEvidencia());
    }

    @Test
    void loAsociadoYLoQueQuedoEnConflictoNoLoCambiaElInforme() {
        Guia asociada = yaAsociada();
        Guia enConflicto = guiaSamexEnLaApp(46400, 312100, EMISION);
        EnvioExterno conflicto = new EnvioExterno(enConflicto.getId(), SAMEX, 312100L, EMISION);
        conflicto.setResultado(ResultadoEnvio.CONFLICTO);
        conflicto.setMotivo("SAMEX tiene varios envíos con el folio 312100");
        envioExternoRepository.saveAndFlush(conflicto);

        sinImportar().asociar(SAMEX, List.of(), AHORA.plusSeconds(3600));

        assertEquals(ResultadoEnvio.ASOCIADO, seguimientoDe(asociada).getResultado());
        assertEquals(ResultadoEnvio.CONFLICTO, seguimientoDe(enConflicto).getResultado());
        assertEquals("SAMEX tiene varios envíos con el folio 312100", seguimientoDe(enConflicto).getMotivo());
    }

    // --- A-16b: bodega quita del portal una guía que trajo el informe y no le corresponde ---

    private static final UsuarioActual JEFE = new UsuarioActual(9, Rol.JEFE_BODEGA);

    private static void esConflicto(Executable accion) {
        ApiException error = assertThrows(ApiException.class, accion);
        assertEquals(HttpStatus.CONFLICT, error.getStatus());
    }

    private boolean enLaLista(Guia guia, EstadoGuia estado) {
        return guiaService.listarPara(JEFE, estado, null).stream().anyMatch(g -> g.getId().equals(guia.getId()));
    }

    @Test
    void quitarlaLaSacaDeLasListasYEnSapVuelveAP() {
        Guia guia = yaAsociada();

        Guia quitada = enviosExternos.quitarDelPortal(guia.getId(), AHORA);

        assertEquals(AHORA, quitada.getQuitadaEn());
        assertNull(quitada.getTransportista());
        assertFalse(quitada.isRecibidaPorRepartidor());
        // A SAP va P sin despachador, por el empuje de siempre: como estaba antes de traerla.
        assertFalse(quitada.isSincronizada());
        Map<String, Object> patch = EstadoLogistico.cuerpoPatch(quitada, null, null);
        assertEquals("P", patch.get(EstadoLogistico.CAMPO_ESTADO));
        assertNull(patch.get(EstadoLogistico.CAMPO_DESPACHADOR));
        // Fuera de las listas, con y sin filtro; por id sí, para poder explicar qué pasó.
        assertFalse(enLaLista(guia, null));
        assertFalse(enLaLista(guia, EstadoGuia.PENDIENTE));
        assertEquals(AHORA, guiaService.obtenerPorId(guia.getId()).getQuitadaEn());
        // Su seguimiento se borra y su envío queda descartado, diciendo por qué.
        assertTrue(envioExternoRepository.findByGuiaId(guia.getId()).isEmpty());
        assertEquals(DecisionEnvio.DESCARTADO, envio(NUMERO).getDecision());
        assertTrue(envio(NUMERO).getMotivo().contains("312075"), envio(NUMERO).getMotivo());
    }

    @Test
    void quitarlaDosVecesNoHaceNadaLaSegunda() {
        Guia guia = yaAsociada();
        enviosExternos.quitarDelPortal(guia.getId(), AHORA);

        Guia otra = enviosExternos.quitarDelPortal(guia.getId(), AHORA.plusSeconds(60));

        assertEquals(AHORA, otra.getQuitadaEn());
    }

    @Test
    void elInformeSiguienteNoLaVuelveATraerNiAMarcar() {
        Guia guia = yaAsociada();
        enviosExternos.quitarDelPortal(guia.getId(), AHORA);
        sapDevuelve(gd(46310, 312075, "P"));

        Asociacion otra = asociar(AHORA.plusSeconds(3600), NUMERO);

        assertEquals(0, otra.asociadas());
        Guia igual = guiaDe(46310);
        assertEquals(AHORA, igual.getQuitadaEn());
        assertNull(igual.getTransportista());
        assertTrue(envioExternoRepository.findByGuiaId(igual.getId()).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unEnvioNuevoQueLaNombraVaAPropuesta(boolean importar) {
        Guia guia = yaAsociada();
        enviosExternos.quitarDelPortal(guia.getId(), AHORA);
        envioGuia(OTRO_NUMERO, 312075L);
        sapDevuelve(gd(46310, 312075, "P"));

        (importar ? service : sinImportar()).asociar(SAMEX, List.of(OTRO_NUMERO), AHORA.plusSeconds(3600));

        assertEquals(DecisionEnvio.PROPUESTA, envio(OTRO_NUMERO).getDecision());
        assertTrue(envio(OTRO_NUMERO).getMotivo().contains("quitó del portal"), envio(OTRO_NUMERO).getMotivo());
        assertNull(guiaDe(46310).getTransportista());
    }

    @Test
    void siBodegaConfirmaElEnvioLaGuiaVuelveAlPortalAsociada() {
        // Deshacer: confirmarlo en "Samex: revisar" (A-07) es la decisión del jefe de que sí corresponde.
        Guia guia = yaAsociada();
        enviosExternos.quitarDelPortal(guia.getId(), AHORA);
        EnvioPortal descartado = envio(NUMERO);
        descartado.confirmarPorBodega(List.of(312075L), AHORA);
        envioPortalRepository.saveAndFlush(descartado);
        sapDevuelve(gd(46310, 312075, "P"));

        Asociacion asociacion = sinImportar().asociar(SAMEX, List.of(NUMERO), AHORA.plusSeconds(3600));

        assertEquals(1, asociacion.asociadas());
        Guia devuelta = guiaDe(46310);
        assertNull(devuelta.getQuitadaEn());
        assertEquals(SAMEX, devuelta.getTransportista());
        assertTrue(enLaLista(devuelta, null));
        assertEquals(NUMERO, seguimientoDe(devuelta).getNumero());
    }

    @Test
    void quitarUnaDeUnEnvioDeDosDejaLaOtraAsociadaYPidiendoSuPdf() {
        envioGuia(NUMERO, 311903L, 311904L);
        sapDevuelve(gd(46320, 311903, null), gd(46321, 311904, null));
        asociar(AHORA, NUMERO);
        enviosExternos.quitarDelPortal(guiaDe(46321).getId(), AHORA);
        // El informe siguiente: Samex lo entregó. El refresco no mira la decisión del envío.
        EnvioPortal entregado = envio(NUMERO);
        entregado.setEstadoPortal("Entregada");
        entregado.setFechaEntrega(Instant.parse("2026-11-25T14:30:00Z"));
        envioPortalRepository.saveAndFlush(entregado);

        Asociacion otra = asociar(AHORA.plusSeconds(3600), NUMERO);

        assertEquals(List.of(NUMERO), otra.necesitanEvidencia());
        EnvioExterno suyo = seguimientoDe(guiaDe(46320));
        assertEquals(ResultadoEnvio.ASOCIADO, suyo.getResultado());
        assertEquals(Instant.parse("2026-11-25T14:30:00Z"), suyo.getFechaEntrega());
        assertNull(guiaDe(46321).getTransportista());
    }

    @Test
    void soloSeQuitaUnaPendienteSinRepartidorQueTrajoElInforme() {
        // Una de la sincronización volvería con la sincronización siguiente.
        Guia propia = guiaSamexEnLaApp(46999, 311999, EMISION);
        esConflicto(() -> enviosExternos.quitarDelPortal(propia.getId(), AHORA));

        Guia conRepartidor = yaAsociada();
        conRepartidor.setTransportista(null);
        conRepartidor.setRepartidorId(5);
        guiaRepository.saveAndFlush(conRepartidor);
        esConflicto(() -> enviosExternos.quitarDelPortal(conRepartidor.getId(), AHORA));

        Guia resuelta = guiaDe(46310);
        resuelta.setRepartidorId(null);
        resuelta.setEstado(EstadoGuia.ENTREGADA);
        guiaRepository.saveAndFlush(resuelta);
        esConflicto(() -> enviosExternos.quitarDelPortal(resuelta.getId(), AHORA));
        assertNull(guiaDe(46310).getQuitadaEn());
    }

    @Test
    void unaQuitadaNoSeAsignaNiSeMarcaNiSeCierra() {
        Guia guia = yaAsociada();
        enviosExternos.quitarDelPortal(guia.getId(), AHORA);

        esConflicto(() -> guiaService.reasignar(guia.getId(), null));
        esConflicto(() -> guiaService.definirTransportista(guia.getId(), SAMEX));
        esConflicto(() -> guiaService.entregarSinFoto(guia.getId(), "el cliente la retiró en bodega"));
        assertEquals(EstadoGuia.PENDIENTE, guiaDe(46310).getEstado());
    }
}
