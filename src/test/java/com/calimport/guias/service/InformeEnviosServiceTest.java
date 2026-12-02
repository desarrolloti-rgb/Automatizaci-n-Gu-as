package com.calimport.guias.service;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import com.calimport.guias.model.EnvioPortal;
import com.calimport.guias.model.EstadoGuia;
import com.calimport.guias.model.Guia;
import com.calimport.guias.repository.EnvioPortalRepository;
import com.calimport.guias.repository.GuiaRepository;
import com.calimport.guias.service.InformeEnviosService.Descartado;
import com.calimport.guias.service.InformeEnviosService.FilaInforme;
import com.calimport.guias.service.InformeEnviosService.InformeRecibido;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El informe de envíos de Samex ("Reporte envios completo") tal como lo guarda el backend: una fila
 * por envío, que se refresca en cada corrida. Contra H2 con las migraciones reales, porque la unicidad
 * por transportista y número la garantiza la base.
 */
@SpringBootTest
@Transactional
class InformeEnviosServiceTest {

    private static final String SAMEX = "SAMEX";
    private static final Instant AHORA = Instant.parse("2026-12-01T15:00:00Z");

    @Autowired
    private InformeEnviosService service;

    @Autowired
    private EnvioPortalRepository repository;

    @Autowired
    private GuiaRepository guiaRepository;

    /** Una fila como la manda el lector: un envío a un cliente con el folio de su GD y su OC. */
    private static FilaInforme fila(String numero) {
        return new FilaInforme(numero, "2026-11-24T18:21:43Z", "SANTIAGO", "PAINE", "EXPRESO", "CLIENTE FINAL",
                List.of("30004178", "312104"), "En Reparto", null, 1);
    }

    private EnvioPortal guardado(String numero) {
        return repository.findByTransportistaAndNumero(SAMEX, numero).orElseThrow();
    }

    @Test
    void guardaUnaFilaPorEnvioConLoQueTraeElInforme() {
        InformeRecibido recibido = service.recibir(SAMEX, List.of(fila("999905776115")), AHORA);

        assertEquals(new InformeRecibido(1, 1, List.of(), List.of("999905776115")), recibido);
        EnvioPortal envio = guardado("999905776115");
        assertEquals(Instant.parse("2026-11-24T18:21:43Z"), envio.getFechaEmision());
        assertEquals("SANTIAGO", envio.getAgenciaOrigen());
        assertEquals("PAINE", envio.getComunaDestino());
        assertEquals("EXPRESO", envio.getServicio());
        assertEquals("CLIENTE FINAL", envio.getReferencia());
        assertEquals("30004178, 312104", envio.getDocumentos());
        assertEquals(List.of("30004178", "312104"), envio.documentos());
        assertEquals("En Reparto", envio.getEstadoPortal());
        assertNull(envio.getFechaEntrega());
        assertEquals(1, envio.getBultos());
        assertEquals(AHORA, envio.getPrimeraVez());
        assertEquals(AHORA, envio.getUltimaVez());
    }

    @Test
    void recibirDosVecesElMismoEnvioDejaUnaSolaFilaConLoUltimo() {
        service.recibir(SAMEX, List.of(fila("999905776115")), AHORA);
        Instant despues = AHORA.plusSeconds(3600);
        FilaInforme entregado = new FilaInforme("999905776115", "2026-11-24T18:21:43Z", "SANTIAGO", "PAINE",
                "EXPRESO", "CLIENTE FINAL", List.of("30004178", "312104"), "Entregada", "2026-11-25T14:30:00Z", 1);

        InformeRecibido recibido = service.recibir(SAMEX, List.of(entregado), despues);

        assertEquals(new InformeRecibido(1, 0, List.of(), List.of("999905776115")), recibido);
        assertEquals(1, repository.count());
        EnvioPortal envio = guardado("999905776115");
        assertEquals("Entregada", envio.getEstadoPortal());
        assertEquals(Instant.parse("2026-11-25T14:30:00Z"), envio.getFechaEntrega());
        assertEquals(AHORA, envio.getPrimeraVez());
        assertEquals(despues, envio.getUltimaVez());
    }

    @Test
    void elMismoEnvioDosVecesEnUnInformeQuedaUnaVezConLaUltimaFila() {
        FilaInforme primera = fila("999905776115");
        FilaInforme ultima = new FilaInforme("999905776115", "2026-11-24T18:21:43Z", "SANTIAGO", "PAINE",
                "EXPRESO", "CLIENTE FINAL", List.of("312104"), "En Destino", null, 2);

        InformeRecibido recibido = service.recibir(SAMEX, List.of(primera, ultima), AHORA);

        assertEquals(1, recibido.recibidos());
        assertEquals(1, repository.count());
        assertEquals("En Destino", guardado("999905776115").getEstadoPortal());
        assertEquals(2, guardado("999905776115").getBultos());
    }

