package com.calimport.guias.service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.model.EnvioPortal;
import com.calimport.guias.service.ClasificadorEnvios.Clasificacion;
import com.calimport.guias.service.ClasificadorEnvios.GdCandidata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Las reglas que deciden a qué GD corresponde un envío del informe de Samex (D-05 del plan
 * asociacion-envios-samex). Los casos salen de los envíos reales de noviembre de 2026, con datos
 * inventados.
 */
class ClasificadorEnviosTest {

    private static final Set<String> SANTIAGO = Set.of("SANTIAGO");
    /** 2026-11-24 15:21 en Chile: el envío se creó ese día. */
    private static final Instant EMISION = Instant.parse("2026-11-24T18:21:43Z");

    private static EnvioPortal envio(String agencia, String comuna, String referencia, String... documentos) {
        EnvioPortal envio = new EnvioPortal("SAMEX", "999905776115", EMISION);
        envio.setFechaEmision(EMISION);
        envio.setAgenciaOrigen(agencia);
        envio.setComunaDestino(comuna);
        envio.setReferencia(referencia);
        envio.setDocumentos(List.of(documentos));
        return envio;
    }

    private static EnvioPortal aCliente(String... documentos) {
        return envio("SANTIAGO", "PAINE", "CLIENTE FINAL", documentos);
    }

    private static GdCandidata gd(long folio, LocalDate fecha, String direccion) {
        return new GdCandidata((int) folio - 300000, folio, fecha, direccion);
    }

    private static Map<Long, List<GdCandidata>> enSap(GdCandidata... gds) {
        Map<Long, List<GdCandidata>> porFolio = new java.util.HashMap<>();
        for (GdCandidata gd : gds) {
            porFolio.computeIfAbsent(gd.folio(), f -> new java.util.ArrayList<>()).add(gd);
        }
        return porFolio;
    }

    private static final LocalDate DIA = LocalDate.of(2026, 11, 24);

    // --- lo que se asocia solo ---

