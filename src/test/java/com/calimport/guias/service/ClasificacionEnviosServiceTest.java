package com.calimport.guias.service;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.model.EnvioPortal;
import com.calimport.guias.repository.EnvioPortalRepository;
import com.calimport.guias.sap.SapClient;
import com.calimport.guias.service.ClasificacionEnviosService.Clasificados;
import com.calimport.guias.service.InformeEnviosService.FilaInforme;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La clasificación de los envíos del informe de Samex contra SAP (A-05 del plan
 * asociacion-envios-samex): qué envíos se consultan, qué queda guardado y qué pasa si SAP no
 * responde. Las reglas en sí se prueban en {@code ClasificadorEnviosTest}.
 */
@SpringBootTest
@Transactional
class ClasificacionEnviosServiceTest {

    private static final String SAMEX = "SAMEX";
    private static final Instant AHORA = Instant.parse("2026-12-01T15:00:00Z");

    @Autowired
    private ClasificacionEnviosService service;

    @Autowired
    private InformeEnviosService informe;

    @Autowired
    private EnvioPortalRepository repository;

    @MockitoBean
    private SapClient sapClient;

    private final ObjectMapper json = new ObjectMapper();

    private static FilaInforme fila(String numero, String agencia, String comuna, String referencia,
                                    String... documentos) {
        return new FilaInforme(numero, "2026-11-24T18:21:43Z", agencia, comuna, "EXPRESO", referencia,
                List.of(documentos), "En Reparto", null, 1);
    }

    /** Una DeliveryNote como la devuelve Service Layer con el $select de la sincronización. */
    private JsonNode gd(int docEntry, long folio, String fecha, String direccion, String cancelStatus) {
        return json.createObjectNode().put("DocEntry", docEntry).put("FolioNumber", folio).put("DocDate", fecha)
                .put("CardName", "Cliente").put("Address", "").put("Address2", direccion)
                .put("ClosingRemarks", "").put("CancelStatus", cancelStatus);
    }

    private void recibir(FilaInforme... filas) {
        informe.recibir(SAMEX, List.of(filas), AHORA);
    }

    private EnvioPortal envio(String numero) {
        return repository.findByTransportistaAndNumero(SAMEX, numero).orElseThrow();
    }

