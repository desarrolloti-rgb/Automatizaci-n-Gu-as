package com.calimport.guias.service;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;

import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.model.EnvioPortal;
import com.calimport.guias.repository.EnvioPortalRepository;
import com.calimport.guias.service.RevisionEnviosService.EnvioPorRevisar;
import com.calimport.guias.service.RevisionEnviosService.InformeVista;
import com.calimport.guias.utils.ApiException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lo que bodega ve y hace con los envíos del informe de Samex que no se asocian solos (A-07 del plan
 * asociacion-envios-samex): las propuestas y los que no tienen guía, confirmarlos con un folio y
 * descartarlos.
 */
@SpringBootTest
@Transactional
class RevisionEnviosServiceTest {

    private static final String SAMEX = "SAMEX";
    private static final Instant AHORA = Instant.parse("2026-12-01T15:00:00Z");

    @Autowired
    private RevisionEnviosService service;

    @Autowired
    private EnvioPortalRepository repository;

    private EnvioPortal envio(String numero, String emision, DecisionEnvio decision, String motivo, Long... folios) {
        EnvioPortal envio = new EnvioPortal(SAMEX, numero, AHORA);
        envio.setFechaEmision(Instant.parse(emision));
        envio.setAgenciaOrigen("SANTIAGO");
        envio.setComunaDestino("TILTIL");
        envio.setReferencia("CLIENTE FINAL");
        envio.setDocumentos(Arrays.stream(folios).map(String::valueOf).toList());
        envio.setEstadoPortal("En Reparto");
        envio.decidir(decision, motivo, List.of(folios), AHORA);
        return repository.saveAndFlush(envio);
    }

    private EnvioPortal guardado(String numero) {
        return repository.findByTransportistaAndNumero(SAMEX, numero).orElseThrow();
    }

    // --- lo que ve bodega ---

    @Test
    void bodegaVeLasPropuestasYLosSinGuiaDeLaVentanaYCuantosSeIgnoraron() {
        envio("999900000102", "2026-11-25T15:00:00Z", DecisionEnvio.SIN_GUIA, "ningún número es una GD");
        envio("999900000101", "2026-11-24T15:00:00Z", DecisionEnvio.PROPUESTA, "la comuna no calza", 311642L);
        envio("999900000103", "2026-11-24T15:00:00Z", DecisionEnvio.GUIA, null, 312104L);
        envio("999900000104", "2026-11-24T15:00:00Z", DecisionEnvio.TRASLADO, null);
        envio("999900000105", "2026-11-24T15:00:00Z", DecisionEnvio.TRASLADO, null);
        envio("999900000106", "2026-11-24T15:00:00Z", DecisionEnvio.OTRA_AGENCIA, "lo recibió en CONCEPCION");
        envio("999900000107", "2026-11-24T15:00:00Z", DecisionEnvio.DESCARTADO, "descartado por bodega");
        // Fuera de la ventana de 60 días: ya no se muestra.
        envio("999900000108", "2026-09-01T15:00:00Z", DecisionEnvio.PROPUESTA, "viejo", 300001L);

        InformeVista vista = service.vista(SAMEX, AHORA);

        assertEquals(List.of("999900000101", "999900000102"),
                vista.porRevisar().stream().map(EnvioPorRevisar::numero).toList());
        EnvioPorRevisar propuesta = vista.porRevisar().get(0);
        assertEquals(DecisionEnvio.PROPUESTA, propuesta.decision());
        assertEquals("la comuna no calza", propuesta.motivo());
        assertEquals(List.of(311642L), propuesta.foliosGd());
        assertEquals(List.of("311642"), propuesta.documentos());
        assertEquals("TILTIL", propuesta.comunaDestino());
        assertEquals(2, vista.traslados());
        assertEquals(1, vista.deOtraAgencia());
        assertEquals(AHORA, vista.ultimoInforme());
    }

    @Test
    void losDescartadosDeLaVentanaVanAparteLosUltimosPrimero() {
        // Para deshacer: un envío descartado, también el de una guía que bodega quitó del portal
        // (A-16), se recupera confirmándolo. Sin verlo en la pantalla no habría cómo.
        envio("999900000201", "2026-11-20T15:00:00Z", DecisionEnvio.DESCARTADO, "descartado por bodega", 311001L);
        EnvioPortal quitada = envio("999900000202", "2026-11-18T15:00:00Z", DecisionEnvio.PROPUESTA, null, 311002L);
        quitada.decidir(DecisionEnvio.DESCARTADO, "bodega quitó del portal la guía folio 311002", List.of(311002L),
                AHORA.plusSeconds(60));
        repository.saveAndFlush(quitada);
        envio("999900000203", "2026-09-01T15:00:00Z", DecisionEnvio.DESCARTADO, "viejo", 300002L);

        InformeVista vista = service.vista(SAMEX, AHORA.plusSeconds(120));

        assertEquals(List.of("999900000202", "999900000201"),
                vista.descartados().stream().map(EnvioPorRevisar::numero).toList());
        assertEquals("bodega quitó del portal la guía folio 311002", vista.descartados().get(0).motivo());
        assertTrue(vista.porRevisar().isEmpty());
    }

    @Test
    void sinInformesLaVistaEstaVacia() {
        InformeVista vista = service.vista(SAMEX, AHORA);

        assertNull(vista.ultimoInforme());
        assertTrue(vista.porRevisar().isEmpty());
    }

    // --- confirmar ---