    @Test
    void elFolioDeUnaGdDelMismoDiaYMismaComunaEsSuGuia() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("30004178", "312104"),
                enSap(gd(312104, DIA, "Camino Huelquen 1234, Paine")), SANTIAGO);

        assertEquals(new Clasificacion(DecisionEnvio.GUIA, null, List.of(312104L)), c);
    }

    @Test
    void unaGdDeHastaSieteDiasAntesSirve() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("312104"),
                enSap(gd(312104, DIA.minusDays(7), "Paine")), SANTIAGO);

        assertEquals(DecisionEnvio.GUIA, c.decision());
    }

    @Test
    void laComunaSeComparaSinTildesNiPuntuacion() {
        EnvioPortal aVina = envio("SANTIAGO", "VIÑA DEL MAR", "CLIENTE FINAL", "311554");

        Clasificacion c = ClasificadorEnvios.clasificar(aVina,
                enSap(gd(311554, DIA, "DESPACHAR A: Av. Libertad 123, Comuna: Vina del Mar.")), SANTIAGO);

        assertEquals(DecisionEnvio.GUIA, c.decision());
    }

    @Test
    void unEnvioConDosGuiasLasLlevaAmbas() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("311903", "311904"),
                enSap(gd(311903, DIA, "Paine"), gd(311904, DIA, "Paine")), SANTIAGO);

        assertEquals(new Clasificacion(DecisionEnvio.GUIA, null, List.of(311903L, 311904L)), c);
    }

    @Test
    void unaGdFueraDeFechaJuntoAOtraQueSirveSeIgnora() {
        // El otro número puede ser una OC que coincide con el folio de una GD vieja.
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("312104", "290001"),
                enSap(gd(312104, DIA, "Paine"), gd(290001, LocalDate.of(2025, 3, 1), "Arica")), SANTIAGO);

        assertEquals(new Clasificacion(DecisionEnvio.GUIA, null, List.of(312104L)), c);
    }

    @Test
    void unTrasladoConUnaGdQueSirveTambienEsGuia() {
        Clasificacion c = ClasificadorEnvios.clasificar(envio("SANTIAGO", "PAINE", "TRASLADO SUCURSAL", "312104"),
                enSap(gd(312104, DIA, "Paine")), SANTIAGO);

        assertEquals(DecisionEnvio.GUIA, c.decision());
    }

    // --- lo que decide bodega ---

    @Test
    void conOtraComunaQuedaPropuesta() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("312104"),
                enSap(gd(312104, DIA, "Av. Matta 500, Santiago")), SANTIAGO);

        assertEquals(DecisionEnvio.PROPUESTA, c.decision());
        assertEquals(List.of(312104L), c.folios());
        assertTrue(c.motivo().contains("PAINE"), c.motivo());
        assertTrue(c.motivo().contains("312104"), c.motivo());
    }

    @Test
    void laComunaTieneQueSerUnaPalabraCompletaNoUnPedazo() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("312104"),
                enSap(gd(312104, DIA, "Pasaje Painemal 12, Lampa")), SANTIAGO);

        assertEquals(DecisionEnvio.PROPUESTA, c.decision());
    }

    @Test
    void sinComunaEnSamexQuedaPropuesta() {
        Clasificacion c = ClasificadorEnvios.clasificar(envio("SANTIAGO", null, "CLIENTE FINAL", "312104"),
                enSap(gd(312104, DIA, "Paine")), SANTIAGO);

        assertEquals(DecisionEnvio.PROPUESTA, c.decision());
        assertTrue(c.motivo().contains("comuna"), c.motivo());
    }

    @Test
    void siUnaDeDosGuiasNoCalzaLaComunaQuedanLasDosPropuestas() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("311903", "311904"),
                enSap(gd(311903, DIA, "Paine"), gd(311904, DIA, "Temuco")), SANTIAGO);

        assertEquals(new Clasificacion(DecisionEnvio.PROPUESTA, c.motivo(), List.of(311903L, 311904L)), c);
        assertTrue(c.motivo().contains("311904"), c.motivo());
    }

    // --- lo que no tiene guía ---

    @Test
    void unaGdDeOchoDiasAntesNoSirve() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("312104"),
                enSap(gd(312104, DIA.minusDays(8), "Paine")), SANTIAGO);

        assertEquals(DecisionEnvio.SIN_GUIA, c.decision());
        assertEquals(List.of(), c.folios());
        assertTrue(c.motivo().contains("8 días antes"), c.motivo());
    }

    @Test
    void unaGdPosteriorAlEnvioNoSirve() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("312104"),
                enSap(gd(312104, DIA.plusDays(1), "Paine")), SANTIAGO);

        assertEquals(DecisionEnvio.SIN_GUIA, c.decision());
        assertTrue(c.motivo().contains("después"), c.motivo());
    }

    @Test
    void sinNingunaGdEnSapNoTieneGuia() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("30004178", "600398"), enSap(), SANTIAGO);

        assertEquals(DecisionEnvio.SIN_GUIA, c.decision());
        assertTrue(c.motivo().contains("30004178"), c.motivo());
    }

    @Test
    void unFolioDeDosDocumentosEnSapNoSeUsa() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente("312104"),
                enSap(gd(312104, DIA, "Paine"), new GdCandidata(1, 312104, DIA, "Paine")), SANTIAGO);

        assertEquals(DecisionEnvio.SIN_GUIA, c.decision());
        assertTrue(c.motivo().contains("2 guías"), c.motivo());
    }

    @Test
    void sinNumerosDeDocumentoNoTieneGuia() {
        Clasificacion c = ClasificadorEnvios.clasificar(aCliente(), enSap(), SANTIAGO);

        assertEquals(DecisionEnvio.SIN_GUIA, c.decision());
        assertTrue(c.motivo().contains("documento"), c.motivo());
    }

    @Test
    void unTrasladoSinGdEsTraslado() {
        // REF1 se escribe a mano: "TRASLAADO SUCURSAL" es real.
        Clasificacion c = ClasificadorEnvios.clasificar(envio("SANTIAGO", "ANTOFAGASTA", "TRASLAADO SUCURSAL",
                "312252"), enSap(), SANTIAGO);

        assertEquals(new Clasificacion(DecisionEnvio.TRASLADO, null, List.of()), c);
    }

    @Test
    void loQueSamexRecibioEnOtraAgenciaNoSeMira() {
        Clasificacion c = ClasificadorEnvios.clasificar(envio("CONCEPCION", "LOS ANGELES", "CLIENTE FINAL", "311532"),
                enSap(gd(311532, DIA, "Los Angeles")), SANTIAGO);

        assertEquals(DecisionEnvio.OTRA_AGENCIA, c.decision());
        assertTrue(c.motivo().contains("CONCEPCION"), c.motivo());
    }

    @Test
    void sinAgenciaDeOrigenTampocoSeMira() {
        Clasificacion c = ClasificadorEnvios.clasificar(envio(null, "PAINE", "CLIENTE FINAL", "312104"),
                enSap(gd(312104, DIA, "Paine")), SANTIAGO);

        assertEquals(DecisionEnvio.OTRA_AGENCIA, c.decision());
    }

    @Test
    void laAgenciaSeComparaSinTildesNiMayusculas() {
        Clasificacion c = ClasificadorEnvios.clasificar(envio("Concepción", "TEMUCO", "CLIENTE FINAL", "311916"),
                enSap(gd(311916, DIA, "Temuco")), Set.of("CONCEPCION"));

        assertEquals(DecisionEnvio.GUIA, c.decision());
    }

    // --- qué números se buscan en SAP ---

    @Test
    void seBuscanSoloLosNumerosQueCabenEnUnFolio() {
        // FolioNumber es un entero de 32 bits en SAP: un número más grande (una OC de 10 dígitos,
        // hay 15 en noviembre) no puede ser folio, y preguntarlo haría fallar la consulta entera.
        assertEquals(List.of(312104L, 311994L, 2147483647L),
                ClasificadorEnvios.foliosCandidatos(List.of("312104", "OC175057", "0311994", "4703166982",
                        "2147483647", "2147483648", "12345678901", "312104")));
        assertEquals(List.of(), ClasificadorEnvios.foliosCandidatos(List.of()));
    }

    @Test
    void normalizarDejaMayusculasSinTildesNiSignos() {
        assertEquals("VINA DEL MAR", ClasificadorEnvios.normalizar("  Viña del  Mar. "));
        assertEquals("SAN FRANCISCO DE MOSTAZAL", ClasificadorEnvios.normalizar("San Francisco de Mostazal"));
        assertNull(ClasificadorEnvios.normalizar(" "));
    }
}
