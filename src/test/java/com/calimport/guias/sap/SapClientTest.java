package com.calimport.guias.sap;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * El reintento con sesión nueva del PATCH de estado. La llamada HTTP en sí queda dentro de
 * {@code executeWithSession}, que acá se simula: lo que se prueba es qué se hace cuando SAP
 * la rechaza.
 */
@ExtendWith(MockitoExtension.class)
class SapClientTest {

    @Mock
    private SapSessionManager sessionManager;

    private static HttpClientErrorException badRequest() {
        return HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "Bad Request", null,
                "{\"error\":{\"code\":-1116}}".getBytes(), null);
    }

    @Test
    void anteUn400DescartaLaSesionYReintentaUnaVez() {
        // Caso real: la sesión abierta quedó inservible y cualquier sesión nueva funcionaba.
        when(sessionManager.executeWithSession(any())).thenThrow(badRequest()).thenReturn(null);

        new SapClient(sessionManager).actualizarEstadoLogistico(46263, Map.of("U_EstadoLog", "E"));

        InOrder orden = inOrder(sessionManager);
        orden.verify(sessionManager).executeWithSession(any());
        orden.verify(sessionManager).descartarSesion();
        orden.verify(sessionManager).executeWithSession(any());
    }

    @Test
    void siConSesionNuevaTambienFallaSePropagaParaElReintento() {
        // Entonces el problema son los datos, no la sesión: no se insiste más acá.
        when(sessionManager.executeWithSession(any())).thenThrow(badRequest());

        assertThrows(HttpClientErrorException.BadRequest.class,
                () -> new SapClient(sessionManager).actualizarEstadoLogistico(46263, Map.of("U_EstadoLog", "E")));

        verify(sessionManager, times(2)).executeWithSession(any());
    }

    private static JsonNode pagina(boolean conSiguiente, int... ids) {
        ObjectMapper json = new ObjectMapper();
        ObjectNode pagina = json.createObjectNode();
        ArrayNode value = pagina.putArray("value");
        for (int id : ids) {
            value.addObject().put("EmployeeID", id).put("eMail", "e" + id + "@calimport.cl").put("Active", "tYES");
        }
        if (conSiguiente) {
            pagina.put("odata.nextLink", "EmployeesInfo?$skip=" + ids.length);
        }
        return pagina;
    }

    @Test
    void losEmpleadosSeLeenPaginaPorPagina() {
        // Service Layer entrega 20 por página por defecto: sin seguir el nextLink se perderían.
        when(sessionManager.executeWithSession(any())).thenReturn(pagina(true, 1, 2), pagina(false, 3));

        List<EmpleadoSap> empleados = new SapClient(sessionManager).fetchEmpleados();

        assertEquals(List.of(1, 2, 3), empleados.stream().map(EmpleadoSap::employeeId).toList());
        verify(sessionManager, times(2)).executeWithSession(any());
    }

    @Test
    void unaRespuestaSinValueEsUnError() {
        // Tomarla como "cero empleados" daría de baja a todos los repartidores.
        when(sessionManager.executeWithSession(any())).thenReturn(new ObjectMapper().createObjectNode());

        assertThrows(IllegalStateException.class, () -> new SapClient(sessionManager).fetchEmpleados());
    }

    @Test
    void siSapAceptaNoTocaLaSesion() {
        when(sessionManager.executeWithSession(any())).thenReturn(null);

        new SapClient(sessionManager).actualizarEstadoLogistico(46263, Map.of("U_EstadoLog", "E"));

        verify(sessionManager, never()).descartarSesion();
        verify(sessionManager, times(1)).executeWithSession(any());
    }

    // --- La consulta de guías, contra un Service Layer falso ---

    private final RestClient.Builder clienteFalso = RestClient.builder().baseUrl("https://sap.prueba/b1s/v1");
    private final MockRestServiceServer serviceLayer = MockRestServiceServer.bindTo(clienteFalso).build();

    /** Hace que la petición que arma SapClient llegue de verdad al Service Layer falso. */
    private void conServiceLayerFalso() {
        when(sessionManager.getRestClient()).thenReturn(clienteFalso.build());
        when(sessionManager.executeWithSession(any())).thenAnswer(invocacion ->
                invocacion.<SapSessionManager.SapRequest<?>>getArgument(0).execute("B1SESSION=prueba"));
    }

    /** Una consulta a DeliveryNotes, con sus parámetros decodificados: el $filter como lo lee SAP. */
    private static RequestMatcher consultaDeGuias(Consumer<Map<String, String>> verificar) {
        return pedido -> {
            assertEquals("/b1s/v1/DeliveryNotes", pedido.getURI().getPath());
            verificar.accept(parametros(pedido));
        };
    }

    private static Map<String, String> parametros(ClientHttpRequest pedido) {
        Map<String, String> parametros = new LinkedHashMap<>();
        for (String par : pedido.getURI().getRawQuery().split("&")) {
            int igual = par.indexOf('=');
            parametros.put(URLDecoder.decode(par.substring(0, igual), StandardCharsets.UTF_8),
                    URLDecoder.decode(par.substring(igual + 1), StandardCharsets.UTF_8));
        }
        return parametros;
    }

    private static List<Integer> docEntries(JsonNode respuesta) {
        List<Integer> ids = new ArrayList<>();
        respuesta.get("value").forEach(fila -> ids.add(fila.get("DocEntry").asInt()));
        return ids;
    }

    @Test
    void laConsultaDeGuiasTraeLasCerradasPeroNoLasAnuladas() {
        // "Guía y factura" cierra la guía en SAP antes del despacho: exigir que siguiera abierta la
        // dejaba fuera del portal. Las anuladas siguen fuera, con el mismo filtro que usa el
        // informe del Panel de Facturadores sobre DeliveryNotes.
        conServiceLayerFalso();
        serviceLayer.expect(consultaDeGuias(p -> {
                    assertEquals("DocDate ge '2026-11-01' and Cancelled eq 'tNO' and DocDate le '2026-11-30'"
                            + " and (U_EstadoLog eq 'P' or U_EstadoLog eq null) and (Series eq 11)", p.get("$filter"));
                    assertEquals("DocEntry,FolioNumber,DocDate,CardName,Address,Address2,Comments,ClosingRemarks,"
                            + "DocumentStatus,CancelStatus,U_Despachador", p.get("$select"));
                    assertEquals("DocEntry", p.get("$orderby"));
                    assertNull(p.get("$skip"));
                }))
                .andExpect(header("Cookie", "B1SESSION=prueba"))
                .andExpect(header("Prefer", "odata.maxpagesize=100"))
                .andRespond(withSuccess("{\"value\":[]}", MediaType.APPLICATION_JSON));

        new SapClient(sessionManager).fetchGuiasDeDespacho(
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), "Series eq 11", true);

        serviceLayer.verify();
    }

    /** El $filter de fetchGuiasDeDespacho(2026-11-30, null, "", true). */
    private static final String FILTRO_HOY =
            "DocDate ge '2026-11-30' and Cancelled eq 'tNO' and (U_EstadoLog eq 'P' or U_EstadoLog eq null)";

    @Test
    void lasGuiasSeLeenPaginaPorPagina() {
        // Service Layer entrega 20 por página si no se le pide otra cosa. Antes se leía solo la
        // primera, y en un día con más guías pendientes el resto no llegaba nunca.
        //
        // La siguiente página se pide desde el último DocEntry y no con $skip: si mientras se lee
        // una guía de la primera página cambia de estado (la retira un repartidor), deja de calzar
        // con el filtro y $skip se saltaría la que venía después.
        conServiceLayerFalso();
        serviceLayer.expect(consultaDeGuias(p -> assertEquals(FILTRO_HOY, p.get("$filter"))))
                .andRespond(withSuccess("{\"value\":[{\"DocEntry\":1},{\"DocEntry\":2}],"
                        + "\"odata.nextLink\":\"DeliveryNotes?$skip=2\"}", MediaType.APPLICATION_JSON));
        serviceLayer.expect(consultaDeGuias(p -> assertEquals(FILTRO_HOY + " and DocEntry gt 2", p.get("$filter"))))
                .andRespond(withSuccess("{\"value\":[{\"DocEntry\":3}]}", MediaType.APPLICATION_JSON));

        JsonNode guias = new SapClient(sessionManager)
                .fetchGuiasDeDespacho(LocalDate.of(2026, 11, 30), null, "", true);

        assertEquals(List.of(1, 2, 3), docEntries(guias));
        serviceLayer.verify();
    }

    @Test
    void unaPaginaSinDocEntryNoPermiteSeguir() {
        // Sin el último DocEntry no hay desde dónde pedir la página siguiente.
        conServiceLayerFalso();
        serviceLayer.expect(consultaDeGuias(p -> assertEquals(FILTRO_HOY, p.get("$filter"))))
                .andRespond(withSuccess("{\"value\":[{\"FolioNumber\":250}],\"odata.nextLink\":\"DeliveryNotes?$skip=1\"}",
                        MediaType.APPLICATION_JSON));

        SapClient cliente = new SapClient(sessionManager);
        assertThrows(IllegalStateException.class,
                () -> cliente.fetchGuiasDeDespacho(LocalDate.of(2026, 11, 30), null, "", true));
    }

    @Test
    void unaPaginaSinValueDespuesDeLaPrimeraEsUnError() {
        // Tomarla como "no hay más" dejaría guías fuera sin aviso, que es justo lo que se arregla.
        conServiceLayerFalso();
        serviceLayer.expect(consultaDeGuias(p -> assertEquals(FILTRO_HOY, p.get("$filter"))))
                .andRespond(withSuccess("{\"value\":[{\"DocEntry\":1}],\"odata.nextLink\":\"DeliveryNotes?$skip=1\"}",
                        MediaType.APPLICATION_JSON));
        serviceLayer.expect(consultaDeGuias(p -> assertEquals(FILTRO_HOY + " and DocEntry gt 1", p.get("$filter"))))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        SapClient cliente = new SapClient(sessionManager);
        assertThrows(IllegalStateException.class,
                () -> cliente.fetchGuiasDeDespacho(LocalDate.of(2026, 11, 30), null, "", true));
    }

    // --- Las guías por folio: las que nombra un envío de Samex (plan asociacion-envios-samex) ---

    @Test
    void lasGuiasPorFolioNoFiltranSerieNiEstadoPeroSiLasAnuladas() {
        // La GD de un envío de Samex puede ser de otra serie y estar cerrada: que Samex tenga el
        // envío prueba que salió. U_EstadoLog se pide para no pisar una guía que tomó otro.
        conServiceLayerFalso();
        serviceLayer.expect(consultaDeGuias(p -> {
                    assertEquals("Cancelled eq 'tNO' and (FolioNumber eq 312104 or FolioNumber eq 311903)",
                            p.get("$filter"));
                    assertEquals("DocEntry,FolioNumber,DocDate,CardName,Address,Address2,Comments,ClosingRemarks,"
                            + "DocumentStatus,CancelStatus,U_Despachador,U_EstadoLog", p.get("$select"));
                }))
                .andExpect(header("Prefer", "odata.maxpagesize=100"))
                .andRespond(withSuccess("{\"value\":[{\"DocEntry\":46301,\"FolioNumber\":312104}]}",
                        MediaType.APPLICATION_JSON));

        List<JsonNode> guias = new SapClient(sessionManager).fetchGuiasPorFolio(List.of(312104L, 311903L), true);

        assertEquals(1, guias.size());
        assertEquals(46301, guias.get(0).get("DocEntry").asInt());
        serviceLayer.verify();
    }

    @Test
    void sinLosUdfLasGuiasPorFolioNoLosPiden() {
        // Nombrar un UDF que no existe hace que SAP rechace la consulta entera con 400.
        conServiceLayerFalso();
        serviceLayer.expect(consultaDeGuias(p -> assertEquals(
                        "DocEntry,FolioNumber,DocDate,CardName,Address,Address2,Comments,ClosingRemarks,"
                                + "DocumentStatus,CancelStatus", p.get("$select"))))
                .andRespond(withSuccess("{\"value\":[]}", MediaType.APPLICATION_JSON));

        new SapClient(sessionManager).fetchGuiasPorFolio(List.of(312104L), false);

        serviceLayer.verify();
    }

    @Test
    void lasGuiasPorFolioSePidenDeAQuince() {
        // Un $filter con cientos de "or" es una URL que el servidor puede rechazar por larga.
        conServiceLayerFalso();
        List<Long> folios = new ArrayList<>();
        for (long folio = 312001; folio <= 312016; folio++) {
            folios.add(folio);
        }
        serviceLayer.expect(consultaDeGuias(p -> {
                    assertEquals(15, p.get("$filter").split(" or ").length);
                    assertTrue(p.get("$filter").contains("FolioNumber eq 312015"));
                }))
                .andRespond(withSuccess("{\"value\":[{\"DocEntry\":1,\"FolioNumber\":312001}]}",
                        MediaType.APPLICATION_JSON));
        serviceLayer.expect(consultaDeGuias(p -> assertEquals(
                        "Cancelled eq 'tNO' and (FolioNumber eq 312016)", p.get("$filter"))))
                .andRespond(withSuccess("{\"value\":[{\"DocEntry\":2,\"FolioNumber\":312016}]}",
                        MediaType.APPLICATION_JSON));

        List<JsonNode> guias = new SapClient(sessionManager).fetchGuiasPorFolio(folios, true);

        assertEquals(2, guias.size());
        serviceLayer.verify();
    }

    @Test
    void sinFoliosNoSeLlamaASap() {
        assertEquals(List.of(), new SapClient(sessionManager).fetchGuiasPorFolio(List.of(), true));

        verify(sessionManager, never()).executeWithSession(any());
    }

    @Test
    void unaRespuestaPorFolioSinValueOConOtraPaginaEsUnError() {
        // Tomarla como "ninguna GD" dejaría el envío sin guía sin que nadie se entere. Y 15 folios
        // no pueden dar más de 100 guías: si SAP dice que hay otra página, algo anda mal.
        conServiceLayerFalso();
        serviceLayer.expect(consultaDeGuias(p -> { }))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        serviceLayer.expect(consultaDeGuias(p -> { }))
                .andRespond(withSuccess("{\"value\":[],\"odata.nextLink\":\"DeliveryNotes?$skip=100\"}",
                        MediaType.APPLICATION_JSON));

        SapClient cliente = new SapClient(sessionManager);
        assertThrows(IllegalStateException.class, () -> cliente.fetchGuiasPorFolio(List.of(312104L), true));
        assertThrows(IllegalStateException.class, () -> cliente.fetchGuiasPorFolio(List.of(312104L), true));
    }

    @Test
    void unaPrimeraPaginaSinValueSeDevuelveComoLlego() {
        // La sincronización ya la informa ("SAP no devolvió un arreglo 'value'") sin caerse.
        conServiceLayerFalso();
        serviceLayer.expect(consultaDeGuias(p -> assertEquals(FILTRO_HOY, p.get("$filter"))))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        JsonNode respuesta = new SapClient(sessionManager)
                .fetchGuiasDeDespacho(LocalDate.of(2026, 11, 30), null, "", true);

        assertFalse(respuesta.has("value"));
    }
}
