package com.calimport.guias.service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.service.AsociacionEnviosService.Asociacion;
import com.calimport.guias.service.ClasificacionEnviosService.Clasificados;
import com.calimport.guias.service.InformeEnviosService.Descartado;
import com.calimport.guias.service.InformeEnviosService.FilaInforme;
import com.calimport.guias.service.InformeEnviosService.InformeRecibido;
import com.calimport.guias.utils.ApiException;

/**
 * Lo que pasa con el informe de envíos que manda el lector de un transportista externo (plan
 * {@code asociacion-envios-samex}), en orden: se guarda (A-04), se buscan en SAP las GD de los envíos
 * nuevos (A-05) y se traen, marcan y asocian (A-06).
 *
 * <p><b>Un informe a la vez</b> (revisión R-04). Clasificar y asociar llama a SAP y puede tardar más
 * que el timeout del lector, que entonces reintenta mientras la primera petición sigue corriendo: dos
 * corridas a la vez importarían la misma GD. La segunda recibe 409, que el lector no reintenta; el
 * informe siguiente trae lo mismo. Es un {@link Semaphore} y no un lock reentrante, para que ni el
 * mismo hilo pueda entrar dos veces. Vale dentro de una JVM, que es como corre la app.
 */
@Service
public class ProcesoInformeService {

    private final InformeEnviosService informe;
    private final ClasificacionEnviosService clasificacion;
    private final AsociacionEnviosService asociaciones;
    private final Semaphore enCurso = new Semaphore(1);

    public ProcesoInformeService(InformeEnviosService informe, ClasificacionEnviosService clasificacion,
                                 AsociacionEnviosService asociaciones) {
        this.informe = informe;
        this.clasificacion = clasificacion;
        this.asociaciones = asociaciones;
    }

    /**
     * Lo que se hizo con el informe, y lo que el lector necesita para seguir.
     *
     * @param clasificados cuántos envíos se decidieron en esta corrida, por decisión.
     * @param sinClasificar los que quedaron para el informe siguiente porque SAP no respondió.
     * @param necesitanEvidencia los envíos entregados cuyo PDF el lector tiene que bajar y subir.
     */
    public record InformeProcesado(int recibidos, int nuevos, List<Descartado> descartados,
                                   Map<DecisionEnvio, Integer> clasificados, int sinClasificar, int asociadas,
                                   int importadas, int aPropuesta, List<String> necesitanEvidencia) {
    }

    /**
     * Primero se guarda el informe, en su propia transacción, y después se va a SAP: si SAP no
     * responde, el informe igual queda guardado.
     *
     * @throws ApiException 409 si ya hay un informe procesándose.
     */
    public InformeProcesado procesar(String transportista, List<FilaInforme> filas, Instant ahora) {
        if (!enCurso.tryAcquire()) {
            throw new ApiException(HttpStatus.CONFLICT, "Ya se está procesando un informe de " + transportista
                    + ": este se descarta y el próximo trae lo mismo");
        }
        try {
            InformeRecibido recibido = informe.recibir(transportista, filas, ahora);
            Clasificados clasificados = clasificacion.clasificarPendientes(transportista, ahora);
            Asociacion asociacion = asociaciones.asociar(transportista, recibido.numeros(), ahora);
            return new InformeProcesado(recibido.recibidos(), recibido.nuevos(), recibido.descartados(),
                    clasificados.porDecision(), clasificados.sinClasificar(), asociacion.asociadas(),
                    asociacion.importadas(), asociacion.aPropuesta(), asociacion.necesitanEvidencia());
        } finally {
            enCurso.release();
        }
    }
}