    @Test
    void unaFilaInvalidaSeDescartaConSuMotivoSinTumbarElResto() {
        FilaInforme sinNumero = new FilaInforme(" ", "2026-11-24T18:21:43Z", "SANTIAGO", "PAINE", "EXPRESO",
                "CLIENTE FINAL", List.of("312104"), "En Reparto", null, 1);
        FilaInforme numeroRaro = new FilaInforme("9999'; DROP", "2026-11-24T18:21:43Z", "SANTIAGO", "PAINE",
                "EXPRESO", "CLIENTE FINAL", List.of("312104"), "En Reparto", null, 1);
        FilaInforme emisionIlegible = new FilaInforme("999905776116", "24/11/2026", "SANTIAGO", "PAINE",
                "EXPRESO", "CLIENTE FINAL", List.of("312104"), "En Reparto", null, 1);
        FilaInforme entregaIlegible = new FilaInforme("999905776117", "2026-11-24T18:21:43Z", "SANTIAGO",
                "PAINE", "EXPRESO", "CLIENTE FINAL", List.of("312104"), "Entregada", "ayer", 1);
        FilaInforme bultosNegativos = new FilaInforme("999905776118", "2026-11-24T18:21:43Z", "SANTIAGO",
                "PAINE", "EXPRESO", "CLIENTE FINAL", List.of("312104"), "En Reparto", null, -1);

        InformeRecibido recibido = service.recibir(SAMEX, List.of(sinNumero, numeroRaro, emisionIlegible,
                entregaIlegible, bultosNegativos, fila("999905776115")), AHORA);

        assertEquals(1, recibido.recibidos());
        assertEquals(1, repository.count());
        assertEquals(List.of("fila 1", "fila 2", "999905776116", "999905776117", "999905776118"),
                recibido.descartados().stream().map(Descartado::envio).toList());
        assertTrue(recibido.descartados().get(0).motivo().contains("número"));
        assertTrue(recibido.descartados().get(2).motivo().contains("emisión"));
        assertTrue(recibido.descartados().get(3).motivo().contains("entrega"));
        assertTrue(recibido.descartados().get(4).motivo().contains("bultos"));
    }

    @Test
    void unaFilaNulaSeDescartaSinTumbarElResto() {
        java.util.ArrayList<FilaInforme> filas = new java.util.ArrayList<>();
        filas.add(null);
        filas.add(fila("999905776115"));

        InformeRecibido recibido = service.recibir(SAMEX, filas, AHORA);

        assertEquals(1, recibido.recibidos());
        assertEquals("fila 1", recibido.descartados().get(0).envio());
    }

    @Test
    void losTextosLargosSeRecortanYLosDocumentosRarosNoSeGuardan() {
        String larga = "X".repeat(300);
        FilaInforme rara = new FilaInforme("999905776115", "2026-11-24T18:21:43Z", larga, larga, larga, larga,
                java.util.Arrays.asList("312104", " ", null, "OC175057", "1'; DROP TABLE guia", "4703166982"),
                larga, null, null);

        service.recibir(SAMEX, List.of(rara), AHORA);

        EnvioPortal envio = guardado("999905776115");
        assertEquals(100, envio.getAgenciaOrigen().length());
        assertEquals(100, envio.getComunaDestino().length());
        assertEquals(100, envio.getServicio().length());
        assertEquals(200, envio.getReferencia().length());
        assertEquals(200, envio.getEstadoPortal().length());
        // Lo que no es un número de documento no se guarda: la columna se lee después para buscar en SAP.
        assertEquals(List.of("312104", "OC175057", "4703166982"), envio.documentos());
        assertNull(envio.getBultos());
    }

    @Test
    void recibirElInformeNoTocaNingunaGuia() {
        Guia guia = guiaRepository.saveAndFlush(new Guia(9100, 312104L, "Cliente", "Direccion"));
        long guias = guiaRepository.count();

        service.recibir(SAMEX, List.of(fila("999905776115")), AHORA);

        Guia igual = guiaRepository.findById(guia.getId()).orElseThrow();
        assertEquals(EstadoGuia.PENDIENTE, igual.getEstado());
        assertNull(igual.getTransportista());
        assertEquals(guias, guiaRepository.count());
    }

    @Test
    void unInformeVacioNoHaceNada() {
        assertEquals(new InformeRecibido(0, 0, List.of(), List.of()), service.recibir(SAMEX, List.of(), AHORA));
        assertEquals(new InformeRecibido(0, 0, List.of(), List.of()), service.recibir(SAMEX, null, AHORA));
        assertEquals(0, repository.count());
    }
}
