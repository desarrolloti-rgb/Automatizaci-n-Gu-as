package com.calimport.guias.service;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.service.AsociacionEnviosService.Asociacion;
import com.calimport.guias.service.ClasificacionEnviosService.Clasificados;
import com.calimport.guias.service.InformeEnviosService.InformeRecibido;
import com.calimport.guias.service.ProcesoInformeService.InformeProcesado;
import com.calimport.guias.utils.ApiException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.when;

/** El orden de los pasos del informe y que no haya dos corriendo a la vez (revisión R-04). */
@ExtendWith(MockitoExtension.class)
class ProcesoInformeServiceTest {

    private static final Instant AHORA = Instant.parse("2026-12-01T15:00:00Z");

    @Mock
    private InformeEnviosService informe;

    @Mock
    private ClasificacionEnviosService clasificacion;

    @Mock
    private AsociacionEnviosService asociaciones;

    @InjectMocks
    private ProcesoInformeService proceso;

    private static final InformeRecibido RECIBIDO = new InformeRecibido(2, 1, List.of(),
            List.of("999905776115", "999905776116"));

    private void pasosQueResponden() {
        when(informe.recibir("SAMEX", List.of(), AHORA)).thenReturn(RECIBIDO);
        when(clasificacion.clasificarPendientes("SAMEX", AHORA))
                .thenReturn(new Clasificados(Map.of(DecisionEnvio.GUIA, 1), 0));
        when(asociaciones.asociar("SAMEX", RECIBIDO.numeros(), AHORA))
                .thenReturn(new Asociacion(true, 1, 1, 0, List.of("999905776115")));
    }

    @Test
    void guardaClasificaYAsociaEnOrdenConLosNumerosDelInforme() {
        pasosQueResponden();

        InformeProcesado procesado = proceso.procesar("SAMEX", List.of(), AHORA);

        assertEquals(new InformeProcesado(2, 1, List.of(), Map.of(DecisionEnvio.GUIA, 1), 0, 1, 1, 0,
                List.of("999905776115")), procesado);
        InOrder orden = inOrder(informe, clasificacion, asociaciones);
        orden.verify(informe).recibir("SAMEX", List.of(), AHORA);
        orden.verify(clasificacion).clasificarPendientes("SAMEX", AHORA);
        // Solo lo que trajo este informe se refresca (revisión R-06).
        orden.verify(asociaciones).asociar("SAMEX", RECIBIDO.numeros(), AHORA);
    }

    @Test
    void unInformeMientrasOtroSeProcesaEs409() {
        // El lector, cansado de esperar, reintenta mientras la primera petición sigue corriendo.
        ApiException[] segundo = new ApiException[1];
        when(informe.recibir("SAMEX", List.of(), AHORA)).thenAnswer(invocacion -> {
            segundo[0] = assertThrows(ApiException.class, () -> proceso.procesar("SAMEX", List.of(), AHORA));
            return RECIBIDO;
        });
        when(clasificacion.clasificarPendientes("SAMEX", AHORA)).thenReturn(new Clasificados(Map.of(), 0));
        when(asociaciones.asociar(any(), any(), any())).thenReturn(new Asociacion(false, 0, 0, 0, List.of()));

        proceso.procesar("SAMEX", List.of(), AHORA);

        assertEquals(HttpStatus.CONFLICT, segundo[0].getStatus());
    }

    @Test
    void siUnPasoFallaElSiguienteInformeIgualEntra() {
        when(informe.recibir("SAMEX", List.of(), AHORA)).thenThrow(new IllegalStateException("la base no responde"))
                .thenReturn(RECIBIDO);
        when(clasificacion.clasificarPendientes("SAMEX", AHORA)).thenReturn(new Clasificados(Map.of(), 0));
        when(asociaciones.asociar(any(), any(), any())).thenReturn(new Asociacion(false, 0, 0, 0, List.of()));

        assertThrows(IllegalStateException.class, () -> proceso.procesar("SAMEX", List.of(), AHORA));

        assertEquals(2, proceso.procesar("SAMEX", List.of(), AHORA).recibidos());
    }
}