    @Test
    void clasificaLosEnviosNuevosYGuardaLaDecision() {
        recibir(fila("999905776115", "SANTIAGO", "PAINE", "CLIENTE FINAL", "30004178", "312104"),
                fila("999905780030", "SANTIAGO", "ANTOFAGASTA", "TRASLADO SUCURSAL", "312155"),
                fila("999905710387", "CONCEPCION", "LOS ANGELES", "CLIENTE FINAL", "311532"));
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean()))
                .thenReturn(List.of(gd(46301, 312104, "2026-11-24", "Camino Huelquen 1234, Paine", "csNo")));

        Clasificados clasificados = service.clasificarPendientes(SAMEX, AHORA);

        assertEquals(0, clasificados.sinClasificar());
        assertEquals(1, clasificados.porDecision().get(DecisionEnvio.GUIA));
        assertEquals(1, clasificados.porDecision().get(DecisionEnvio.TRASLADO));
        assertEquals(1, clasificados.porDecision().get(DecisionEnvio.OTRA_AGENCIA));

        EnvioPortal guia = envio("999905776115");
        assertEquals(DecisionEnvio.GUIA, guia.getDecision());
        assertEquals(List.of(312104L), guia.foliosGd());
        assertNull(guia.getMotivo());
        assertEquals(AHORA, guia.getDecididoEn());
        assertEquals(DecisionEnvio.TRASLADO, envio("999905780030").getDecision());
        assertEquals(DecisionEnvio.OTRA_AGENCIA, envio("999905710387").getDecision());

        // Lo que Samex recibió en otra agencia ni siquiera se busca en SAP.
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<Long>> folios = ArgumentCaptor.forClass(Collection.class);
        verify(sapClient).fetchGuiasPorFolio(folios.capture(), anyBoolean());
        assertEquals(List.of(30004178L, 312104L, 312155L), List.copyOf(folios.getValue()));
    }

    @Test
    void conSapCaidoQuedanSinDecidirYSeRetomanEnLaCorridaSiguiente() {
        recibir(fila("999905776115", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312104"),
                fila("999905710387", "CONCEPCION", "LOS ANGELES", "CLIENTE FINAL", "311532"));
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean()))
                .thenThrow(new ResourceAccessException("SAP no responde"))
                .thenReturn(List.of(gd(46301, 312104, "2026-11-24", "Paine", "csNo")));

        Clasificados primera = service.clasificarPendientes(SAMEX, AHORA);

        assertEquals(1, primera.sinClasificar());
        assertNull(envio("999905776115").getDecision());
        // La de otra agencia no necesitaba a SAP: queda decidida igual.
        assertEquals(DecisionEnvio.OTRA_AGENCIA, envio("999905710387").getDecision());

        Clasificados segunda = service.clasificarPendientes(SAMEX, AHORA.plusSeconds(3600));

        assertEquals(0, segunda.sinClasificar());
        assertEquals(DecisionEnvio.GUIA, envio("999905776115").getDecision());
    }

    @Test
    void siSapRechazaUnLoteSoloQuedaPendienteElEnvioQueLoHaceFallar() {
        // Un 400 se repite en cada corrida: si dejara pendiente todo el lote, nada se clasificaría nunca.
        recibir(fila("999905776115", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312104"),
                fila("999905776116", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312105"));
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean())).thenAnswer(invocacion -> {
            Collection<Long> folios = invocacion.getArgument(0);
            if (folios.contains(312105L)) {
                throw HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "Bad Request", null, null, null);
            }
            return List.of(gd(46301, 312104, "2026-11-24", "Paine", "csNo"));
        });

        Clasificados clasificados = service.clasificarPendientes(SAMEX, AHORA);

        assertEquals(1, clasificados.sinClasificar());
        assertEquals(DecisionEnvio.GUIA, envio("999905776115").getDecision());
        assertNull(envio("999905776116").getDecision());
    }

    @Test
    void conSapCaidoNoSeInsisteEnvioPorEnvio() {
        // Sin conexión, reintentar cada envío solo alarga la corrida: queda todo para la siguiente.
        recibir(fila("999905776115", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312104"),
                fila("999905776116", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312105"));
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean())).thenThrow(new ResourceAccessException("caído"));

        Clasificados clasificados = service.clasificarPendientes(SAMEX, AHORA);

        assertEquals(2, clasificados.sinClasificar());
        verify(sapClient, times(1)).fetchGuiasPorFolio(any(), anyBoolean());
    }

    @Test
    void unEnvioYaDecididoNoSeVuelveAConsultar() {
        recibir(fila("999905776115", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312104"));
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean()))
                .thenReturn(List.of(gd(46301, 312104, "2026-11-24", "Paine", "csNo")));
        service.clasificarPendientes(SAMEX, AHORA);
        recibir(fila("999905776115", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312104"));

        Clasificados otra = service.clasificarPendientes(SAMEX, AHORA.plusSeconds(3600));

        assertTrue(otra.porDecision().isEmpty());
        verify(sapClient, times(1)).fetchGuiasPorFolio(any(), anyBoolean());
        assertEquals(AHORA, envio("999905776115").getDecididoEn());
    }

    @Test
    void unFolioEnDosEnviosDelMismoInformeLosDejaPropuestaALosDos() {
        recibir(fila("999905776115", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312104"),
                fila("999905776116", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312104"));
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean()))
                .thenReturn(List.of(gd(46301, 312104, "2026-11-24", "Paine", "csNo")));

        service.clasificarPendientes(SAMEX, AHORA);

        for (String numero : List.of("999905776115", "999905776116")) {
            EnvioPortal envio = envio(numero);
            assertEquals(DecisionEnvio.PROPUESTA, envio.getDecision(), numero);
            assertEquals(List.of(312104L), envio.foliosGd());
            assertTrue(envio.getMotivo().contains("312104"), envio.getMotivo());
        }
        assertTrue(envio("999905776115").getMotivo().contains("999905776116"));
    }

    @Test
    void unFolioQueYaEraDeOtroEnvioDejaPropuestaALosDos() {
        recibir(fila("999905776115", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312104"));
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean()))
                .thenReturn(List.of(gd(46301, 312104, "2026-11-24", "Paine", "csNo")));
        service.clasificarPendientes(SAMEX, AHORA);
        assertEquals(DecisionEnvio.GUIA, envio("999905776115").getDecision());

        recibir(fila("999905776116", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312104"));
        service.clasificarPendientes(SAMEX, AHORA.plusSeconds(3600));

        assertEquals(DecisionEnvio.PROPUESTA, envio("999905776116").getDecision());
        EnvioPortal anterior = envio("999905776115");
        assertEquals(DecisionEnvio.PROPUESTA, anterior.getDecision());
        assertTrue(anterior.getMotivo().contains("999905776116"), anterior.getMotivo());
    }

    @Test
    void elDocumentoDeAnulacionNoCuentaComoGd() {
        // SAP crea un documento de anulación con el mismo folio; Cancelled eq 'tNO' no lo saca.
        recibir(fila("999905776115", "SANTIAGO", "PAINE", "CLIENTE FINAL", "312104"));
        when(sapClient.fetchGuiasPorFolio(any(), anyBoolean()))
                .thenReturn(List.of(gd(46302, 312104, "2026-11-24", "Paine", "csCancellation")));

        service.clasificarPendientes(SAMEX, AHORA);

        assertEquals(DecisionEnvio.SIN_GUIA, envio("999905776115").getDecision());
    }

    @Test
    void sinEnviosPorClasificarNoSeLlamaASap() {
        Clasificados nada = service.clasificarPendientes(SAMEX, AHORA);

        assertTrue(nada.porDecision().isEmpty());
        assertEquals(0, nada.sinClasificar());
        verify(sapClient, times(0)).fetchGuiasPorFolio(any(), anyBoolean());
        assertFalse(repository.findAll().stream().anyMatch(e -> e.getDecision() != null));
    }
}
