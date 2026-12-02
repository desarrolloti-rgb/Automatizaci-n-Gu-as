package com.calimport.guias.controller;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.calimport.guias.model.EnvioExterno;
import com.calimport.guias.model.Guia;
import com.calimport.guias.utils.ApiException;
import com.calimport.guias.model.ResultadoEnvio;
import com.calimport.guias.model.Rol;
import com.calimport.guias.security.JwtTokenProvider;
import com.calimport.guias.service.EnviosExternosService;
import com.calimport.guias.service.EnviosExternosService.SeguimientoVista;
import com.calimport.guias.service.EnviosExternosService.VistaBodega;
import com.calimport.guias.service.GuiaService;
import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.service.RevisionEnviosService;
import com.calimport.guias.service.RevisionEnviosService.EnvioPorRevisar;
import com.calimport.guias.service.RevisionEnviosService.InformeVista;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Lo que bodega ve y hace de las guías Samex. Todo es del jefe de bodega. */
@SpringBootTest
@AutoConfigureMockMvc
class EnvioExternoControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private EnviosExternosService envios;

    @MockitoBean
    private GuiaService guiaService;

    @MockitoBean
    private RevisionEnviosService revision;

    private String jefe;
    private String repartidor;

    @BeforeEach
    void setUp() {
        jefe = "Bearer " + jwtTokenProvider.generateToken("jefe@calimport.cl", 9, "Jefe Bodega", Rol.JEFE_BODEGA);
        repartidor = "Bearer " + jwtTokenProvider.generateToken("juan@calimport.cl", 7, "Juan Perez", Rol.Despachador);
    }

    @Test
    void bodegaVeElSeguimientoDeLasGuiasSamex() throws Exception {
        Instant hace = Instant.parse("2026-11-23T13:00:00Z");
        when(envios.vistaBodega(eq("SAMEX"), any())).thenReturn(new VistaBodega(hace, 1, List.of(
                new SeguimientoVista(1L, 311994L, "SAMEX", "999905761651", ResultadoEnvio.ASOCIADO, null,
                        "En reparto", null, false, false, hace, hace, false))));

        mockMvc.perform(get("/api/envios-externos").header("Authorization", jefe))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.porBuscar").value(1))
                .andExpect(jsonPath("$.envios[0].numero").value("999905761651"))
                .andExpect(jsonPath("$.envios[0].resultado").value("ASOCIADO"))
                .andExpect(jsonPath("$.envios[0].revisar").value(false));
    }

    @Test
    void bodegaFijaElNumeroDeEnvioAMano() throws Exception {
        when(envios.fijarNumero(1L, "999905761651"))
                .thenReturn(new EnvioExterno(1L, "SAMEX", 311994L, Instant.now()));

        mockMvc.perform(patch("/api/guias/1/envio-externo")
                        .header("Authorization", jefe)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"numero\":\"999905761651\"}"))
                .andExpect(status().isOk());

        verify(envios).fijarNumero(1L, "999905761651");
    }

    // --- los envíos del informe de Samex que no se asocian solos (A-07) ---

    private static EnvioPorRevisar porRevisar(DecisionEnvio decision) {
        return new EnvioPorRevisar("999905726475", Instant.parse("2026-11-09T15:00:00Z"), "SANTIAGO", "TILTIL",
                "CLIENTE FINAL", List.of("311642"), "Entregada", null, decision,
                decision == DecisionEnvio.PROPUESTA ? "la comuna no calza" : null, List.of(311642L),
                decision == DecisionEnvio.GUIA);
    }

    @Test
    void laVistaDeBodegaTraeLosEnviosPorRevisar() throws Exception {
        when(envios.vistaBodega(eq("SAMEX"), any())).thenReturn(new VistaBodega(null, 0, List.of()));
        when(revision.vista(eq("SAMEX"), any())).thenReturn(new InformeVista(Instant.parse("2026-12-01T15:00:00Z"),
                List.of(porRevisar(DecisionEnvio.PROPUESTA)), 30, 9, List.of(porRevisar(DecisionEnvio.DESCARTADO))));

        mockMvc.perform(get("/api/envios-externos").header("Authorization", jefe))
                .andExpect(status().isOk())
                // Lo de antes sigue igual: la tabla de bodega lo lee así.
                .andExpect(jsonPath("$.porBuscar").value(0))
                .andExpect(jsonPath("$.informe.porRevisar[0].numero").value("999905726475"))
                .andExpect(jsonPath("$.informe.porRevisar[0].decision").value("PROPUESTA"))
                .andExpect(jsonPath("$.informe.porRevisar[0].foliosGd[0]").value(311642))
                .andExpect(jsonPath("$.informe.traslados").value(30))
                .andExpect(jsonPath("$.informe.deOtraAgencia").value(9))
                .andExpect(jsonPath("$.informe.descartados[0].decision").value("DESCARTADO"));
    }

    @Test
    void bodegaConfirmaUnEnvioConElFolioDeSuGd() throws Exception {
        when(revision.confirmar(eq("SAMEX"), eq("999905726475"), eq(311642L), any()))
                .thenReturn(porRevisar(DecisionEnvio.GUIA));

        mockMvc.perform(post("/api/envios-externos/999905726475/confirmar")
                        .header("Authorization", jefe)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folio\":311642}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("GUIA"))
                .andExpect(jsonPath("$.confirmadoPorBodega").value(true));
    }

    @Test
    void bodegaConfirmaUnaPropuestaSinEscribirFolio() throws Exception {
        when(revision.confirmar(eq("SAMEX"), eq("999905726475"), isNull(), any()))
                .thenReturn(porRevisar(DecisionEnvio.GUIA));

        mockMvc.perform(post("/api/envios-externos/999905726475/confirmar")
                        .header("Authorization", jefe)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());

        verify(revision).confirmar(eq("SAMEX"), eq("999905726475"), isNull(), any());
    }

    @Test
    void bodegaDescartaUnEnvio() throws Exception {
        when(revision.descartar(eq("SAMEX"), eq("999905726475"), any()))
                .thenReturn(porRevisar(DecisionEnvio.DESCARTADO));

        mockMvc.perform(post("/api/envios-externos/999905726475/descartar").header("Authorization", jefe))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("DESCARTADO"));
    }

    @Test
    void unRepartidorNoConfirmaNiDescarta() throws Exception {
        mockMvc.perform(post("/api/envios-externos/999905726475/confirmar")
                        .header("Authorization", repartidor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folio\":311642}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/envios-externos/999905726475/descartar").header("Authorization", repartidor))
                .andExpect(status().isForbidden());

        verify(revision, never()).confirmar(any(), any(), any(), any());
        verify(revision, never()).descartar(any(), any(), any());
    }

    // --- A-16b: quitar del portal una guía que trajo el informe ---

    @Test
    void bodegaQuitaDelPortalUnaGuiaQueTrajoElInforme() throws Exception {
        Guia quitada = new Guia(46310, 312075L, "Cliente del Sur", "Colon 100, Talcahuano");
        quitada.setTraidaPorInforme(true);
        quitada.setQuitadaEn(Instant.parse("2026-12-02T15:00:00Z"));
        when(envios.quitarDelPortal(eq(5L), any())).thenReturn(quitada);

        mockMvc.perform(post("/api/guias/5/quitar").header("Authorization", jefe))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.traidaPorInforme").value(true))
                .andExpect(jsonPath("$.quitadaEn").exists());
    }

    @Test
    void quitarUnaGuiaQueNoSePuedeEs409() throws Exception {
        when(envios.quitarDelPortal(eq(5L), any())).thenThrow(new ApiException(HttpStatus.CONFLICT,
                "Solo se quita del portal una guía que trajo el informe de un transportista"));

        mockMvc.perform(post("/api/guias/5/quitar").header("Authorization", jefe))
                .andExpect(status().isConflict());
    }

    @Test
    void unRepartidorNoQuitaGuiasDelPortal() throws Exception {
        mockMvc.perform(post("/api/guias/5/quitar").header("Authorization", repartidor))
                .andExpect(status().isForbidden());

        verify(envios, never()).quitarDelPortal(any(), any());
    }

    @Test
    void bodegaVeLosTransportistasQuePuedeElegir() throws Exception {
        when(guiaService.transportistas()).thenReturn(List.of("SAMEX"));

        mockMvc.perform(get("/api/transportistas").header("Authorization", jefe))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0]").value("SAMEX"));
    }

    @Test
    void unRepartidorNoVeNiTocaNadaDeEsto() throws Exception {
        mockMvc.perform(get("/api/envios-externos").header("Authorization", repartidor))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/transportistas").header("Authorization", repartidor))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/guias/1/envio-externo")
                        .header("Authorization", repartidor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"numero\":\"999905761651\"}"))
                .andExpect(status().isForbidden());

        verify(envios, never()).vistaBodega(any(), any());
        verify(envios, never()).fijarNumero(anyLong(), any());
        verify(guiaService, never()).transportistas();
    }

    @Test
    void sinTokenEs401() throws Exception {
        mockMvc.perform(get("/api/envios-externos")).andExpect(status().isUnauthorized());
    }
}