    @Test
    void confirmarUnaPropuestaLaDejaEnGuiaConSusFolios() {
        envio("999900000101", "2026-11-24T15:00:00Z", DecisionEnvio.PROPUESTA, "la comuna no calza", 311642L);

        EnvioPorRevisar confirmado = service.confirmar(SAMEX, "999900000101", null, AHORA.plusSeconds(60));

        assertEquals(DecisionEnvio.GUIA, confirmado.decision());
        assertTrue(confirmado.confirmadoPorBodega());
        assertEquals(List.of(311642L), confirmado.foliosGd());
        EnvioPortal guardado = guardado("999900000101");
        assertEquals(DecisionEnvio.GUIA, guardado.getDecision());
        assertTrue(guardado.isConfirmadoPorBodega());
        assertEquals(AHORA.plusSeconds(60), guardado.getDecididoEn());
    }

    @Test
    void confirmarConUnFolioDiceCualEsLaGd() {
        // Un envío sin guía: bodega mira el papel y escribe el folio.
        envio("999900000102", "2026-11-25T15:00:00Z", DecisionEnvio.SIN_GUIA, "ningún número es una GD", 30004178L);

        EnvioPorRevisar confirmado = service.confirmar(SAMEX, "999900000102", 312104L, AHORA);

        assertEquals(DecisionEnvio.GUIA, confirmado.decision());
        assertEquals(List.of(312104L), confirmado.foliosGd());
        assertEquals(List.of(312104L), guardado("999900000102").foliosGd());
    }

    @Test
    void unSinGuiaNoSeConfirmaSinFolio() {
        envio("999900000102", "2026-11-25T15:00:00Z", DecisionEnvio.SIN_GUIA, "ningún número es una GD");

        ApiException e = assertThrows(ApiException.class,
                () -> service.confirmar(SAMEX, "999900000102", null, AHORA));

        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
        assertEquals(DecisionEnvio.SIN_GUIA, guardado("999900000102").getDecision());
    }

    @Test
    void unFolioQueNoPuedeSerFolioEs400() {
        envio("999900000102", "2026-11-25T15:00:00Z", DecisionEnvio.SIN_GUIA, "ningún número es una GD");

        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ApiException.class,
                () -> service.confirmar(SAMEX, "999900000102", 0L, AHORA)).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ApiException.class,
                () -> service.confirmar(SAMEX, "999900000102", 4703166982L, AHORA)).getStatus());
    }

    @Test
    void confirmarDosVecesDaLoMismo() {
        envio("999900000101", "2026-11-24T15:00:00Z", DecisionEnvio.PROPUESTA, "la comuna no calza", 311642L);
        service.confirmar(SAMEX, "999900000101", null, AHORA);

        EnvioPorRevisar otraVez = service.confirmar(SAMEX, "999900000101", null, AHORA.plusSeconds(3600));

        assertEquals(DecisionEnvio.GUIA, otraVez.decision());
        assertEquals(AHORA, guardado("999900000101").getDecididoEn());
    }

    @Test
    void loQueNoEstaPorRevisarNoSeConfirmaNiSeDescarta() {
        envio("999900000103", "2026-11-24T15:00:00Z", DecisionEnvio.GUIA, null, 312104L);
        envio("999900000104", "2026-11-24T15:00:00Z", DecisionEnvio.TRASLADO, null);

        assertEquals(HttpStatus.CONFLICT, assertThrows(ApiException.class,
                () -> service.confirmar(SAMEX, "999900000103", null, AHORA)).getStatus());
        assertEquals(HttpStatus.CONFLICT, assertThrows(ApiException.class,
                () -> service.descartar(SAMEX, "999900000103", AHORA)).getStatus());
        assertEquals(HttpStatus.CONFLICT, assertThrows(ApiException.class,
                () -> service.confirmar(SAMEX, "999900000104", 312155L, AHORA)).getStatus());
    }

    @Test
    void unEnvioQueNoExisteEs404() {
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ApiException.class,
                () -> service.confirmar(SAMEX, "999900000999", 312104L, AHORA)).getStatus());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ApiException.class,
                () -> service.descartar(SAMEX, "999900000999", AHORA)).getStatus());
    }

    // --- descartar ---

    @Test
    void descartarLoSacaDeLaListaYDosVecesDaLoMismo() {
        envio("999900000101", "2026-11-24T15:00:00Z", DecisionEnvio.PROPUESTA, "la comuna no calza", 311642L);

        EnvioPorRevisar descartado = service.descartar(SAMEX, "999900000101", AHORA);
        service.descartar(SAMEX, "999900000101", AHORA.plusSeconds(60));

        assertEquals(DecisionEnvio.DESCARTADO, descartado.decision());
        assertEquals(DecisionEnvio.DESCARTADO, guardado("999900000101").getDecision());
        assertEquals(AHORA, guardado("999900000101").getDecididoEn());
        assertTrue(service.vista(SAMEX, AHORA).porRevisar().isEmpty());
    }

    @Test
    void unDescartadoSePuedeConfirmarSiBodegaSeArrepiente() {
        envio("999900000101", "2026-11-24T15:00:00Z", DecisionEnvio.PROPUESTA, "la comuna no calza", 311642L);
        service.descartar(SAMEX, "999900000101", AHORA);

        EnvioPorRevisar confirmado = service.confirmar(SAMEX, "999900000101", 311642L, AHORA.plusSeconds(60));

        assertEquals(DecisionEnvio.GUIA, confirmado.decision());
        assertFalse(service.vista(SAMEX, AHORA).porRevisar().stream()
                .anyMatch(e -> e.numero().equals("999900000101")));
    }
}
