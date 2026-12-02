package com.calimport.guias.controller;

import java.time.Instant;
import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.calimport.guias.controller.dto.ConfirmarEnvioRequest;
import com.calimport.guias.controller.dto.FijarEnvioRequest;
import com.calimport.guias.model.EnvioExterno;
import com.calimport.guias.model.Guia;
import com.calimport.guias.service.EnviosExternosService;
import com.calimport.guias.service.EnviosExternosService.SeguimientoVista;
import com.calimport.guias.service.EnviosExternosService.VistaBodega;
import com.calimport.guias.service.GuiaService;
import com.calimport.guias.service.RevisionEnviosService;
import com.calimport.guias.service.RevisionEnviosService.EnvioPorRevisar;
import com.calimport.guias.service.RevisionEnviosService.InformeVista;

/**
 * Lo que bodega ve y hace de las guías que lleva un transportista externo: en qué va cada una
 * según su portal, cuáles hay que revisar, y fijar a mano el número de envío cuando la búsqueda
 * por folio no la encuentra. Todo es del jefe de bodega; el repartidor no ve guías Samex.
 */
@RestController
public class EnvioExternoController {

    private final EnviosExternosService envios;
    private final GuiaService guiaService;
    private final RevisionEnviosService revision;

    public EnvioExternoController(EnviosExternosService envios, GuiaService guiaService,
                                  RevisionEnviosService revision) {
        this.envios = envios;
        this.guiaService = guiaService;
        this.revision = revision;
    }

    /**
     * Lo de {@link VistaBodega}, con los mismos nombres de siempre (la tabla de bodega los lee así),
     * más los envíos del informe del transportista que bodega tiene que revisar (A-07).
     */
    public record VistaEnviosExternos(Instant ultimaBusqueda, int porBuscar, List<SeguimientoVista> envios,
                                      InformeVista informe) {
    }

    /**
     * El seguimiento de todas las guías Samex (también las ya entregadas, para mostrar cuándo y con
     * qué envío), la última lectura del portal y cuántas quedan por buscar. Va todo en una llamada:
     * la tabla de bodega lo cruza con las guías por {@code guiaId}. En {@code informe}, los envíos
     * del informe que no se asociaron solos (propuestas y sin guía).
     */
    @GetMapping("/api/envios-externos")
    @PreAuthorize("hasRole('JEFE_BODEGA')")
    public VistaEnviosExternos envios() {
        Instant ahora = Instant.now();
        VistaBodega vista = envios.vistaBodega(IntegracionSamexController.SAMEX, ahora);
        return new VistaEnviosExternos(vista.ultimaBusqueda(), vista.porBuscar(), vista.envios(),
                revision.vista(IntegracionSamexController.SAMEX, ahora));
    }

    /**
     * Bodega confirma que el envío es de la GD con ese folio (o de las que ya proponía, sin folio). La
     * guía se trae, marca y asocia en el informe siguiente.
     */
    @PostMapping("/api/envios-externos/{numero}/confirmar")
    @PreAuthorize("hasRole('JEFE_BODEGA')")
    public EnvioPorRevisar confirmar(@PathVariable String numero,
                                     @RequestBody(required = false) ConfirmarEnvioRequest request) {
        return revision.confirmar(IntegracionSamexController.SAMEX, numero,
                request == null ? null : request.folio(), Instant.now());
    }

    /** Bodega descarta el envío: no es de ninguna guía de la app, o lo resolvió por otro lado. */
    @PostMapping("/api/envios-externos/{numero}/descartar")
    @PreAuthorize("hasRole('JEFE_BODEGA')")
    public EnvioPorRevisar descartar(@PathVariable String numero) {
        return revision.descartar(IntegracionSamexController.SAMEX, numero, Instant.now());
    }

    @PatchMapping("/api/guias/{id}/envio-externo")
    @PreAuthorize("hasRole('JEFE_BODEGA')")
    public EnvioExterno fijarNumero(@PathVariable Long id, @RequestBody FijarEnvioRequest request) {
        return envios.fijarNumero(id, request.numero());
    }

    /**
     * Bodega quita del portal una guía que trajo el informe y no le corresponde (A-16 del plan
     * asociacion-envios-samex): sale de las listas, en SAP vuelve a P sin despachador y su envío
     * queda descartado. Se deshace confirmando ese envío en "Samex: revisar".
     */
    @PostMapping("/api/guias/{id}/quitar")
    @PreAuthorize("hasRole('JEFE_BODEGA')")
    public Guia quitarDelPortal(@PathVariable Long id) {
        return envios.quitarDelPortal(id, Instant.now());
    }

    /** Los que se pueden elegir en el selector de la tabla, junto a los repartidores. */
    @GetMapping("/api/transportistas")
    @PreAuthorize("hasRole('JEFE_BODEGA')")
    public List<String> transportistas() {
        return guiaService.transportistas();
    }
}
